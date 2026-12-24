package com.example.core.backend

import android.content.Context
import android.os.Build
import android.os.Environment
import com.example.core.database.CollectionDao
import com.example.core.database.FileIndexDao
import com.example.core.database.TrashDao
import com.example.core.database.TrashEntryEntity
import com.example.core.model.*
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.UUID

class TrashManager(
    private val context: Context,
    private val trashDao: TrashDao,
    private val fileIndexDao: FileIndexDao,
    private val collectionDao: CollectionDao,
    private val router: BackendRouter
) {
    /**
     * 3-tier Trash strategy:
     * 1) Same-volume hidden .mng_trash/ atomic rename (Local FS writable root)
     * 2) App-private fallback trash directory (with PRIVATE_DIR_FALLBACK indicator)
     * 3) System/direct delete if SAF cannot move
     */
    suspend fun moveToTrash(node: FileNode, collectionId: Long? = null): Result<TrashEntryEntity> =
        withContext(IoDispatchers.heavy) {
            runCatching {
                val now = System.currentTimeMillis()
                val expireAt = now + 30L * 24 * 3600 * 1000L

                if (node.ref.backendType == BackendType.LOCAL) {
                    val srcFile = File(node.ref.path)
                    if (!srcFile.exists()) throw IllegalStateException("文件不存在: ${node.name}")

                    val extRoot = Environment.getExternalStorageDirectory()
                    val candidateDotTrash = File(extRoot, ".mng_trash")
                    val canUseSameVol = srcFile.absolutePath.startsWith(extRoot.absolutePath) &&
                        extRoot.canWrite() &&
                        (candidateDotTrash.exists() || candidateDotTrash.mkdirs()) &&
                        candidateDotTrash.canWrite()

                    val sameVolTrashDir = if (canUseSameVol) {
                        candidateDotTrash
                    } else {
                        File(context.filesDir, ".mng_trash_fallback").apply { mkdirs() }
                    }

                    val uniqueName = "${now}_${UUID.randomUUID().toString().take(6)}_${srcFile.name}"
                    val dstFile = File(sameVolTrashDir, uniqueName)
                    val trashType = if (canUseSameVol) {
                        TrashType.SAME_VOLUME_DOT_TRASH
                    } else {
                        TrashType.PRIVATE_DIR_FALLBACK
                    }

                    val moved = srcFile.renameTo(dstFile)
                    if (!moved) {
                        if (!srcFile.copyRecursively(dstFile, overwrite = true) || !dstFile.exists()) {
                            dstFile.deleteRecursively()
                            throw IllegalStateException("移入回收站失败（无法复制或无写入权限）: ${node.name}")
                        }
                        forceDeleteRecursively(srcFile)
                        if (srcFile.exists()) {
                            throw IllegalStateException("已复制到回收站但无法删除源文件: ${node.name}")
                        }
                    }

                    val actualSize = if (node.isDirectory) computeSize(dstFile) else dstFile.length()
                    val entry = TrashEntryEntity(
                        trashType = trashType,
                        displayName = node.name,
                        originalPath = node.ref.path,
                        originalUri = node.ref.uri,
                        trashPath = dstFile.absolutePath,
                        backendType = BackendType.LOCAL,
                        volumeId = node.ref.volumeId,
                        collectionId = collectionId,
                        isDirectory = node.isDirectory,
                        size = actualSize,
                        deletedAt = now,
                        expireAt = expireAt
                    )
                    val id = trashDao.insert(entry)
                    fileIndexDao.markTrashed(node.ref.path, true)
                    if (collectionId == null) {
                        collectionDao.deleteMemberByPath(node.ref.path)
                    }
                    entry.copy(id = id)
                } else {
                    // SAF fallback: stream copy to private trash dir then delete SAF source
                    val privateTrash = File(context.filesDir, ".mng_trash_fallback").apply { mkdirs() }
                    val dstFile = File(privateTrash, "${now}_${UUID.randomUUID().toString().take(6)}_${node.name}")
                    router.exportSafToLocalFile(node.ref, dstFile).getOrThrow()
                    router.backendFor(BackendType.SAF).deletePermanent(node.ref).getOrThrow()

                    val entry = TrashEntryEntity(
                        trashType = TrashType.PRIVATE_DIR_FALLBACK,
                        displayName = node.name,
                        originalPath = node.ref.path,
                        originalUri = node.ref.uri,
                        trashPath = dstFile.absolutePath,
                        backendType = node.ref.backendType,
                        volumeId = node.ref.volumeId,
                        collectionId = collectionId,
                        isDirectory = node.isDirectory,
                        size = node.size,
                        deletedAt = now,
                        expireAt = expireAt
                    )
                    val id = trashDao.insert(entry)
                    fileIndexDao.markTrashed(node.ref.path, true)
                    entry.copy(id = id)
                }
            }
        }

    suspend fun restore(entry: TrashEntryEntity, policy: ConflictPolicy): Result<Unit> =
        withContext(IoDispatchers.heavy) {
            runCatching {
                val trashFile = File(entry.trashPath)
                if (!trashFile.exists()) {
                    trashDao.deleteById(entry.id)
                    throw IllegalStateException("回收站源文件已丢失")
                }

                if (entry.backendType == BackendType.LOCAL) {
                    var target = File(entry.originalPath)
                    target.parentFile?.mkdirs()
                    if (target.exists()) {
                        when (policy) {
                            ConflictPolicy.SKIP -> return@runCatching
                            ConflictPolicy.OVERWRITE -> target.deleteRecursively()
                            ConflictPolicy.KEEP_BOTH -> target = nextAvailableFile(target)
                            ConflictPolicy.NEWER_OR_LARGER -> {
                                if (target.lastModified() >= trashFile.lastModified()) return@runCatching
                                target.deleteRecursively()
                            }
                        }
                    }
                    if (!trashFile.renameTo(target)) {
                        trashFile.copyRecursively(target, overwrite = true)
                        trashFile.deleteRecursively()
                    }
                    fileIndexDao.markTrashed(entry.originalPath, false)
                    trashDao.deleteById(entry.id)
                } else {
                    throw IllegalStateException("SAF 原路径恢复请使用复制到目标文件夹功能")
                }
            }
        }

    suspend fun deleteForever(entry: TrashEntryEntity): Result<Unit> = withContext(IoDispatchers.heavy) {
        runCatching {
            val trashFile = File(entry.trashPath)
            if (trashFile.exists()) {
                forceDeleteRecursively(trashFile)
                if (trashFile.exists()) {
                    throw IllegalStateException("无法彻底删除「${entry.displayName}」，请检查存储管理权限或文件是否被占用")
                }
            }
            fileIndexDao.deleteByPathPrefix(entry.originalPath)
            trashDao.deleteById(entry.id)
        }
    }

    suspend fun emptyTrash(): Result<Int> = withContext(IoDispatchers.heavy) {
        runCatching {
            val all = trashDao.getAllSync()
            var deleted = 0
            var failed = 0
            for (entry in all) {
                val trashFile = File(entry.trashPath)
                if (trashFile.exists()) {
                    runCatching { forceDeleteRecursively(trashFile) }
                }
                if (!trashFile.exists()) {
                    fileIndexDao.deleteByPathPrefix(entry.originalPath)
                    trashDao.deleteById(entry.id)
                    deleted++
                } else {
                    failed++
                }
            }
            if (failed > 0) {
                throw IllegalStateException("已删除 $deleted 项，另有 $failed 项无权限或被占用未能删除")
            }
            deleted
        }
    }

    private fun forceDeleteRecursively(target: File) {
        if (!target.exists()) return
        if (target.isDirectory) {
            target.setWritable(true)
            target.listFiles()?.forEach { child ->
                forceDeleteRecursively(child)
            }
        }
        target.setWritable(true)
        if (!target.delete() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Files.deleteIfExists(target.toPath())
        }
    }

    private fun nextAvailableFile(file: File): File {
        val parent = file.parentFile
        val base = file.nameWithoutExtension
        val ext = file.extension.let { if (it.isEmpty()) "" else ".$it" }
        var idx = 1
        while (true) {
            val candidate = File(parent, "${base} ($idx)$ext")
            if (!candidate.exists()) return candidate
            idx++
        }
    }

    private fun computeSize(file: File): Long {
        if (!file.isDirectory) return file.length()
        return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
