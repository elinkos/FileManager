package com.example.core.resolver

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Bounded hot-zone file watcher per SDD 6.5 & 9:
 * - Never recursively watches whole storage
 * - Limits FileObserver watches to at most 12 hot directories (Download, DCIM, Pictures, Documents + active folder)
 * - Registers MediaStore ContentObserver with 1.5s debounce
 */
class HotZoneWatcher(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val MAX_WATCHES = 12
        private const val EVENT_MASK = FileObserver.CREATE or
            FileObserver.DELETE or
            FileObserver.MOVED_FROM or
            FileObserver.MOVED_TO or
            FileObserver.CLOSE_WRITE
    }

    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val changes: SharedFlow<String> = _changes.asSharedFlow()

    private val observers = ConcurrentHashMap<String, FileObserver>()
    private var mediaObserver: ContentObserver? = null
    private var debounceJob: Job? = null
    private var started = false
    private var activeBrowserPath: String? = null

    fun start() {
        if (started) return
        started = true
        rebuildWatches()
        registerMediaObserver()
    }

    fun updateActiveDirectory(path: String?) {
        if (activeBrowserPath == path) return
        activeBrowserPath = path
        if (started) rebuildWatches()
    }

    fun stop() {
        started = false
        debounceJob?.cancel()
        observers.values.forEach { runCatching { it.stopWatching() } }
        observers.clear()
        mediaObserver?.let { obs ->
            runCatching { context.contentResolver.unregisterContentObserver(obs) }
        }
        mediaObserver = null
    }

    private fun rebuildWatches() {
        val candidates = linkedSetOf<String>()
        activeBrowserPath?.let { candidates.add(it) }

        val ext = Environment.getExternalStorageDirectory()
        if (ext.exists() && ext.canRead()) {
            listOf("Download", "DCIM", "Pictures", "Documents", "Music", "Movies").forEach { name ->
                val f = File(ext, name)
                if (f.isDirectory && f.canRead()) candidates.add(f.absolutePath)
            }
        }
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { dir ->
            val intake = File(dir, "LocalSendIntake")
            if (intake.isDirectory) candidates.add(intake.absolutePath)
        }

        val targetSet = candidates.take(MAX_WATCHES).toSet()
        // Stop stale watches
        observers.keys.toList().forEach { key ->
            if (key !in targetSet) {
                observers.remove(key)?.let { runCatching { it.stopWatching() } }
            }
        }
        // Start new watches
        targetSet.forEach { path ->
            if (!observers.containsKey(path)) {
                val dir = File(path)
                if (dir.isDirectory && dir.canRead()) {
                    createObserver(dir)?.let { obs ->
                        runCatching {
                            obs.startWatching()
                            observers[path] = obs
                        }
                    }
                }
            }
        }
    }

    private fun createObserver(dir: File): FileObserver? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                object : FileObserver(dir, EVENT_MASK) {
                    override fun onEvent(event: Int, path: String?) {
                        if (path != null && !path.endsWith(".part") && !path.startsWith(".rename_tmp_")) {
                            scheduleNotify(dir.absolutePath)
                        }
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                object : FileObserver(dir.absolutePath, EVENT_MASK) {
                    override fun onEvent(event: Int, path: String?) {
                        if (path != null && !path.endsWith(".part") && !path.startsWith(".rename_tmp_")) {
                            scheduleNotify(dir.absolutePath)
                        }
                    }
                }
            }
        }.getOrNull()
    }

    private fun registerMediaObserver() {
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                scheduleNotify(uri?.toString() ?: "mediastore")
            }
        }
        mediaObserver = obs
        runCatching {
            context.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs)
            context.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, obs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.registerContentObserver(MediaStore.Downloads.EXTERNAL_CONTENT_URI, true, obs)
            }
        }
    }

    private fun scheduleNotify(source: String) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(1500L)
            _changes.tryEmit(source)
        }
    }
}
