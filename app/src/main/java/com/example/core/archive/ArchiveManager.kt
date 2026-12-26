package com.example.core.archive

import android.os.StatFs
import com.example.core.backend.IoDispatchers
import com.example.core.model.*
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.*
import java.nio.charset.Charset

data class ArchiveExtractResult(
    val outputDir: File,
    val extractedCount: Int,
    val wrappedInSubfolder: Boolean
)

data class ArchiveInspection(
    val entries: List<ArchiveEntryNode>,
    val isEncrypted: Boolean = false,
    val isSplitArchive: Boolean = false,
    val detectedCharset: String = "UTF-8"
)

class ArchivePasswordRequiredException(message: String) : IllegalStateException(message)

class ArchiveManager {

    /**
     * Auto-detects the cleanest filename charset for ZIP/CBZ archives created on
     * Windows (GB18030/GBK), macOS/Linux (UTF-8), Japanese (Shift_JIS), Traditional Chinese (Big5),
     * or Korean (EUC-KR) tools without setting the UTF-8 flag.
     */
    fun detectBestZipCharset(archiveFile: File): String {
        return runCatching {
            val probeUtf8 = ZipFile(archiveFile).apply { this.charset = Charsets.UTF_8 }
            val headers = probeUtf8.fileHeaders
            if (headers.isEmpty()) return@runCatching "UTF-8"
            if (headers.all { it.isFileNameUTF8Encoded }) return@runCatching "UTF-8"

            val candidates = listOf("UTF-8", "GB18030", "Shift_JIS", "Big5", "EUC-KR")
            var bestCharset = "UTF-8"
            var bestScore = Int.MIN_VALUE

            for (name in candidates) {
                val cs = runCatching { Charset.forName(name) }.getOrNull() ?: continue
                val zf = ZipFile(archiveFile).apply { this.charset = cs }
                val score = scoreDecodedNames(zf.fileHeaders.take(60).map { it.fileName })
                // Prefer UTF-8 slightly on ties
                val adjusted = if (name == "UTF-8") score + 2 else score
                if (adjusted > bestScore) {
                    bestScore = adjusted
                    bestCharset = name
                }
            }
            bestCharset
        }.getOrDefault("UTF-8")
    }

    private fun scoreDecodedNames(names: List<String>): Int {
        var score = 0
        for (s in names) {
            for (ch in s) {
                val code = ch.code
                when {
                    ch == '\uFFFD' -> score -= 50 // replacement char = guaranteed wrong charset
                    code < 0x20 -> score -= 30
                    code in 0x0020..0x007E -> score += 1 // clean ASCII
                    code in 0x4E00..0x9FFF -> score += 6 // valid CJK ideograph
                    code in 0x3040..0x30FF -> score += 6 // Japanese Kana
                    code in 0xAC00..0xD7AF -> score += 6 // Korean Hangul
                    code in 0x3000..0x303F || code in 0xFF00..0xFFEF -> score += 3 // CJK punct / fullwidth
                    code in 0x00C0..0x00FF -> score -= 12 // classic Latin-1 mojibake
                    code in 0x2500..0x257F -> score -= 15 // classic CP437 box-drawing mojibake
                    code in 0x2580..0x259F -> score -= 15
                    code in 0x0370..0x03FF || code in 0x0400..0x04FF -> score -= 4
                    else -> score -= 1
                }
            }
        }
        return score
    }

    suspend fun inspectArchive(archiveFile: File, charsetName: String = "AUTO"): Result<ArchiveInspection> =
        withContext(IoDispatchers.scan) {
            runCatching {
                val lower = archiveFile.name.lowercase()
                val resolvedCharsetName = if (charsetName.equals("AUTO", ignoreCase = true)) {
                    if (lower.endsWith(".zip") || lower.endsWith(".cbz")) detectBestZipCharset(archiveFile) else "UTF-8"
                } else charsetName
                val charset = runCatching { Charset.forName(resolvedCharsetName) }.getOrDefault(Charsets.UTF_8)
                when {
                    lower.endsWith(".zip") || lower.endsWith(".cbz") -> {
                        val zf = ZipFile(archiveFile).apply { this.charset = charset }
                        val headers = zf.fileHeaders
                        val nodes = headers.map { fh ->
                            ArchiveEntryNode(
                                path = fh.fileName,
                                name = fh.fileName.trimEnd('/').substringAfterLast('/'),
                                isDirectory = fh.isDirectory,
                                size = fh.uncompressedSize.coerceAtLeast(0L),
                                compressedSize = fh.compressedSize.coerceAtLeast(0L),
                                modified = fh.lastModifiedTimeEpoch
                            )
                        }
                        ArchiveInspection(
                            entries = nodes,
                            isEncrypted = zf.isEncrypted,
                            isSplitArchive = zf.isSplitArchive,
                            detectedCharset = resolvedCharsetName
                        )
                    }
                    lower.endsWith(".7z") -> {
                        val nodes = mutableListOf<ArchiveEntryNode>()
                        var encrypted7z = false
                        try {
                            SevenZFile.builder().setFile(archiveFile).get().use { sz ->
                                var entry = sz.nextEntry
                                while (entry != null) {
                                    nodes.add(
                                        ArchiveEntryNode(
                                            path = entry.name,
                                            name = entry.name.trimEnd('/').substringAfterLast('/'),
                                            isDirectory = entry.isDirectory,
                                            size = entry.size.coerceAtLeast(0L),
                                            compressedSize = entry.size.coerceAtLeast(0L),
                                            modified = if (entry.hasLastModifiedDate) entry.lastModifiedDate.time else 0L
                                        )
                                    )
                                    entry = sz.nextEntry
                                }
                            }
                        } catch (_: PasswordRequiredException) {
                            encrypted7z = true
                        }
                        ArchiveInspection(nodes, isEncrypted = encrypted7z, detectedCharset = "UTF-8")
                    }
                    lower.endsWith(".tar") || lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> {
                        val nodes = mutableListOf<ArchiveEntryNode>()
                        openTarInputStream(archiveFile, resolvedCharsetName).use { tis ->
                            var entry = tis.nextEntry
                            while (entry != null) {
                                nodes.add(
                                    ArchiveEntryNode(
                                        path = entry.name,
                                        name = entry.name.trimEnd('/').substringAfterLast('/'),
                                        isDirectory = entry.isDirectory,
                                        size = entry.size.coerceAtLeast(0L),
                                        compressedSize = entry.size.coerceAtLeast(0L),
                                        modified = entry.lastModifiedDate?.time ?: 0L
                                    )
                                )
                                entry = tis.nextEntry
                            }
                        }
                        ArchiveInspection(nodes, detectedCharset = resolvedCharsetName)
                    }
                    else -> ArchiveInspection(emptyList(), detectedCharset = resolvedCharsetName)
                }
            }
        }

    suspend fun listEntries(archiveFile: File, charsetName: String = "AUTO"): Result<List<ArchiveEntryNode>> =
        inspectArchive(archiveFile, charsetName).map { it.entries }

    /**
     * Smart extraction across ZIP, CBZ, 7Z, TAR, TAR.GZ/TGZ:
     * - Enforces Zip Slip canonical path check on every entry
     * - Wraps flat multi-entry archives into a matching folder
     * - Preflight available disk space check
     * - Supports ZIP AES/Standard password decryption & split archive detection
     */
    suspend fun smartExtract(
        archiveFile: File,
        targetParentDir: File,
        charsetName: String = "UTF-8",
        policy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
        password: String? = null
    ): Result<ArchiveExtractResult> = withContext(IoDispatchers.heavy) {
        runCatching {
            val inspection = inspectArchive(archiveFile, charsetName).getOrThrow()
            val effectiveCharset = inspection.detectedCharset
            if (inspection.isEncrypted && password.isNullOrEmpty()) {
                throw ArchivePasswordRequiredException("压缩包已加密，请输入解压密码")
            }

            val entries = inspection.entries
            val totalUncompressed = entries.sumOf { it.size.coerceAtLeast(0L) }
            val avail = runCatching { StatFs(targetParentDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            if (totalUncompressed > 0 && avail < totalUncompressed + 1024 * 1024) {
                throw IllegalStateException("可用磁盘空间不足以解压该压缩包")
            }

            val topLevelNames = entries
                .mapNotNull { it.path.trimStart('/').substringBefore('/', "").takeIf { s -> s.isNotEmpty() } }
                .distinct()
            val hasSingleRootDir = topLevelNames.size == 1 && entries.any {
                it.path.trimStart('/').startsWith("${topLevelNames.first()}/")
            }

            val baseName = if (archiveFile.name.endsWith(".tar.gz", ignoreCase = true)) {
                archiveFile.name.dropLast(".tar.gz".length)
            } else {
                archiveFile.nameWithoutExtension
            }

            val extractRoot = if (hasSingleRootDir) {
                targetParentDir
            } else {
                File(targetParentDir, baseName).apply { mkdirs() }
            }
            val rootCanonical = extractRoot.canonicalPath + File.separator
            val lower = archiveFile.name.lowercase()
            var count = 0

            when {
                lower.endsWith(".zip") || lower.endsWith(".cbz") -> {
                    val charset = runCatching { Charset.forName(effectiveCharset) }.getOrDefault(Charsets.UTF_8)
                    val zf = ZipFile(archiveFile).apply {
                        this.charset = charset
                        if (!password.isNullOrEmpty()) setPassword(password.toCharArray())
                    }
                    try {
                        for (fh in zf.fileHeaders) {
                            val targetFile = safeTargetFile(extractRoot, rootCanonical, fh.fileName, fh.isDirectory, fh.lastModifiedTimeEpoch, policy)
                                ?: continue
                            if (fh.isDirectory) {
                                targetFile.mkdirs()
                            } else {
                                targetFile.parentFile?.mkdirs()
                                zf.getInputStream(fh).use { ins ->
                                    FileOutputStream(targetFile).use { fos -> ins.copyTo(fos) }
                                }
                                count++
                            }
                        }
                    } catch (ze: ZipException) {
                        if (ze.type == ZipException.Type.WRONG_PASSWORD) {
                            throw ArchivePasswordRequiredException("解压密码错误，请重试")
                        }
                        throw ze
                    }
                }
                lower.endsWith(".7z") -> {
                    val builder = SevenZFile.builder().setFile(archiveFile)
                    if (!password.isNullOrEmpty()) builder.setPassword(password.toCharArray())
                    try {
                        builder.get().use { sz ->
                            val buf = ByteArray(16 * 1024)
                            var entry = sz.nextEntry
                            while (entry != null) {
                                val mod = if (entry.hasLastModifiedDate) entry.lastModifiedDate.time else 0L
                                val targetFile = safeTargetFile(extractRoot, rootCanonical, entry.name, entry.isDirectory, mod, policy)
                                if (targetFile != null) {
                                    if (entry.isDirectory) {
                                        targetFile.mkdirs()
                                    } else {
                                        targetFile.parentFile?.mkdirs()
                                        FileOutputStream(targetFile).use { fos ->
                                            var r: Int
                                            while (sz.read(buf).also { r = it } != -1) fos.write(buf, 0, r)
                                        }
                                        count++
                                    }
                                }
                                entry = sz.nextEntry
                            }
                        }
                    } catch (_: PasswordRequiredException) {
                        throw ArchivePasswordRequiredException("7z 压缩包已加密或密码错误，请重试")
                    }
                }
                lower.endsWith(".tar") || lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> {
                    openTarInputStream(archiveFile, effectiveCharset).use { tis ->
                        val buf = ByteArray(16 * 1024)
                        var entry = tis.nextEntry
                        while (entry != null) {
                            val mod = entry.lastModifiedDate?.time ?: 0L
                            val targetFile = safeTargetFile(extractRoot, rootCanonical, entry.name, entry.isDirectory, mod, policy)
                            if (targetFile != null) {
                                if (entry.isDirectory) {
                                    targetFile.mkdirs()
                                } else {
                                    targetFile.parentFile?.mkdirs()
                                    FileOutputStream(targetFile).use { fos ->
                                        var r: Int
                                        while (tis.read(buf).also { r = it } != -1) fos.write(buf, 0, r)
                                    }
                                    count++
                                }
                            }
                            entry = tis.nextEntry
                        }
                    }
                }
            }

            val finalDir = if (hasSingleRootDir) File(targetParentDir, topLevelNames.first()) else extractRoot
            ArchiveExtractResult(finalDir, count, wrappedInSubfolder = !hasSingleRootDir)
        }
    }

    /**
     * Tries candidate passwords from the password book in order until one succeeds.
     * Returns pair of (extractResult, matchedCandidate).
     */
    suspend fun smartExtractWithCandidates(
        archiveFile: File,
        targetParentDir: File,
        candidates: List<ArchivePasswordEntry>,
        charsetName: String = "UTF-8",
        policy: ConflictPolicy = ConflictPolicy.KEEP_BOTH
    ): Result<Pair<ArchiveExtractResult, ArchivePasswordEntry?>> {
        if (candidates.isEmpty()) {
            return smartExtract(archiveFile, targetParentDir, charsetName, policy, null)
                .map { it to null }
        }
        for (entry in candidates) {
            val attempt = smartExtract(archiveFile, targetParentDir, charsetName, policy, entry.password)
            if (attempt.isSuccess) {
                return Result.success(attempt.getOrThrow() to entry)
            }
            val ex = attempt.exceptionOrNull()
            if (ex !is ArchivePasswordRequiredException && ex !is ZipException) {
                return Result.failure(ex ?: IllegalStateException("解压失败"))
            }
        }
        return Result.failure(ArchivePasswordRequiredException("密码本中的 ${candidates.size} 条密码均未匹配成功，请手动输入密码"))
    }

    suspend fun extractSingleEntry(
        archiveFile: File,
        entryPath: String,
        cacheDir: File,
        charsetName: String = "UTF-8",
        password: String? = null
    ): Result<File> = withContext(IoDispatchers.heavy) {
        runCatching {
            val safeName = entryPath.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9._\\-\\u4e00-\\u9fa5]"), "_")
            val outFile = File(cacheDir, "preview_${archiveFile.name.hashCode()}_$safeName")
            val lower = archiveFile.name.lowercase()
            val effectiveCharset = if (charsetName.equals("AUTO", ignoreCase = true)) {
                if (lower.endsWith(".zip") || lower.endsWith(".cbz")) detectBestZipCharset(archiveFile) else "UTF-8"
            } else charsetName
            when {
                lower.endsWith(".zip") || lower.endsWith(".cbz") -> {
                    val charset = runCatching { Charset.forName(effectiveCharset) }.getOrDefault(Charsets.UTF_8)
                    val zf = ZipFile(archiveFile).apply {
                        this.charset = charset
                        if (!password.isNullOrEmpty()) setPassword(password.toCharArray())
                    }
                    val fh = zf.getFileHeader(entryPath) ?: throw IllegalStateException("找不到条目: $entryPath")
                    zf.getInputStream(fh).use { ins -> outFile.outputStream().use { fos -> ins.copyTo(fos) } }
                }
                lower.endsWith(".7z") -> {
                    val builder = SevenZFile.builder().setFile(archiveFile)
                    if (!password.isNullOrEmpty()) builder.setPassword(password.toCharArray())
                    builder.get().use { sz ->
                        val buf = ByteArray(16 * 1024)
                        var entry = sz.nextEntry
                        while (entry != null) {
                            if (entry.name == entryPath) {
                                FileOutputStream(outFile).use { fos ->
                                    var r: Int
                                    while (sz.read(buf).also { r = it } != -1) fos.write(buf, 0, r)
                                }
                                return@runCatching outFile
                            }
                            entry = sz.nextEntry
                        }
                        throw IllegalStateException("找不到条目: $entryPath")
                    }
                }
                lower.endsWith(".tar") || lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> {
                    openTarInputStream(archiveFile, effectiveCharset).use { tis ->
                        var entry = tis.nextEntry
                        while (entry != null) {
                            if (entry.name == entryPath) {
                                FileOutputStream(outFile).use { fos -> tis.copyTo(fos) }
                                return@runCatching outFile
                            }
                            entry = tis.nextEntry
                        }
                        throw IllegalStateException("找不到条目: $entryPath")
                    }
                }
                else -> throw IllegalStateException("不支持的压缩格式")
            }
            outFile
        }
    }

    /** Creates ZIP (with optional AES-256 encryption & split volumes), TAR, TAR.GZ, or 7Z archives. */
    suspend fun createArchive(
        sources: List<File>,
        outputFile: File,
        options: ArchivePackOptions
    ): Result<File> = withContext(IoDispatchers.heavy) {
        runCatching {
            outputFile.parentFile?.mkdirs()
            val filesToAdd = collectSourceFiles(sources, options.includeHidden)
            if (filesToAdd.isEmpty()) throw IllegalStateException("没有可打包的文件")

            when (options.format) {
                ArchiveFormat.ZIP -> {
                    if (outputFile.exists()) outputFile.delete()
                    val zf = ZipFile(outputFile)
                    val params = ZipParameters().apply {
                        compressionMethod = if (options.level == ZipCompressionLevel.STORE) CompressionMethod.STORE else CompressionMethod.DEFLATE
                        compressionLevel = when (options.level) {
                            ZipCompressionLevel.STORE -> CompressionLevel.NO_COMPRESSION
                            ZipCompressionLevel.FAST -> CompressionLevel.FAST
                            ZipCompressionLevel.NORMAL -> CompressionLevel.NORMAL
                            ZipCompressionLevel.MAXIMUM -> CompressionLevel.MAXIMUM
                        }
                        if (!options.password.isNullOrEmpty()) {
                            isEncryptFiles = true
                            encryptionMethod = EncryptionMethod.AES
                            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                        }
                    }
                    if (!options.password.isNullOrEmpty()) zf.setPassword(options.password.toCharArray())

                    val splitBytes = if (options.splitSizeMb > 0) options.splitSizeMb.toLong() * 1024L * 1024L else -1L
                    if (splitBytes >= 65536L) {
                        val flatFiles = filesToAdd.filter { it.first.isFile }.map { it.first }
                        zf.createSplitZipFile(flatFiles, params, true, splitBytes)
                    } else {
                        for ((file, relPath) in filesToAdd) {
                            val p = ZipParameters(params).apply { fileNameInZip = relPath }
                            if (file.isDirectory) {
                                zf.addFolder(file, ZipParameters(params))
                            } else {
                                zf.addFile(file, p)
                            }
                        }
                    }
                    outputFile
                }
                ArchiveFormat.TAR, ArchiveFormat.TAR_GZ -> {
                    val rawOut = BufferedOutputStream(FileOutputStream(outputFile))
                    val stream: OutputStream = if (options.format == ArchiveFormat.TAR_GZ) {
                        GzipCompressorOutputStream(rawOut)
                    } else rawOut
                    TarArchiveOutputStream(stream).use { tos ->
                        tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                        for ((file, relPath) in filesToAdd) {
                            if (file.isDirectory) continue
                            val entry = TarArchiveEntry(file, relPath)
                            tos.putArchiveEntry(entry)
                            FileInputStream(file).use { it.copyTo(tos) }
                            tos.closeArchiveEntry()
                        }
                    }
                    outputFile
                }
                ArchiveFormat.SEVEN_Z -> {
                    SevenZOutputFile(outputFile).use { sz ->
                        val buf = ByteArray(16 * 1024)
                        for ((file, relPath) in filesToAdd) {
                            if (file.isDirectory) continue
                            val entry: SevenZArchiveEntry = sz.createArchiveEntry(file, relPath)
                            sz.putArchiveEntry(entry)
                            FileInputStream(file).use { fis ->
                                var r: Int
                                while (fis.read(buf).also { r = it } != -1) sz.write(buf, 0, r)
                            }
                            sz.closeArchiveEntry()
                        }
                    }
                    outputFile
                }
            }
        }
    }

    /** Backwards-compatible convenience helper for LocalSend STORE packing. */
    suspend fun createZip(
        sources: List<File>,
        outputZip: File,
        includeHidden: Boolean,
        storeOnly: Boolean = false
    ): Result<File> = createArchive(
        sources,
        outputZip,
        ArchivePackOptions(
            archiveName = outputZip.name,
            format = ArchiveFormat.ZIP,
            level = if (storeOnly) ZipCompressionLevel.STORE else ZipCompressionLevel.NORMAL,
            includeHidden = includeHidden
        )
    )

    private fun collectSourceFiles(sources: List<File>, includeHidden: Boolean): List<Pair<File, String>> {
        val result = mutableListOf<Pair<File, String>>()
        for (src in sources) {
            if (!src.exists()) continue
            if (!includeHidden && src.name.startsWith(".")) continue
            if (src.isDirectory) {
                val basePrefix = src.parentFile?.absolutePath ?: ""
                src.walkTopDown().forEach { f ->
                    if (!includeHidden && f.name.startsWith(".")) return@forEach
                    if (f.isFile) {
                        val rel = f.absolutePath.removePrefix(basePrefix).trimStart(File.separatorChar).replace(File.separatorChar, '/')
                        if (rel.isNotEmpty()) result.add(f to rel)
                    }
                }
            } else {
                result.add(src to src.name)
            }
        }
        return result
    }

    private fun openTarInputStream(file: File, charsetName: String): TarArchiveInputStream {
        val base = BufferedInputStream(FileInputStream(file))
        val lower = file.name.lowercase()
        val unwrapped = if (lower.endsWith(".tar.gz") || lower.endsWith(".tgz")) {
            GzipCompressorInputStream(base)
        } else base
        return TarArchiveInputStream(unwrapped, charsetName)
    }

    private fun safeTargetFile(
        extractRoot: File,
        rootCanonical: String,
        entryName: String,
        isDirectory: Boolean,
        modifiedMs: Long,
        policy: ConflictPolicy
    ): File? {
        var targetFile = File(extractRoot, entryName)
        val canonical = targetFile.canonicalPath
        if (!canonical.startsWith(rootCanonical) && canonical != extractRoot.canonicalPath) {
            throw SecurityException("拦截到 Zip Slip 路径穿越攻击: $entryName")
        }
        if (isDirectory) return targetFile
        if (targetFile.exists()) {
            when (policy) {
                ConflictPolicy.SKIP -> return null
                ConflictPolicy.OVERWRITE -> targetFile.delete()
                ConflictPolicy.KEEP_BOTH -> {
                    val base = targetFile.nameWithoutExtension
                    val ext = targetFile.extension.let { if (it.isEmpty()) "" else ".$it" }
                    var i = 1
                    while (targetFile.exists()) {
                        targetFile = File(targetFile.parentFile, "$base ($i)$ext")
                        i++
                    }
                }
                ConflictPolicy.NEWER_OR_LARGER -> {
                    if (targetFile.lastModified() >= modifiedMs) return null
                }
            }
        }
        return targetFile
    }
}
