package com.example.core.rename

import android.media.MediaMetadataRetriever
import androidx.exifinterface.media.ExifInterface
import com.example.core.backend.BackendRouter
import com.example.core.backend.IoDispatchers
import com.example.core.backend.NaturalSort
import com.example.core.database.AppDatabase
import com.example.core.model.*
import com.example.core.resolver.MetadataSampler
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private data class MediaMetaCache(
    val exifDate: String = "",
    val exifModel: String = "",
    val exifTimestampMs: Long = 0L,
    val id3Artist: String = "",
    val id3Album: String = "",
    val id3Title: String = "",
    val id3Track: String = ""
)

class BatchRenamer(
    private val db: AppDatabase,
    private val router: BackendRouter? = null
) {
    private val illegalChars = Regex("""[/\\:*?"<>|]""")
    private val dateFmt = SimpleDateFormat("yyyyMMdd", Locale.US)
    private val exifParseFmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
    private val exifOutFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private val metaCache = ConcurrentHashMap<String, MediaMetaCache>()

    fun clearMetaCache() {
        metaCache.clear()
    }

    suspend fun preloadMeta(nodes: List<FileNode>) = withContext(IoDispatchers.scan) {
        nodes.forEach { readCachedMeta(it) }
    }

    fun buildPreview(
        nodes: List<FileNode>,
        rules: List<RenameRule>,
        collectionName: String? = null,
        sortBy: RenameSortBy = RenameSortBy.ORIGINAL
    ): List<RenamePreviewItem> {
        val enabledRules = rules.filter { it.enabled }
        val needsMeta = sortBy == RenameSortBy.EXIF_DATE_TAKEN || enabledRules.any {
            it is RenameRule.TemplateVars && (it.pattern.contains("{EXIF:") || it.pattern.contains("{ID3:"))
        }

        val orderedNodes = when (sortBy) {
            RenameSortBy.ORIGINAL -> nodes
            RenameSortBy.NATURAL_NAME -> nodes.sortedWith { a, b -> NaturalSort.compareNames(a.name, b.name) }
            RenameSortBy.MODIFIED_TIME -> nodes.sortedBy { it.modified }
            RenameSortBy.EXIF_DATE_TAKEN -> nodes.sortedBy { n ->
                val ts = if (needsMeta) readCachedMeta(n).exifTimestampMs else 0L
                if (ts > 0L) ts else n.modified
            }
        }

        val rawTargets = orderedNodes.mapIndexed { idx, node ->
            var nameNoExt = if (node.isDirectory) node.name else node.name.substringBeforeLast('.', node.name)
            var ext = if (node.isDirectory || !node.name.contains('.')) "" else ".${node.name.substringAfterLast('.')}"
            val meta = if (needsMeta) readCachedMeta(node) else null

            for (rule in enabledRules) {
                when (rule) {
                    is RenameRule.FindReplace -> {
                        if (rule.deleteFromStartOffset != null && rule.deleteCount > 0 && nameNoExt.isNotEmpty()) {
                            if (rule.deleteFromEnd) {
                                val end = (nameNoExt.length - rule.deleteFromStartOffset).coerceIn(0, nameNoExt.length)
                                val start = (end - rule.deleteCount).coerceIn(0, end)
                                nameNoExt = nameNoExt.removeRange(start, end)
                            } else {
                                val start = rule.deleteFromStartOffset.coerceIn(0, nameNoExt.length)
                                val end = (start + rule.deleteCount).coerceIn(start, nameNoExt.length)
                                nameNoExt = nameNoExt.removeRange(start, end)
                            }
                        }
                        if (rule.find.isNotEmpty()) {
                            val opts = if (rule.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
                            nameNoExt = when {
                                rule.useRegex -> runCatching { nameNoExt.replace(Regex(rule.find, opts), rule.replace) }.getOrDefault(nameNoExt)
                                rule.useWildcard -> {
                                    val regexPattern = wildcardToRegex(rule.find)
                                    runCatching { nameNoExt.replace(Regex(regexPattern, opts), rule.replace) }.getOrDefault(nameNoExt)
                                }
                                else -> nameNoExt.replace(rule.find, rule.replace, ignoreCase = rule.ignoreCase)
                            }
                        }
                    }
                    is RenameRule.InsertAffix -> {
                        if (rule.insertOffset != null && rule.insertText.isNotEmpty()) {
                            val pos = rule.insertOffset.coerceIn(0, nameNoExt.length)
                            nameNoExt = nameNoExt.substring(0, pos) + rule.insertText + nameNoExt.substring(pos)
                        }
                        nameNoExt = rule.prefix + nameNoExt + rule.suffix
                    }
                    is RenameRule.SequenceNumber -> {
                        val num = (rule.start + idx * rule.step).toString().padStart(rule.padding.coerceIn(1, 8), '0')
                        nameNoExt = if (rule.atStart) "$num${rule.separator}$nameNoExt" else "$nameNoExt${rule.separator}$num"
                    }
                    is RenameRule.CaseAndExt -> {
                        nameNoExt = when (rule.caseMode) {
                            CaseMode.UNCHANGED -> nameNoExt
                            CaseMode.LOWER -> nameNoExt.lowercase()
                            CaseMode.UPPER -> nameNoExt.uppercase()
                            CaseMode.TITLE -> nameNoExt.split(" ").joinToString(" ") { w ->
                                w.lowercase().replaceFirstChar { it.titlecase(Locale.getDefault()) }
                            }
                        }
                        if (!node.isDirectory) {
                            if (rule.removeExtension) ext = ""
                            else if (!rule.newExtension.isNullOrBlank()) {
                                val cleanExt = rule.newExtension.trim().trimStart('.')
                                ext = if (cleanExt.isEmpty()) "" else ".$cleanExt"
                            }
                        }
                    }
                    is RenameRule.TemplateVars -> {
                        val parentName = node.parentPath.substringAfterLast('/', "")
                        val indexStr = (idx + 1).toString().padStart(3, '0')
                        val dateStr = dateFmt.format(Date(node.modified.takeIf { it > 0 } ?: System.currentTimeMillis()))
                        var out = rule.pattern
                            .replace("{CollectionName}", collectionName ?: parentName)
                            .replace("{ParentDir}", parentName)
                            .replace("{Index}", indexStr)
                            .replace("{Date}", dateStr)
                            .replace("{Name}", nameNoExt)
                        if (meta != null) {
                            out = out
                                .replace("{EXIF:DateTaken}", meta.exifDate.ifBlank { dateStr })
                                .replace("{EXIF:Model}", meta.exifModel)
                                .replace("{ID3:Artist}", meta.id3Artist)
                                .replace("{ID3:Album}", meta.id3Album)
                                .replace("{ID3:Title}", meta.id3Title.ifBlank { nameNoExt })
                                .replace("{ID3:Track}", meta.id3Track)
                        }
                        nameNoExt = out
                    }
                }
            }
            "$nameNoExt$ext"
        }

        val counts = rawTargets.groupingBy { it.lowercase() }.eachCount()
        val firstNode = orderedNodes.firstOrNull()
        val existingSiblings = if (firstNode?.ref?.backendType == BackendType.LOCAL) {
            firstNode.parentPath.let { p -> File(p).list()?.toSet() ?: emptySet() }
        } else emptySet()
        val originalNames = orderedNodes.map { it.name }.toSet()

        return orderedNodes.mapIndexed { idx, node ->
            val target = rawTargets[idx]
            val conflictReason = when {
                target.isBlank() -> "文件名不能为空"
                illegalChars.containsMatchIn(target) -> "包含非法字符"
                target.length > 240 -> "文件名过长"
                (counts[target.lowercase()] ?: 0) > 1 -> "批量目标重名"
                target != node.name && target in existingSiblings && target !in originalNames -> "与目录已有文件重名"
                else -> null
            }
            RenamePreviewItem(
                originalPath = node.ref.path,
                originalName = node.name,
                targetName = target,
                collectionId = node.collectionId,
                backendType = node.ref.backendType,
                uri = node.ref.uri,
                hasConflict = conflictReason != null,
                conflictReason = conflictReason
            )
        }
    }

    private fun readCachedMeta(node: FileNode): MediaMetaCache {
        if (node.isDirectory || node.ref.backendType != BackendType.LOCAL) return MediaMetaCache()
        return metaCache.getOrPut(node.ref.path) {
            val file = File(node.ref.path)
            if (!file.exists()) return@getOrPut MediaMetaCache()
            var exifDate = ""
            var exifModel = ""
            var exifTs = 0L
            var artist = ""
            var album = ""
            var title = ""
            var track = ""

            if (MetadataSampler.isImage(file.name)) {
                runCatching {
                    val exif = ExifInterface(file)
                    val rawDt = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                        ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                    if (!rawDt.isNullOrBlank()) {
                        val parsed = runCatching { exifParseFmt.parse(rawDt) }.getOrNull()
                        if (parsed != null) {
                            exifTs = parsed.time
                            exifDate = exifOutFmt.format(parsed)
                        }
                    }
                    exifModel = exif.getAttribute(ExifInterface.TAG_MODEL)
                        ?.replace(illegalChars, "_")?.trim().orEmpty()
                }
            } else if (MetadataSampler.isAudio(file.name)) {
                val mmr = MediaMetadataRetriever()
                runCatching {
                    mmr.setDataSource(file.absolutePath)
                    artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        ?.replace(illegalChars, "_")?.trim().orEmpty()
                    album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                        ?.replace(illegalChars, "_")?.trim().orEmpty()
                    title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                        ?.replace(illegalChars, "_")?.trim().orEmpty()
                    val rawTrack = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).orEmpty()
                    track = rawTrack.substringBefore('/').trim().toIntOrNull()?.toString()?.padStart(2, '0').orEmpty()
                }
                runCatching { mmr.release() }
            }
            MediaMetaCache(exifDate, exifModel, exifTs, artist, album, title, track)
        }
    }

    /**
     * Executes atomic batch rename handling A->B / B->A cyclic renames via temporary filenames
     * on LOCAL storage, or DocumentsContract.renameDocument on SAF, updating CollectionMember & FileIndex.
     */
    suspend fun execute(preview: List<RenamePreviewItem>): Result<RenameBatch> = withContext(IoDispatchers.heavy) {
        runCatching {
            val valid = preview.filter { it.originalName != it.targetName }
            if (valid.any { it.hasConflict }) {
                throw IllegalStateException("存在冲突或非法名称，请先修正")
            }
            if (valid.isEmpty()) return@runCatching RenameBatch(UUID.randomUUID().toString(), System.currentTimeMillis(), emptyList())

            val token = UUID.randomUUID().toString().take(8)
            val localItems = valid.filter { it.backendType == BackendType.LOCAL }
            val safItems = valid.filter { it.backendType == BackendType.SAF }

            val completedMappings = mutableListOf<RenameMapping>()

            // Local atomic 2-phase rename
            if (localItems.isNotEmpty()) {
                val tempMoves = mutableListOf<Triple<File, File, File>>()
                for ((idx, item) in localItems.withIndex()) {
                    val origFile = File(item.originalPath)
                    if (!origFile.exists()) throw IllegalStateException("文件不存在: ${item.originalName}")
                    val parent = origFile.parentFile!!
                    val tempFile = File(parent, ".rename_tmp_${token}_$idx")
                    val finalFile = File(parent, item.targetName)
                    if (!origFile.renameTo(tempFile)) {
                        tempMoves.forEach { (o, t, _) -> t.renameTo(o) }
                        throw IllegalStateException("重命名中转失败: ${item.originalName}")
                    }
                    tempMoves.add(Triple(origFile, tempFile, finalFile))
                }
                for ((origFile, tempFile, finalFile) in tempMoves) {
                    if (!tempFile.renameTo(finalFile)) {
                        throw IllegalStateException("完成重命名失败: ${finalFile.name}")
                    }
                    completedMappings.add(RenameMapping(origFile.absolutePath, finalFile.absolutePath, BackendType.LOCAL))
                    db.collectionDao().updateMemberPath(origFile.absolutePath, finalFile.absolutePath, finalFile.name)
                    db.fileIndexDao().updatePath(
                        oldPath = origFile.absolutePath,
                        newPath = finalFile.absolutePath,
                        newName = finalFile.name,
                        newParent = finalFile.parentFile?.absolutePath ?: "",
                        isHidden = finalFile.name.startsWith(".")
                    )
                }
            }

            // SAF rename fallback
            if (safItems.isNotEmpty()) {
                val saf = router?.safBackend ?: throw IllegalStateException("SAF 后端不可用")
                for (item in safItems) {
                    val ref = FileRef(BackendType.SAF, item.originalPath, item.uri)
                    val newRef = saf.rename(ref, item.targetName).getOrThrow()
                    completedMappings.add(
                        RenameMapping(
                            originalPath = item.originalPath,
                            newPath = newRef.path,
                            backendType = BackendType.SAF,
                            oldUri = item.uri,
                            newUri = newRef.uri
                        )
                    )
                    db.collectionDao().updateMemberPath(item.originalPath, newRef.path, item.targetName)
                    db.fileIndexDao().updatePath(
                        oldPath = item.originalPath,
                        newPath = newRef.path,
                        newName = item.targetName,
                        newParent = newRef.path.substringBeforeLast('/', ""),
                        isHidden = item.targetName.startsWith(".")
                    )
                }
            }

            RenameBatch(
                id = token,
                timestamp = System.currentTimeMillis(),
                mappings = completedMappings
            )
        }
    }

    suspend fun undo(batch: RenameBatch): Result<Unit> = withContext(IoDispatchers.heavy) {
        runCatching {
            val reversedPreview = batch.mappings.map { m ->
                val nowName = m.newPath.substringAfterLast('/')
                val origName = m.originalPath.substringAfterLast('/')
                RenamePreviewItem(
                    originalPath = m.newPath,
                    originalName = nowName,
                    targetName = origName,
                    backendType = m.backendType,
                    uri = m.newUri
                )
            }
            execute(reversedPreview).getOrThrow()
            Unit
        }
    }

    private fun wildcardToRegex(pattern: String): String {
        val sb = StringBuilder()
        for (ch in pattern) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append(".")
                '.', '+', '(', ')', '|', '^', '$', '@', '%', '\\', '[', ']', '{', '}' -> sb.append('\\').append(ch)
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    companion object {
        fun serializeRules(rules: List<RenameRule>): String {
            val arr = JSONArray()
            rules.forEach { r ->
                val o = JSONObject().apply {
                    put("id", r.id)
                    put("enabled", r.enabled)
                    when (r) {
                        is RenameRule.FindReplace -> {
                            put("kind", "FindReplace")
                            put("find", r.find)
                            put("replace", r.replace)
                            put("useRegex", r.useRegex)
                            put("useWildcard", r.useWildcard)
                            put("ignoreCase", r.ignoreCase)
                            r.deleteFromStartOffset?.let { put("delOffset", it) }
                            put("delCount", r.deleteCount)
                            put("delFromEnd", r.deleteFromEnd)
                        }
                        is RenameRule.InsertAffix -> {
                            put("kind", "InsertAffix")
                            put("prefix", r.prefix)
                            put("suffix", r.suffix)
                            r.insertOffset?.let { put("insOffset", it) }
                            put("insText", r.insertText)
                        }
                        is RenameRule.SequenceNumber -> {
                            put("kind", "SequenceNumber")
                            put("start", r.start)
                            put("step", r.step)
                            put("padding", r.padding)
                            put("atStart", r.atStart)
                            put("separator", r.separator)
                            put("sortBy", r.sortBy.name)
                        }
                        is RenameRule.CaseAndExt -> {
                            put("kind", "CaseAndExt")
                            put("caseMode", r.caseMode.name)
                            r.newExtension?.let { put("newExt", it) }
                            put("removeExt", r.removeExtension)
                        }
                        is RenameRule.TemplateVars -> {
                            put("kind", "TemplateVars")
                            put("pattern", r.pattern)
                        }
                    }
                }
                arr.put(o)
            }
            return arr.toString()
        }

        fun deserializeRules(json: String): List<RenameRule> {
            return runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id", UUID.randomUUID().toString().take(6))
                    val enabled = o.optBoolean("enabled", true)
                    when (o.optString("kind")) {
                        "FindReplace" -> RenameRule.FindReplace(
                            id = id,
                            enabled = enabled,
                            find = o.optString("find", ""),
                            replace = o.optString("replace", ""),
                            useRegex = o.optBoolean("useRegex", false),
                            useWildcard = o.optBoolean("useWildcard", false),
                            ignoreCase = o.optBoolean("ignoreCase", true),
                            deleteFromStartOffset = if (o.has("delOffset")) o.getInt("delOffset") else null,
                            deleteCount = o.optInt("delCount", 0),
                            deleteFromEnd = o.optBoolean("delFromEnd", false)
                        )
                        "InsertAffix" -> RenameRule.InsertAffix(
                            id = id,
                            enabled = enabled,
                            prefix = o.optString("prefix", ""),
                            suffix = o.optString("suffix", ""),
                            insertOffset = if (o.has("insOffset")) o.getInt("insOffset") else null,
                            insertText = o.optString("insText", "")
                        )
                        "SequenceNumber" -> RenameRule.SequenceNumber(
                            id = id,
                            enabled = enabled,
                            start = o.optInt("start", 1),
                            step = o.optInt("step", 1),
                            padding = o.optInt("padding", 3),
                            atStart = o.optBoolean("atStart", true),
                            separator = o.optString("separator", "_"),
                            sortBy = runCatching { RenameSortBy.valueOf(o.optString("sortBy", "NATURAL_NAME")) }.getOrDefault(RenameSortBy.NATURAL_NAME)
                        )
                        "CaseAndExt" -> RenameRule.CaseAndExt(
                            id = id,
                            enabled = enabled,
                            caseMode = runCatching { CaseMode.valueOf(o.optString("caseMode", "UNCHANGED")) }.getOrDefault(CaseMode.UNCHANGED),
                            newExtension = if (o.has("newExt")) o.getString("newExt") else null,
                            removeExtension = o.optBoolean("removeExt", false)
                        )
                        "TemplateVars" -> RenameRule.TemplateVars(
                            id = id,
                            enabled = enabled,
                            pattern = o.optString("pattern", "{CollectionName}_{Index}")
                        )
                        else -> null
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
