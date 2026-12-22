package com.example.core.backend

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.core.model.*
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/**
 * High-performance SAF backend using direct DocumentsContract batch projections.
 * Avoids slow DocumentFile.listFiles() per SDD section 6.5 & 10.1.
 */
class SafFileBackend(private val context: Context) : FileBackend {
    override val type: BackendType = BackendType.SAF

    private val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        DocumentsContract.Document.COLUMN_FLAGS
    )

    override suspend fun listChildren(parent: FileRef, showHidden: Boolean): Result<List<FileNode>> =
        withContext(IoDispatchers.scan) {
            runCatching {
                val treeUriStr = parent.uri ?: throw IllegalArgumentException("缺少 SAF URI")
                val treeUri = Uri.parse(treeUriStr)
                val parentDocId = extractDocId(treeUri)
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)

                val results = mutableListOf<FileNode>()
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idxId = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val idxName = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val idxMime = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val idxSize = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                    val idxMod = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    val idxFlags = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_FLAGS)

                    while (cursor.moveToNext()) {
                        val docId = cursor.getString(idxId) ?: continue
                        val name = cursor.getString(idxName) ?: continue
                        val isHidden = name.startsWith(".")
                        if (!showHidden && isHidden) continue
                        if (!showHidden && name == ".mng_trash") continue

                        val mime = cursor.getString(idxMime) ?: "application/octet-stream"
                        val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                        val size = if (isDir || cursor.isNull(idxSize)) 0L else cursor.getLong(idxSize)
                        val modified = if (cursor.isNull(idxMod)) 0L else cursor.getLong(idxMod)
                        val rawFlags = if (cursor.isNull(idxFlags)) 0 else cursor.getInt(idxFlags)
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)

                        results.add(
                            FileNode(
                                ref = FileRef(
                                    backendType = BackendType.SAF,
                                    path = "${parent.path.trimEnd('/')}/$name",
                                    uri = docUri.toString(),
                                    volumeId = parent.volumeId
                                ),
                                parentPath = parent.path,
                                name = name,
                                isDirectory = isDir,
                                size = size,
                                modified = modified,
                                created = modified,
                                mimeType = mime,
                                isHidden = isHidden,
                                childCount = null,
                                flags = mapFlags(rawFlags)
                            )
                        )
                    }
                }
                results
            }
        }

    override suspend fun capabilities(target: FileRef): Set<BackendFlag> {
        val uri = target.uri?.let { Uri.parse(it) } ?: return emptySet()
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) mapFlags(c.getInt(0)) else emptySet()
            } ?: emptySet()
        }.getOrDefault(emptySet())
    }

    override suspend fun createDirectory(parent: FileRef, name: String): Result<FileRef> =
        withContext(IoDispatchers.scan) {
            runCatching {
                val parentUri = Uri.parse(parent.uri ?: error("缺少 SAF URI"))
                val created = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    name
                ) ?: throw IllegalStateException("SAF 无法创建目录: $name")
                FileRef(BackendType.SAF, "${parent.path.trimEnd('/')}/$name", created.toString(), parent.volumeId)
            }
        }

    override suspend fun rename(target: FileRef, newName: String): Result<FileRef> =
        withContext(IoDispatchers.scan) {
            runCatching {
                val uri = Uri.parse(target.uri ?: error("缺少 SAF URI"))
                val renamed = DocumentsContract.renameDocument(context.contentResolver, uri, newName)
                    ?: throw IllegalStateException("SAF 重命名失败")
                val parentPath = target.path.substringBeforeLast('/', "")
                FileRef(BackendType.SAF, "$parentPath/$newName", renamed.toString(), target.volumeId)
            }
        }

    override suspend fun openInputStream(target: FileRef): Result<InputStream> =
        withContext(IoDispatchers.scan) {
            runCatching {
                val uri = Uri.parse(target.uri ?: error("缺少 SAF URI"))
                context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("无法打开 SAF 输入流")
            }
        }

    override suspend fun openOutputStream(
        parent: FileRef,
        name: String,
        mimeType: String
    ): Result<Pair<FileRef, OutputStream>> = withContext(IoDispatchers.scan) {
        runCatching {
            val parentUri = Uri.parse(parent.uri ?: error("缺少 SAF URI"))
            val docUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentUri,
                mimeType.ifBlank { "application/octet-stream" },
                name
            ) ?: throw IllegalStateException("SAF 无法创建文件: $name")
            val os = context.contentResolver.openOutputStream(docUri)
                ?: throw IllegalStateException("无法打开 SAF 输出流")
            val ref = FileRef(BackendType.SAF, "${parent.path.trimEnd('/')}/$name", docUri.toString(), parent.volumeId)
            ref to os
        }
    }

    override suspend fun deletePermanent(target: FileRef): Result<Unit> =
        withContext(IoDispatchers.heavy) {
            runCatching {
                val uri = Uri.parse(target.uri ?: error("缺少 SAF URI"))
                if (!DocumentsContract.deleteDocument(context.contentResolver, uri)) {
                    throw IllegalStateException("SAF 删除失败")
                }
            }
        }

    override suspend fun getAvailableSpace(target: FileRef): Long {
        return Long.MAX_VALUE / 4 // SAF often does not expose exact StatFs without volume path
    }

    override suspend fun computeFolderSize(folder: FileRef, showHidden: Boolean): Long =
        withContext(IoDispatchers.scan) {
            var total = 0L
            val queue = ArrayDeque<FileRef>()
            queue.add(folder)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                val children = listChildren(cur, showHidden).getOrNull() ?: continue
                for (c in children) {
                    if (c.isDirectory) queue.add(c.ref) else total += c.size
                }
            }
            total
        }

    private fun extractDocId(uri: Uri): String {
        return if (DocumentsContract.isDocumentUri(context, uri)) {
            DocumentsContract.getDocumentId(uri)
        } else {
            DocumentsContract.getTreeDocumentId(uri)
        }
    }

    private fun mapFlags(rawFlags: Int): Set<BackendFlag> {
        val set = mutableSetOf(BackendFlag.COPY)
        if ((rawFlags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) != 0) set += BackendFlag.CREATE
        if ((rawFlags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0) set += BackendFlag.DELETE
        if ((rawFlags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0) set += BackendFlag.RENAME
        if ((rawFlags and DocumentsContract.Document.FLAG_SUPPORTS_MOVE) != 0) set += BackendFlag.MOVE
        return set
    }
}
