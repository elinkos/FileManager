package com.example.core.backend

import android.content.Context
import android.os.Environment
import com.example.core.database.CollectionDao
import com.example.core.database.FileIndexDao
import com.example.core.database.TrashDao
import com.example.core.database.TrashEntryEntity
import com.example.core.model.*
import kotlinx.coroutines.withContext
import java.io.File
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
                    val sameVolTrashDir = if (srcFile.absolutePath.startsWith(extRoot.absolutePath) && extRoot.canWrite()) {
                        File(extRoot, ".mng_trash")
                    } else {
                        File(context.filesDir, ".mng_trash_fallback")
                    }
                    sameVolTrashDir.mkdirs()

                    val uniqueName = "${now}_${UUID.randomUUID().toString().take(6)}_${srcFile.name}"
                    val dstFile = File(sameVolTrashDir, uniqueName)
                    val trashType = if (sameVolTrashDir.parentFile == extRoot) {
                        TrashType.SAME_VOLUME_DOT_TRASH
                    } else {
                        TrashType.PRIVATE_DIR_FALLBACK
                    }

                    val moved = srcFile.renameTo(dstFile)
                    if (!moved) {
                        srcFile.copyRecursively(dstFile, overwrite = true)
                        srcFile.deleteRecursively()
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
            File(entry.trashPath).deleteRecursively()
            fileIndexDao.deleteByPathPrefix(entry.originalPath)
            trashDao.deleteById(entry.id)
        }
    }

    suspend fun emptyTrash(): Result<Int> = withContext(IoDispatchers.heavy) {
        runCatching {
            val all = trashDao.getAllSync()
            all.forEach {
                File(it.trashPath).deleteRecursively()
                fileIndexDao.deleteByPathPrefix(it.originalPath)
            }
            trashDao.clearAll()
            all.size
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
