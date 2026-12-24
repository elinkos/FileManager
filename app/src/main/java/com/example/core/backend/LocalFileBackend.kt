package com.example.core.backend

import android.os.Build
import android.os.StatFs
import android.webkit.MimeTypeMap
import com.example.core.model.*
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

class LocalFileBackend : FileBackend {
    override val type: BackendType = BackendType.LOCAL

    override suspend fun listChildren(parent: FileRef, showHidden: Boolean): Result<List<FileNode>> =
        withContext(IoDispatchers.scan) {
            runCatching {
                val dir = File(parent.path)
                if (!dir.exists() || !dir.isDirectory) {
                    throw IllegalStateException("目录不存在或不可访问: ${parent.path}")
                }
                val children = dir.listFiles() ?: emptyArray()
                val nodes = ArrayList<FileNode>(children.size)
                for (f in children) {
                    val name = f.name
                    val isHidden = name.startsWith(".") || f.isHidden
                    if (!showHidden && isHidden) continue
                    // Always hide internal trash dir unless explicitly requested with showHidden
                    if (!showHidden && name == ".mng_trash") continue

                    val isDir = f.isDirectory
                    val mime = if (isDir) "vnd.android.document/directory" else guessMime(name)
                    val childCount = if (isDir) {
                        f.list { _, childName -> showHidden || !childName.startsWith(".") }?.size
                    } else null

                    val created = readCreationTime(f)
                    nodes.add(
                        FileNode(
                            ref = FileRef(
                                backendType = BackendType.LOCAL,
                                path = f.absolutePath,
                                uri = null,
                                volumeId = parent.volumeId
                            ),
                            parentPath = dir.absolutePath,
                            name = name,
                            isDirectory = isDir,
                            size = if (isDir) 0L else f.length(),
                            modified = f.lastModified(),
                            created = created,
                            mimeType = mime,
                            isHidden = isHidden,
                            childCount = childCount,
                            flags = capabilities(FileRef(BackendType.LOCAL, f.absolutePath))
                        )
                    )
                }
                nodes
            }
        }

    override suspend fun capabilities(target: FileRef): Set<BackendFlag> {
        val f = File(target.path)
        val flags = mutableSetOf(BackendFlag.COPY)
        val parentWritable = f.parentFile?.canWrite() == true || f.canWrite()
        if (parentWritable) {
            flags += setOf(
                BackendFlag.CREATE,
                BackendFlag.DELETE,
                BackendFlag.RENAME,
                BackendFlag.MOVE,
                BackendFlag.TRASH,
                BackendFlag.RESTORE
            )
        }
        return flags
    }

    override suspend fun createDirectory(parent: FileRef, name: String): Result<FileRef> =
        withContext(IoDispatchers.scan) {
            runCatching {
                val target = File(parent.path, name)
                if (!target.exists() && !target.mkdirs()) {
                    throw IllegalStateException("无法创建文件夹: $name")
                }
                FileRef(BackendType.LOCAL, target.absolutePath, null, parent.volumeId)
            }
        }

    override suspend fun rename(target: FileRef, newName: String): Result<FileRef> =
        withContext(IoDispatchers.scan) {
            runCatching {
                val src = File(target.path)
                val dst = File(src.parentFile, newName)
                if (dst.exists()) throw IllegalStateException("目标名称已存在: $newName")
                if (!src.renameTo(dst)) throw IllegalStateException("重命名失败: ${src.name}")
                FileRef(BackendType.LOCAL, dst.absolutePath, null, target.volumeId)
            }
        }

    override suspend fun openInputStream(target: FileRef): Result<InputStream> =
        withContext(IoDispatchers.scan) {
            runCatching { FileInputStream(File(target.path)) }
        }

    override suspend fun openOutputStream(
        parent: FileRef,
        name: String,
        mimeType: String
    ): Result<Pair<FileRef, OutputStream>> = withContext(IoDispatchers.scan) {
        runCatching {
            val out = File(parent.path, name)
            out.parentFile?.mkdirs()
            val ref = FileRef(BackendType.LOCAL, out.absolutePath, null, parent.volumeId)
            ref to FileOutputStream(out)
        }
    }

    override suspend fun deletePermanent(target: FileRef): Result<Unit> =
        withContext(IoDispatchers.heavy) {
            runCatching {
                val file = File(target.path)
                if (file.exists() && !file.deleteRecursively()) {
                    throw IllegalStateException("永久删除失败: ${file.name}")
                }
            }
        }

    override suspend fun getAvailableSpace(target: FileRef): Long {
        return runCatching {
            val f = File(target.path).let { if (it.exists()) it else it.parentFile ?: it }
            StatFs(f.absolutePath).availableBytes
        }.getOrDefault(0L)
    }

    override suspend fun computeFolderSize(folder: FileRef, showHidden: Boolean): Long =
        withContext(IoDispatchers.scan) {
            val root = File(folder.path)
            if (!root.exists()) return@withContext 0L
            var total = 0L
            val stack = ArrayDeque<File>()
            stack.add(root)
            while (stack.isNotEmpty()) {
                val cur = stack.removeLast()
                val list = cur.listFiles() ?: continue
                for (item in list) {
                    if (!showHidden && item.name.startsWith(".")) continue
                    if (item.isDirectory) stack.add(item) else total += item.length()
                }
            }
            total
        }

    private fun readCreationTime(file: File): Long {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return runCatching {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
                    .creationTime().toMillis()
            }.getOrDefault(file.lastModified())
        }
        return file.lastModified()
    }

    companion object {
        fun guessMime(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext.isEmpty()) return "application/octet-stream"
            if (ext == "apk") return "application/vnd.android.package-archive"
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: when (ext) {
                    "apks", "xapk", "aab" -> "application/vnd.android.package-archive"
                    "cbz", "cbr", "7z", "rar", "tar", "gz" -> "application/zip"
                    "md", "kt", "kts", "json", "xml", "yaml", "yml", "log", "csv", "gd", "tscn", "tres", "toml" -> "text/plain"
                    "flac", "ape", "opus" -> "audio/$ext"
                    "mkv" -> "video/x-matroska"
                    else -> "application/octet-stream"
                }
        }
    }
}
