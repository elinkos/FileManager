package com.example.core.backend

import android.content.Context
import com.example.core.database.TransferTransactionDao
import com.example.core.database.TransferTransactionEntity
import com.example.core.model.*
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream

class BackendRouter(
    private val context: Context,
    private val txDao: TransferTransactionDao? = null
) {
    val localBackend = LocalFileBackend()
    val safBackend = SafFileBackend(context)

    fun backendFor(type: BackendType): FileBackend = when (type) {
        BackendType.LOCAL, BackendType.MEDIA_STORE, BackendType.SHIZUKU -> localBackend
        BackendType.SAF -> safBackend
    }

    suspend fun copyOrMove(
        node: FileNode,
        dstParent: FileRef,
        isMove: Boolean,
        policy: ConflictPolicy,
        verificationLevel: VerificationLevel
    ): Result<FileRef> = withContext(IoDispatchers.heavy) {
        runCatching {
            val srcBackend = backendFor(node.ref.backendType)
            val dstBackend = backendFor(dstParent.backendType)

            // Same-volume fast atomic move for Local -> Local
            if (isMove && node.ref.backendType == BackendType.LOCAL && dstParent.backendType == BackendType.LOCAL) {
                val srcFile = File(node.ref.path)
                val targetFile = resolveLocalTarget(File(dstParent.path, node.name), srcFile, policy)
                    ?: return@runCatching node.ref
                if (srcFile.renameTo(targetFile)) {
                    return@runCatching FileRef(BackendType.LOCAL, targetFile.absolutePath, null, dstParent.volumeId)
                }
            }

            // Space preflight
            val avail = dstBackend.getAvailableSpace(dstParent)
            if (avail < node.size + 1024 * 1024) {
                throw IllegalStateException("目标存储可用空间不足")
            }

            val txId = txDao?.insert(
                TransferTransactionEntity(
                    title = "${if (isMove) "移动" else "复制"} ${node.name}",
                    isMove = isMove,
                    collectionId = node.collectionId,
                    srcBackend = node.ref.backendType,
                    dstBackend = dstParent.backendType,
                    dstParentPath = dstParent.path,
                    state = TransferTxState.COPYING,
                    manifestJson = JSONArray(listOf(node.ref.path)).toString()
                )
            )

            try {
                val resultRef = if (node.isDirectory) {
                    copyDirectoryRecursive(node, dstParent, policy, verificationLevel)
                } else {
                    copySingleFileWithPart(srcBackend, dstBackend, node, dstParent, policy, verificationLevel)
                }
                if (txId != null) txDao?.updateState(txId, TransferTxState.VERIFYING)

                if (isMove) {
                    srcBackend.deletePermanent(node.ref).getOrThrow()
                }
                if (txId != null) txDao?.updateState(txId, TransferTxState.COMMITTED)
                resultRef
            } catch (e: Throwable) {
                if (txId != null) txDao?.updateState(txId, TransferTxState.FAILED, error = e.message)
                throw e
            }
        }
    }

    suspend fun recoverUnfinishedTransactions(): Int = withContext(IoDispatchers.heavy) {
        val dao = txDao ?: return@withContext 0
        val unfinished = dao.getUnfinishedSync()
        unfinished.forEach { tx ->
            runCatching {
                val parts = JSONArray(tx.partPathsJson)
                for (i in 0 until parts.length()) {
                    File(parts.getString(i)).delete()
                }
            }
            dao.updateState(tx.id, TransferTxState.ROLLED_BACK, error = "应用重启后已自动清理未提交临时分片")
        }
        unfinished.size
    }

    private suspend fun copyDirectoryRecursive(
        dirNode: FileNode,
        dstParent: FileRef,
        policy: ConflictPolicy,
        verificationLevel: VerificationLevel
    ): FileRef {
        val dstBackend = backendFor(dstParent.backendType)
        val newDirRef = if (dstParent.backendType == BackendType.LOCAL) {
            val f = File(dstParent.path, dirNode.name).apply { mkdirs() }
            FileRef(BackendType.LOCAL, f.absolutePath, null, dstParent.volumeId)
        } else {
            dstBackend.createDirectory(dstParent, dirNode.name).getOrThrow()
        }

        val children = backendFor(dirNode.ref.backendType).listChildren(dirNode.ref, showHidden = true).getOrThrow()
        for (child in children) {
            if (child.isDirectory) {
                copyDirectoryRecursive(child, newDirRef, policy, verificationLevel)
            } else {
                copySingleFileWithPart(
                    backendFor(child.ref.backendType),
                    dstBackend,
                    child,
                    newDirRef,
                    policy,
                    verificationLevel
                )
            }
        }
        return newDirRef
    }

    private suspend fun copySingleFileWithPart(
        srcBackend: FileBackend,
        dstBackend: FileBackend,
        node: FileNode,
        dstParent: FileRef,
        policy: ConflictPolicy,
        verificationLevel: VerificationLevel
    ): FileRef {
        var targetName = node.name
        if (dstParent.backendType == BackendType.LOCAL) {
            val candidate = File(dstParent.path, node.name)
            if (candidate.exists()) {
                when (policy) {
                    ConflictPolicy.SKIP -> return FileRef(BackendType.LOCAL, candidate.absolutePath, null, dstParent.volumeId)
                    ConflictPolicy.OVERWRITE -> candidate.delete()
                    ConflictPolicy.KEEP_BOTH -> targetName = nextAvailableName(File(dstParent.path), node.name)
                    ConflictPolicy.NEWER_OR_LARGER -> {
                        if (candidate.lastModified() >= node.modified && candidate.length() >= node.size) {
                            return FileRef(BackendType.LOCAL, candidate.absolutePath, null, dstParent.volumeId)
                        }
                        candidate.delete()
                    }
                }
            }
            val partFile = File(dstParent.path, "$targetName.part")
            val finalFile = File(dstParent.path, targetName)
            try {
                var written = 0L
                srcBackend.openInputStream(node.ref).getOrThrow().use { ins ->
                    FileOutputStream(partFile).use { fos ->
                        val buf = ByteArray(32 * 1024)
                        var r: Int
                        while (ins.read(buf).also { r = it } != -1) {
                            fos.write(buf, 0, r)
                            written += r
                        }
                    }
                }
                verifyTransfer(node, written, partFile, verificationLevel, srcBackend)
                if (!partFile.renameTo(finalFile)) {
                    throw IllegalStateException("完成写入重命名失败: $targetName")
                }
                return FileRef(BackendType.LOCAL, finalFile.absolutePath, null, dstParent.volumeId)
            } catch (e: Throwable) {
                partFile.delete()
                throw e
            }
        } else {
            // SAF destination: check existing siblings for conflict
            val existing = dstBackend.listChildren(dstParent, showHidden = true).getOrDefault(emptyList())
                .find { it.name == node.name }
            if (existing != null) {
                when (policy) {
                    ConflictPolicy.SKIP -> return existing.ref
                    ConflictPolicy.OVERWRITE -> dstBackend.deletePermanent(existing.ref)
                    ConflictPolicy.KEEP_BOTH -> {
                        val existingNames = dstBackend.listChildren(dstParent, showHidden = true)
                            .getOrDefault(emptyList()).map { it.name }.toSet()
                        targetName = nextAvailableNameFromSet(existingNames, node.name)
                    }
                    ConflictPolicy.NEWER_OR_LARGER -> {
                        if (existing.modified >= node.modified && existing.size >= node.size) {
                            return existing.ref
                        }
                        dstBackend.deletePermanent(existing.ref)
                    }
                }
            }
            val (createdRef, os) = dstBackend.openOutputStream(dstParent, targetName, node.mimeType).getOrThrow()
            var written = 0L
            try {
                srcBackend.openInputStream(node.ref).getOrThrow().use { ins ->
                    os.use { out ->
                        val buf = ByteArray(32 * 1024)
                        var r: Int
                        while (ins.read(buf).also { r = it } != -1) {
                            out.write(buf, 0, r)
                            written += r
                        }
                    }
                }
                if (verificationLevel != VerificationLevel.NONE && node.size > 0 && written != node.size) {
                    throw IllegalStateException("写入字节数不一致: $written != ${node.size}")
                }
                return createdRef
            } catch (e: Throwable) {
                runCatching { dstBackend.deletePermanent(createdRef) }
                throw e
            }
        }
    }

    private suspend fun verifyTransfer(
        srcNode: FileNode,
        writtenBytes: Long,
        writtenFile: File,
        level: VerificationLevel,
        srcBackend: FileBackend
    ) {
        when (level) {
            VerificationLevel.NONE -> Unit
            VerificationLevel.SIZE_ONLY -> {
                if (srcNode.size > 0 && writtenBytes != srcNode.size) {
                    throw IllegalStateException("文件大小校验失败: $writtenBytes / ${srcNode.size}")
                }
            }
            VerificationLevel.SHA256 -> {
                if (srcNode.size > 0 && writtenBytes != srcNode.size) {
                    throw IllegalStateException("文件大小校验失败")
                }
                val srcSha = srcBackend.openInputStream(srcNode.ref).getOrThrow().use {
                    HashUtils.streamDigest(it, "SHA-256")
                }
                val dstSha = writtenFile.inputStream().use { HashUtils.streamDigest(it, "SHA-256") }
                if (srcSha != dstSha) {
                    throw IllegalStateException("SHA-256 严格校验不一致")
                }
            }
        }
    }

    suspend fun exportSafToLocalFile(ref: FileRef, dstFile: File): Result<Unit> = withContext(IoDispatchers.heavy) {
        runCatching {
            val ins = safBackend.openInputStream(ref).getOrThrow()
            ins.use { i -> dstFile.outputStream().use { o -> i.copyTo(o) } }
            Unit
        }
    }

    private fun resolveLocalTarget(target: File, src: File, policy: ConflictPolicy): File? {
        if (!target.exists()) return target
        return when (policy) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> { target.deleteRecursively(); target }
            ConflictPolicy.KEEP_BOTH -> File(target.parentFile, nextAvailableName(target.parentFile!!, target.name))
            ConflictPolicy.NEWER_OR_LARGER -> {
                if (target.lastModified() >= src.lastModified()) null
                else { target.deleteRecursively(); target }
            }
        }
    }

    private fun nextAvailableName(dir: File, name: String): String {
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) ".${name.substringAfterLast('.')}" else ""
        var i = 1
        while (File(dir, "$base ($i)$ext").exists()) i++
        return "$base ($i)$ext"
    }

    private fun nextAvailableNameFromSet(existing: Set<String>, name: String): String {
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) ".${name.substringAfterLast('.')}" else ""
        var i = 1
        while ("$base ($i)$ext" in existing) i++
        return "$base ($i)$ext"
    }
}
