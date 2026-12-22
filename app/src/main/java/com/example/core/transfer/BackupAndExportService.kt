package com.example.core.transfer

import android.content.Context
import com.example.core.backend.HashUtils
import com.example.core.backend.IoDispatchers
import com.example.core.database.*
import com.example.core.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BackupAndExportService(
    private val context: Context,
    private val db: AppDatabase,
    private val prefsRepo: com.example.core.prefs.PreferencesRepository? = null
) {
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    suspend fun exportDirectoryManifest(
        folder: File,
        nodes: List<FileNode>,
        asCsv: Boolean
    ): Result<File> = withContext(IoDispatchers.scan) {
        runCatching {
            val outDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "exports").apply { mkdirs() }
            val ext = if (asCsv) "csv" else "txt"
            val outFile = File(outDir, "${folder.name}_manifest_${System.currentTimeMillis()}.$ext")
            outFile.bufferedWriter().use { w ->
                if (asCsv) {
                    w.appendLine("Name,Type,SizeBytes,Modified,Hidden,Collection,Path")
                    nodes.forEach { n ->
                        val type = if (n.isDirectory) "DIR" else n.mimeType
                        val col = n.collectionName.orEmpty().replace(",", " ")
                        val name = n.name.replace(",", " ")
                        val path = n.ref.path.replace(",", " ")
                        w.appendLine("$name,$type,${n.size},${dateFmt.format(Date(n.modified))},${n.isHidden},$col,$path")
                    }
                } else {
                    w.appendLine("目录清单: ${folder.absolutePath}")
                    w.appendLine("导出时间: ${dateFmt.format(Date())}")
                    w.appendLine("条目总数: ${nodes.size}")
                    w.appendLine("------------------------------------------------------------")
                    nodes.forEach { n ->
                        val tag = if (n.isDirectory) "[目录]" else "[${HashUtils.formatSize(n.size)}]"
                        val hiddenTag = if (n.isHidden) " (隐藏)" else ""
                        val colTag = n.collectionName?.let { " -> 合集:$it" } ?: ""
                        w.appendLine("$tag ${n.name}$hiddenTag$colTag")
                    }
                }
            }
            outFile
        }
    }

    suspend fun exportBackupJson(): Result<File> = withContext(IoDispatchers.heavy) {
        runCatching {
            val root = JSONObject()
            root.put("version", 2)
            root.put("exportedAt", System.currentTimeMillis())

            val cols = db.collectionDao().getAllSync()
            val colsArr = JSONArray()
            val idToPath = cols.associate { it.id to it.sourcePath }
            cols.forEach { c ->
                colsArr.put(JSONObject().apply {
                    put("name", c.name)
                    put("type", c.type.name)
                    put("sourceType", c.sourceType.name)
                    put("confidence", c.confidence)
                    put("status", c.status.name)
                    put("backendType", c.backendType.name)
                    put("sourcePath", c.sourcePath)
                    put("sourceUri", c.sourceUri)
                    put("coverPath", c.coverPath)
                    put("memberCount", c.memberCount)
                    put("totalSize", c.totalSize)
                    put("sourceLabel", c.sourceLabel)
                    put("userModified", c.userModified)
                })
            }
            root.put("collections", colsArr)

            val tags = db.collectionDao().getAllTagsSync()
            val idToTag = tags.associateBy { it.id }
            val tagsArr = JSONArray()
            tags.forEach { t ->
                tagsArr.put(JSONObject().apply {
                    put("name", t.name)
                    put("dimension", t.dimension.name)
                    t.colorHex?.let { put("colorHex", it) }
                })
            }
            root.put("tags", tagsArr)

            val colTags = db.collectionDao().getAllCollectionTagsSync()
            val colTagsArr = JSONArray()
            colTags.forEach { ct ->
                val path = idToPath[ct.collectionId] ?: return@forEach
                val tag = idToTag[ct.tagId] ?: return@forEach
                colTagsArr.put(JSONObject().apply {
                    put("collectionPath", path)
                    put("tagName", tag.name)
                    put("tagDimension", tag.dimension.name)
                })
            }
            root.put("collectionTags", colTagsArr)

            val memories = db.collectionDao().getCorrectionMemoriesSync()
            val memArr = JSONArray()
            memories.forEach { m ->
                memArr.put(JSONObject().apply {
                    put("patternType", m.patternType.name)
                    put("pattern", m.pattern)
                    put("action", m.action.name)
                    put("correctedType", m.correctedType?.name)
                    put("hitCount", m.hitCount)
                })
            }
            root.put("memories", memArr)

            val bookmarks = db.bookmarkDao().getAllSync()
            val bmArr = JSONArray()
            bookmarks.forEach { b ->
                bmArr.put(JSONObject().apply {
                    put("title", b.title)
                    put("path", b.path)
                    put("uri", b.uri)
                    put("backendType", b.backendType.name)
                })
            }
            root.put("bookmarks", bmArr)

            if (prefsRepo != null) {
                val p = prefsRepo.prefsFlow.first().renamePresetsJson
                root.put("renamePresetsJson", p)
            }

            val outDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "backups").apply { mkdirs() }
            val outFile = File(outDir, "foliovault_backup_${System.currentTimeMillis()}.json")
            outFile.writeText(root.toString(2))
            outFile
        }
    }

    suspend fun importBackupJson(jsonText: String): Result<Int> = withContext(IoDispatchers.heavy) {
        runCatching {
            val root = JSONObject(jsonText)
            var restored = 0
            val cols = root.optJSONArray("collections")
            if (cols != null) {
                for (i in 0 until cols.length()) {
                    val o = cols.getJSONObject(i)
                    val path = o.getString("sourcePath")
                    val existing = db.collectionDao().getBySourcePath(path)
                    db.collectionDao().upsert(
                        CollectionEntity(
                            id = existing?.id ?: 0L,
                            name = o.getString("name"),
                            type = CollectionType.valueOf(o.getString("type")),
                            sourceType = CollectionSourceType.valueOf(o.getString("sourceType")),
                            confidence = o.optDouble("confidence", 0.85).toFloat(),
                            status = CollectionStatus.valueOf(o.getString("status")),
                            backendType = BackendType.valueOf(o.optString("backendType", "LOCAL")),
                            sourcePath = path,
                            sourceUri = o.optString("sourceUri").takeIf { it.isNotEmpty() },
                            coverPath = o.optString("coverPath").takeIf { it.isNotEmpty() },
                            memberCount = o.optInt("memberCount", 0),
                            totalSize = o.optLong("totalSize", 0L),
                            sourceLabel = o.optString("sourceLabel").takeIf { it.isNotEmpty() },
                            userModified = o.optBoolean("userModified", true)
                        )
                    )
                    restored++
                }
            }

            val tagsArr = root.optJSONArray("tags")
            if (tagsArr != null) {
                for (i in 0 until tagsArr.length()) {
                    val o = tagsArr.getJSONObject(i)
                    val dim = runCatching { TagDimension.valueOf(o.getString("dimension")) }.getOrDefault(TagDimension.CUSTOM)
                    db.collectionDao().insertTag(
                        TagEntity(
                            name = o.getString("name"),
                            dimension = dim,
                            colorHex = if (o.has("colorHex")) o.getLong("colorHex") else null
                        )
                    )
                }
            }

            val ctArr = root.optJSONArray("collectionTags")
            if (ctArr != null) {
                for (i in 0 until ctArr.length()) {
                    val o = ctArr.getJSONObject(i)
                    val col = db.collectionDao().getBySourcePath(o.getString("collectionPath")) ?: continue
                    val dim = runCatching { TagDimension.valueOf(o.getString("tagDimension")) }.getOrDefault(TagDimension.CUSTOM)
                    val tag = db.collectionDao().getTag(o.getString("tagName"), dim) ?: continue
                    db.collectionDao().insertCollectionTag(CollectionTagCrossRef(col.id, tag.id))
                }
            }

            val mems = root.optJSONArray("memories")
            if (mems != null) {
                for (i in 0 until mems.length()) {
                    val o = mems.getJSONObject(i)
                    db.collectionDao().upsertCorrectionMemory(
                        CorrectionMemoryEntity(
                            patternType = CorrectionPatternType.valueOf(o.getString("patternType")),
                            pattern = o.getString("pattern"),
                            action = CorrectionAction.valueOf(o.getString("action")),
                            correctedType = o.optString("correctedType").takeIf { it.isNotEmpty() }
                                ?.let { CollectionType.valueOf(it) },
                            hitCount = o.optInt("hitCount", 1)
                        )
                    )
                }
            }

            val bms = root.optJSONArray("bookmarks")
            if (bms != null) {
                for (i in 0 until bms.length()) {
                    val o = bms.getJSONObject(i)
                    db.bookmarkDao().upsert(
                        BookmarkEntity(
                            title = o.getString("title"),
                            path = o.getString("path"),
                            uri = o.optString("uri").takeIf { it.isNotEmpty() },
                            backendType = BackendType.valueOf(o.optString("backendType", "LOCAL"))
                        )
                    )
                }
            }

            val presetsJson = root.optString("renamePresetsJson", "")
            if (presetsJson.isNotBlank() && prefsRepo != null) {
                prefsRepo.setRenamePresetsJson(presetsJson)
            }
            restored
        }
    }
}
