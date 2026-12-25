package com.example.core.rename

import android.media.MediaMetadataRetriever
import androidx.exifinterface.media.ExifInterface
import com.example.core.backend.BackendRouter
import com.example.core.backend.HashUtils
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
    val exifWidth: String = "",
    val exifHeight: String = "",
    val exifTimestampMs: Long = 0L,
    val id3Artist: String = "",
    val id3Album: String = "",
    val id3Title: String = "",
    val id3Track: String = "",
    val id3Year: String = "",
    val md5Prefix: String = "",
    val realExtension: String = ""
)

class BatchRenamer(
    private val db: AppDatabase,
    private val router: BackendRouter? = null
) {
    private val illegalChars = Regex("""[/\\:*?"<>|]""")
    private val dateFmt = SimpleDateFormat("yyyyMMdd", Locale.US)
    private val timeFmt = SimpleDateFormat("HHmmss", Locale.US)
    private val exifParseFmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
    private val exifOutFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private val metaCache = ConcurrentHashMap<String, MediaMetaCache>()

    fun clearMetaCache() {
        metaCache.clear()
    }

    suspend fun preloadMeta(nodes: List<FileNode>, needMd5: Boolean = false, needMagicExt: Boolean = false) = withContext(IoDispatchers.scan) {
        nodes.forEach { readCachedMeta(it, needMd5, needMagicExt) }
    }

    fun buildPreview(
        nodes: List<FileNode>,
        rules: List<RenameRule>,
        collectionName: String? = null,
        sortBy: RenameSortBy = RenameSortBy.ORIGINAL
    ): List<RenamePreviewItem> {
        val enabledRules = rules.filter { it.enabled }
        val needsMd5 = enabledRules.any { it is RenameRule.TemplateVars && it.pattern.contains("{MD5:") }
        val needsMagicExt = enabledRules.any { it is RenameRule.CaseAndExt && it.detectRealExtension }
        val needsMeta = needsMagicExt || sortBy == RenameSortBy.EXIF_DATE_TAKEN || enabledRules.any {
            it is RenameRule.TemplateVars && (it.pattern.contains("{EXIF:") || it.pattern.contains("{ID3:") || it.pattern.contains("{MD5:"))
        }

        val orderedNodes = when (sortBy) {
            RenameSortBy.ORIGINAL -> nodes
            RenameSortBy.NATURAL_NAME -> nodes.sortedWith { a, b -> NaturalSort.compareNames(a.name, b.name) }
            RenameSortBy.MODIFIED_TIME -> nodes.sortedBy { it.modified }
            RenameSortBy.SIZE -> nodes.sortedBy { it.size }
            RenameSortBy.EXIF_DATE_TAKEN -> nodes.sortedBy { n ->
                val ts = if (needsMeta) readCachedMeta(n, needsMd5).exifTimestampMs else 0L
                if (ts > 0L) ts else n.modified
            }
        }

        val rawTargets = orderedNodes.mapIndexed { idx, node ->
            var nameNoExt = if (node.isDirectory) node.name else node.name.substringBeforeLast('.', node.name)
            var ext = if (node.isDirectory || !node.name.contains('.')) "" else ".${node.name.substringAfterLast('.')}"
            val meta = if (needsMeta) readCachedMeta(node, needsMd5, needsMagicExt) else null

            for (rule in enabledRules) {
                when (rule) {
                    is RenameRule.FindReplace -> {
                        // 1. Delete between delimiters
                        if (rule.deleteBetweenStart.isNotEmpty() && rule.deleteBetweenEnd.isNotEmpty()) {
                            nameNoExt = deleteBetween(nameNoExt, rule.deleteBetweenStart, rule.deleteBetweenEnd, rule.includeDelimiters)
                        }
                        // 2. Positional delete (left or right)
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
                        // 3. Find & replace (literal / wildcard / regex, firstOnly / all)
                        if (rule.find.isNotEmpty()) {
                            val opts = if (rule.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
                            nameNoExt = when {
                                rule.useRegex -> runCatching {
                                    val r = Regex(rule.find, opts)
                                    if (rule.firstOnly) r.replaceFirst(nameNoExt, rule.replace) else r.replace(nameNoExt, rule.replace)
                                }.getOrDefault(nameNoExt)
                                rule.useWildcard -> runCatching {
                                    val r = Regex(wildcardToRegex(rule.find), opts)
                                    if (rule.firstOnly) r.replaceFirst(nameNoExt, rule.replace) else r.replace(nameNoExt, rule.replace)
                                }.getOrDefault(nameNoExt)
                                else -> {
                                    if (rule.firstOnly) {
                                        val hit = nameNoExt.indexOf(rule.find, ignoreCase = rule.ignoreCase)
                                        if (hit >= 0) nameNoExt.replaceRange(hit, hit + rule.find.length, rule.replace) else nameNoExt
                                    } else {
                                        nameNoExt.replace(rule.find, rule.replace, ignoreCase = rule.ignoreCase)
                                    }
                                }
                            }
                        }
                        // 4. Character set stripping
                        if (rule.stripSpaces) nameNoExt = nameNoExt.filterNot { it.isWhitespace() }
                        if (rule.stripDigits) nameNoExt = nameNoExt.filterNot { it.isDigit() }
                        if (rule.stripLetters) nameNoExt = nameNoExt.filterNot { it in 'a'..'z' || it in 'A'..'Z' }
                        if (rule.stripChars.isNotEmpty()) {
                            val dropSet = rule.stripChars.toSet()
                            nameNoExt = nameNoExt.filterNot { it in dropSet }
                        }
                    }

                    is RenameRule.InsertAffix -> {
                        if (rule.insertOffset != null && rule.insertText.isNotEmpty()) {
                            val pos = if (rule.insertFromEnd) {
                                (nameNoExt.length - rule.insertOffset).coerceIn(0, nameNoExt.length)
                            } else {
                                rule.insertOffset.coerceIn(0, nameNoExt.length)
                            }
                            nameNoExt = nameNoExt.substring(0, pos) + rule.insertText + nameNoExt.substring(pos)
                        }
                        if (rule.insertBeforeMatch.isNotEmpty() && rule.insertText.isNotEmpty()) {
                            val hit = nameNoExt.indexOf(rule.insertBeforeMatch, ignoreCase = true)
                            if (hit >= 0) {
                                nameNoExt = nameNoExt.substring(0, hit) + rule.insertText + nameNoExt.substring(hit)
                            }
                        }
                        if (rule.insertAfterMatch.isNotEmpty() && rule.insertText.isNotEmpty()) {
                            val hit = nameNoExt.indexOf(rule.insertAfterMatch, ignoreCase = true)
                            if (hit >= 0) {
                                val after = hit + rule.insertAfterMatch.length
                                nameNoExt = nameNoExt.substring(0, after) + rule.insertText + nameNoExt.substring(after)
                            }
                        }
                        nameNoExt = rule.prefix + nameNoExt + rule.suffix
                    }

                    is RenameRule.SequenceNumber -> {
                        val rawNum = rule.start + idx * rule.step
                        val formattedCore = when (rule.style) {
                            SequenceStyle.DIGITS -> rawNum.toString().padStart(rule.padding.coerceIn(1, 10), '0')
                            SequenceStyle.UPPER_ALPHA -> toExcelAlpha(rawNum).uppercase()
                            SequenceStyle.LOWER_ALPHA -> toExcelAlpha(rawNum).lowercase()
                            SequenceStyle.ROMAN -> toRoman(rawNum.coerceAtLeast(1))
                        }
                        val token = "${rule.numberPrefix}$formattedCore${rule.numberSuffix}"
                        nameNoExt = when {
                            rule.insertOffset != null -> {
                                val pos = rule.insertOffset.coerceIn(0, nameNoExt.length)
                                nameNoExt.substring(0, pos) + token + nameNoExt.substring(pos)
                            }
                            rule.atStart -> "$token${rule.separator}$nameNoExt"
                            else -> "$nameNoExt${rule.separator}$token"
                        }
                    }

                    is RenameRule.CaseAndExt -> {
                        nameNoExt = applyWidthConvert(nameNoExt, rule.widthMode)
                        if (rule.collapseSpaces) {
                            nameNoExt = nameNoExt.replace(Regex("\\s+"), " ").trim()
                        }
                        if (rule.normalizeSeparatorTo.isNotEmpty()) {
                            nameNoExt = nameNoExt.replace(Regex("[\\s_\\-]+"), rule.normalizeSeparatorTo)
                        }
                        nameNoExt = applyCase(nameNoExt, rule.caseMode)

                        if (!node.isDirectory) {
                            var extBody = ext.removePrefix(".")
                            if (rule.removeExtension) {
                                ext = ""
                            } else {
                                if (rule.detectRealExtension && meta != null && meta.realExtension.isNotEmpty()) {
                                    extBody = meta.realExtension
                                }
                                if (rule.extReplaceFind.isNotEmpty()) {
                                    extBody = extBody.replace(rule.extReplaceFind, rule.extReplaceWith, ignoreCase = true)
                                }
                                if (!rule.newExtension.isNullOrBlank()) {
                                    extBody = rule.newExtension.trim().trimStart('.')
                                }
                                if (!rule.addExtension.isNullOrBlank()) {
                                    val append = rule.addExtension.trim().trimStart('.')
                                    extBody = if (extBody.isEmpty()) append else "$extBody.$append"
                                }
                                extBody = applyCase(extBody, rule.extCaseMode)
                                ext = if (extBody.isEmpty()) "" else ".$extBody"
                            }
                        }
                    }

                    is RenameRule.TemplateVars -> {
                        val parentName = node.parentPath.substringAfterLast('/', "")
                        val indexStr = (idx + 1).toString().padStart(3, '0')
                        val ts = node.modified.takeIf { it > 0 } ?: System.currentTimeMillis()
                        val d = Date(ts)
                        val dateStr = dateFmt.format(d)
                        val timeStr = timeFmt.format(d)
                        val sizeStr = HashUtils.formatSize(node.size).replace(" ", "")
                        var out = rule.pattern
                            .replace("{CollectionName}", collectionName ?: parentName)
                            .replace("{ParentDir}", parentName)
                            .replace("{Index}", indexStr)
                            .replace("{Date}", dateStr)
                            .replace("{Time}", timeStr)
                            .replace("{Size}", sizeStr)
                            .replace("{Name}", nameNoExt)
                            .replace("{Ext}", ext.removePrefix("."))
                        if (meta != null) {
                            out = out
                                .replace("{EXIF:DateTaken}", meta.exifDate.ifBlank { dateStr })
                                .replace("{EXIF:Model}", meta.exifModel)
                                .replace("{EXIF:Width}", meta.exifWidth)
                                .replace("{EXIF:Height}", meta.exifHeight)
                                .replace("{ID3:Artist}", meta.id3Artist)
                                .replace("{ID3:Album}", meta.id3Album)
                                .replace("{ID3:Title}", meta.id3Title.ifBlank { nameNoExt })
                                .replace("{ID3:Track}", meta.id3Track)
                                .replace("{ID3:Year}", meta.id3Year)
                                .replace("{MD5:8}", meta.md5Prefix)
                        }
                        nameNoExt = out
                    }
                }
            }
            "$nameNoExt$ext"
        }

        val counts = rawTargets.groupingBy { it.lowercase() }.eachCount()
        val firstNode = orderedNodes.firstOrNull()
        val siblingsByParent = orderedNodes
            .filter { it.ref.backendType == BackendType.LOCAL }
            .map { it.parentPath }
            .distinct()
            .associateWith { p -> File(p).list()?.toSet() ?: emptySet() }
        val originalNamesByParent = orderedNodes
            .groupBy { it.parentPath }
            .mapValues { (_, list) -> list.map { it.name }.toSet() }

        return orderedNodes.mapIndexed { idx, node ->
            val target = rawTargets[idx]
            val existingSiblings = siblingsByParent[node.parentPath].orEmpty()
            val originalNames = originalNamesByParent[node.parentPath].orEmpty()
            val sameDirTargetCount = orderedNodes.indices.count { j ->
                orderedNodes[j].parentPath == node.parentPath && rawTargets[j].equals(target, ignoreCase = true)
            }
            val conflictReason = when {
                target.isBlank() -> "文件名不能为空"
                illegalChars.containsMatchIn(target) -> "包含非法字符 (/\\:*?\"<>|)"
                target.length > 240 -> "文件名过长"
                sameDirTargetCount > 1 -> "同目录目标重名"
                target != node.name && target in existingSiblings && target !in originalNames -> "与目录已有文件重名"
                firstNode == null -> null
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

    private fun readCachedMeta(node: FileNode, needMd5: Boolean = false, needMagicExt: Boolean = false): MediaMetaCache {
        if (node.isDirectory || node.ref.backendType != BackendType.LOCAL) return MediaMetaCache()
        val cached = metaCache[node.ref.path]
        if (cached != null && (!needMd5 || cached.md5Prefix.isNotEmpty()) && (!needMagicExt || cached.realExtension.isNotEmpty())) return cached
        val file = File(node.ref.path)
        if (!file.exists()) return MediaMetaCache()
        var exifDate = cached?.exifDate ?: ""
        var exifModel = cached?.exifModel ?: ""
        var exifWidth = cached?.exifWidth ?: ""
        var exifHeight = cached?.exifHeight ?: ""
        var exifTs = cached?.exifTimestampMs ?: 0L
        var artist = cached?.id3Artist ?: ""
        var album = cached?.id3Album ?: ""
        var title = cached?.id3Title ?: ""
        var track = cached?.id3Track ?: ""
        var year = cached?.id3Year ?: ""
        var md5 = cached?.md5Prefix ?: ""
        var realExt = cached?.realExtension ?: ""

        if (cached == null) {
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
                    exifWidth = exif.getAttribute(ExifInterface.TAG_IMAGE_WIDTH).orEmpty()
                    exifHeight = exif.getAttribute(ExifInterface.TAG_IMAGE_LENGTH).orEmpty()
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
                    year = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR).orEmpty().trim()
                    val rawTrack = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).orEmpty()
                    track = rawTrack.substringBefore('/').trim().toIntOrNull()?.toString()?.padStart(2, '0').orEmpty()
                }
                runCatching { mmr.release() }
            }
        }
        if (needMd5 && md5.isEmpty() && file.length() <= 64L * 1024 * 1024) {
            md5 = runCatching {
                file.inputStream().buffered().use { HashUtils.streamDigest(it, "MD5").take(8) }
            }.getOrDefault("")
        }
        if (needMagicExt && realExt.isEmpty()) {
            realExt = detectRealExtension(file).orEmpty()
        }
        val result = MediaMetaCache(exifDate, exifModel, exifWidth, exifHeight, exifTs, artist, album, title, track, year, md5, realExt)
        metaCache[node.ref.path] = result
        return result
    }

    fun detectRealExtension(file: File): String? {
        if (!file.isFile || file.length() < 4) return null
        return runCatching {
            val header = ByteArray(32)
            val read = file.inputStream().use { it.read(header) }
            if (read < 4) return null
            val b0 = header[0].toInt() and 0xFF
            val b1 = header[1].toInt() and 0xFF
            val b2 = header[2].toInt() and 0xFF
            val b3 = header[3].toInt() and 0xFF
            val ascii4 = String(header, 0, minOf(4, read), Charsets.ISO_8859_1)
            val ascii12 = String(header, 0, minOf(12, read), Charsets.ISO_8859_1)

            when {
                b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF -> "jpg"
                b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 -> "png"
                ascii4 == "GIF8" -> "gif"
                ascii12.startsWith("RIFF") && read >= 12 && ascii12.substring(8, 12) == "WEBP" -> "webp"
                ascii12.startsWith("RIFF") && read >= 12 && ascii12.substring(8, 12) == "WAVE" -> "wav"
                b0 == 0x42 && b1 == 0x4D -> "bmp"
                ascii4 == "%PDF" -> "pdf"
                ascii4 == "Rar!" -> "rar"
                b0 == 0x37 && b1 == 0x7A && b2 == 0xBC && b3 == 0xAF -> "7z"
                b0 == 0x1F && b1 == 0x8B -> "gz"
                b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3 -> "mkv"
                ascii4 == "fLaC" -> "flac"
                ascii4 == "OggS" -> "ogg"
                ascii12.startsWith("ID3") || (b0 == 0xFF && (b1 == 0xFB || b1 == 0xF3 || b1 == 0xF2)) -> "mp3"
                b0 == 0x4D && b1 == 0x5A -> "exe"
                read >= 12 && ascii12.substring(4, 8) == "ftyp" -> {
                    val brand = ascii12.substring(8, 12).lowercase()
                    when {
                        brand.startsWith("heic") || brand.startsWith("heix") -> "heic"
                        brand.startsWith("avif") -> "avif"
                        brand.startsWith("m4a") -> "m4a"
                        brand.startsWith("qt") -> "mov"
                        else -> "mp4"
                    }
                }
                b0 == 0x50 && b1 == 0x4B && b2 == 0x03 && b3 == 0x04 -> inspectZipSubtype(file)
                read >= 16 && String(header, 0, 15, Charsets.ISO_8859_1) == "SQLite format 3" -> "db"
                else -> null
            }
        }.getOrNull()
    }

    private fun inspectZipSubtype(file: File): String {
        return runCatching {
            java.util.zip.ZipFile(file).use { zf ->
                when {
                    zf.getEntry("AndroidManifest.xml") != null -> "apk"
                    zf.getEntry("word/document.xml") != null -> "docx"
                    zf.getEntry("xl/workbook.xml") != null -> "xlsx"
                    zf.getEntry("ppt/presentation.xml") != null -> "pptx"
                    zf.getEntry("META-INF/MANIFEST.MF") != null -> "jar"
                    else -> "zip"
                }
            }
        }.getOrDefault("zip")
    }

    suspend fun applyBatchTimestamp(nodes: List<FileNode>, targetEpochMs: Long? = null, syncFromExif: Boolean = false): Result<Int> =
        withContext(IoDispatchers.heavy) {
            runCatching {
                var updated = 0
                for (n in nodes) {
                    if (n.ref.backendType != BackendType.LOCAL) continue
                    val f = File(n.ref.path)
                    if (!f.exists()) continue
                    val ts = if (syncFromExif) {
                        readCachedMeta(n, needMd5 = false).exifTimestampMs.takeIf { it > 0L } ?: continue
                    } else {
                        targetEpochMs ?: continue
                    }
                    if (f.setLastModified(ts)) updated++
                }
                updated
            }
        }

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

            // SAF rename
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

    private fun deleteBetween(input: String, startDelim: String, endDelim: String, includeDelims: Boolean): String {
        val sb = StringBuilder()
        var idx = 0
        while (idx < input.length) {
            val s = input.indexOf(startDelim, idx)
            if (s < 0) {
                sb.append(input.substring(idx))
                break
            }
            val e = input.indexOf(endDelim, s + startDelim.length)
            if (e < 0) {
                sb.append(input.substring(idx))
                break
            }
            if (includeDelims) {
                sb.append(input.substring(idx, s))
            } else {
                sb.append(input.substring(idx, s + startDelim.length))
                sb.append(endDelim)
            }
            idx = e + endDelim.length
        }
        return sb.toString()
    }

    private fun applyCase(text: String, mode: CaseMode): String = when (mode) {
        CaseMode.UNCHANGED -> text
        CaseMode.LOWER -> text.lowercase()
        CaseMode.UPPER -> text.uppercase()
        CaseMode.TITLE -> text.split(" ").joinToString(" ") { w ->
            w.lowercase().replaceFirstChar { it.titlecase(Locale.getDefault()) }
        }
        CaseMode.SENTENCE -> text.lowercase().replaceFirstChar { it.titlecase(Locale.getDefault()) }
    }

    private fun applyWidthConvert(text: String, mode: WidthConvertMode): String = when (mode) {
        WidthConvertMode.UNCHANGED -> text
        WidthConvertMode.TO_HALF -> buildString(text.length) {
            for (c in text) {
                when {
                    c == '\u3000' -> append(' ')
                    c in '\uFF01'..'\uFF5E' -> append((c.code - 0xFEE0).toChar())
                    else -> append(c)
                }
            }
        }
        WidthConvertMode.TO_FULL -> buildString(text.length) {
            for (c in text) {
                when {
                    c == ' ' -> append('\u3000')
                    c in '!'..'~' -> append((c.code + 0xFEE0).toChar())
                    else -> append(c)
                }
            }
        }
    }

    private fun toExcelAlpha(n: Int): String {
        var num = n.coerceAtLeast(1)
        val sb = StringBuilder()
        while (num > 0) {
            num--
            sb.append(('A'.code + (num % 26)).toChar())
            num /= 26
        }
        return sb.reverse().toString()
    }

    private fun toRoman(n: Int): String {
        val pairs = listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I")
        var num = n.coerceIn(1, 3999)
        val sb = StringBuilder()
        for ((v, s) in pairs) {
            while (num >= v) {
                sb.append(s)
                num -= v
            }
        }
        return sb.toString()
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
                            put("firstOnly", r.firstOnly)
                            r.deleteFromStartOffset?.let { put("delOffset", it) }
                            put("delCount", r.deleteCount)
                            put("delFromEnd", r.deleteFromEnd)
                            put("delBetweenStart", r.deleteBetweenStart)
                            put("delBetweenEnd", r.deleteBetweenEnd)
                            put("includeDelims", r.includeDelimiters)
                            put("stripSpaces", r.stripSpaces)
                            put("stripDigits", r.stripDigits)
                            put("stripLetters", r.stripLetters)
                            put("stripChars", r.stripChars)
                        }
                        is RenameRule.InsertAffix -> {
                            put("kind", "InsertAffix")
                            put("prefix", r.prefix)
                            put("suffix", r.suffix)
                            r.insertOffset?.let { put("insOffset", it) }
                            put("insFromEnd", r.insertFromEnd)
                            put("insText", r.insertText)
                            put("insBeforeMatch", r.insertBeforeMatch)
                            put("insAfterMatch", r.insertAfterMatch)
                        }
                        is RenameRule.SequenceNumber -> {
                            put("kind", "SequenceNumber")
                            put("start", r.start)
                            put("step", r.step)
                            put("padding", r.padding)
                            put("atStart", r.atStart)
                            r.insertOffset?.let { put("insOffset", it) }
                            put("separator", r.separator)
                            put("numPrefix", r.numberPrefix)
                            put("numSuffix", r.numberSuffix)
                            put("style", r.style.name)
                            put("sortBy", r.sortBy.name)
                        }
                        is RenameRule.CaseAndExt -> {
                            put("kind", "CaseAndExt")
                            put("caseMode", r.caseMode.name)
                            put("widthMode", r.widthMode.name)
                            put("collapseSpaces", r.collapseSpaces)
                            put("normSep", r.normalizeSeparatorTo)
                            r.newExtension?.let { put("newExt", it) }
                            r.addExtension?.let { put("addExt", it) }
                            put("removeExt", r.removeExtension)
                            put("extCaseMode", r.extCaseMode.name)
                            put("extFind", r.extReplaceFind)
                            put("extWith", r.extReplaceWith)
                            put("detectRealExt", r.detectRealExtension)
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
                            firstOnly = o.optBoolean("firstOnly", false),
                            deleteFromStartOffset = if (o.has("delOffset")) o.getInt("delOffset") else null,
                            deleteCount = o.optInt("delCount", 0),
                            deleteFromEnd = o.optBoolean("delFromEnd", false),
                            deleteBetweenStart = o.optString("delBetweenStart", ""),
                            deleteBetweenEnd = o.optString("delBetweenEnd", ""),
                            includeDelimiters = o.optBoolean("includeDelims", true),
                            stripSpaces = o.optBoolean("stripSpaces", false),
                            stripDigits = o.optBoolean("stripDigits", false),
                            stripLetters = o.optBoolean("stripLetters", false),
                            stripChars = o.optString("stripChars", "")
                        )
                        "InsertAffix" -> RenameRule.InsertAffix(
                            id = id,
                            enabled = enabled,
                            prefix = o.optString("prefix", ""),
                            suffix = o.optString("suffix", ""),
                            insertOffset = if (o.has("insOffset")) o.getInt("insOffset") else null,
                            insertFromEnd = o.optBoolean("insFromEnd", false),
                            insertText = o.optString("insText", ""),
                            insertBeforeMatch = o.optString("insBeforeMatch", ""),
                            insertAfterMatch = o.optString("insAfterMatch", "")
                        )
                        "SequenceNumber" -> RenameRule.SequenceNumber(
                            id = id,
                            enabled = enabled,
                            start = o.optInt("start", 1),
                            step = o.optInt("step", 1),
                            padding = o.optInt("padding", 3),
                            atStart = o.optBoolean("atStart", true),
                            insertOffset = if (o.has("insOffset")) o.getInt("insOffset") else null,
                            separator = o.optString("separator", "_"),
                            numberPrefix = o.optString("numPrefix", ""),
                            numberSuffix = o.optString("numSuffix", ""),
                            style = runCatching { SequenceStyle.valueOf(o.optString("style", "DIGITS")) }.getOrDefault(SequenceStyle.DIGITS),
                            sortBy = runCatching { RenameSortBy.valueOf(o.optString("sortBy", "NATURAL_NAME")) }.getOrDefault(RenameSortBy.NATURAL_NAME)
                        )
                        "CaseAndExt" -> RenameRule.CaseAndExt(
                            id = id,
                            enabled = enabled,
                            caseMode = runCatching { CaseMode.valueOf(o.optString("caseMode", "UNCHANGED")) }.getOrDefault(CaseMode.UNCHANGED),
                            widthMode = runCatching { WidthConvertMode.valueOf(o.optString("widthMode", "UNCHANGED")) }.getOrDefault(WidthConvertMode.UNCHANGED),
                            collapseSpaces = o.optBoolean("collapseSpaces", false),
                            normalizeSeparatorTo = o.optString("normSep", ""),
                            newExtension = if (o.has("newExt")) o.getString("newExt") else null,
                            addExtension = if (o.has("addExt")) o.getString("addExt") else null,
                            removeExtension = o.optBoolean("removeExt", false),
                            extCaseMode = runCatching { CaseMode.valueOf(o.optString("extCaseMode", "UNCHANGED")) }.getOrDefault(CaseMode.UNCHANGED),
                            extReplaceFind = o.optString("extFind", ""),
                            extReplaceWith = o.optString("extWith", ""),
                            detectRealExtension = o.optBoolean("detectRealExt", false)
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
