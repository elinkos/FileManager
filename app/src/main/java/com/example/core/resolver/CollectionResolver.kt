package com.example.core.resolver

import com.example.core.archive.ArchiveManager
import com.example.core.database.CorrectionMemoryEntity
import com.example.core.database.EvidenceEntity
import com.example.core.model.*
import java.io.File

data class ResolvedCandidate(
    val name: String,
    val type: CollectionType,
    val sourceType: CollectionSourceType,
    val confidence: Float,
    val status: CollectionStatus,
    val sourcePath: String,
    val coverPath: String?,
    val totalSize: Long,
    val memberCount: Int,
    val sourceLabel: String?,
    val evidences: List<EvidenceEntity>,
    val childFileNames: List<String>,
    val extraTags: List<String> = emptyList()
)

/**
 * Bucketed Rule Engine implementing SDD v0.5 Section 9 + Review Fixes:
 * - Scores rules per CollectionType bucket (prevents mixed-media score inflation)
 * - Supports flat comic/album ZIP/CBZ archives without single root folder
 * - Applies positive BOOST & negative SUPPRESS/REJECT CorrectionMemory
 */
class CollectionResolver(
    private val sampler: MetadataSampler,
    private val archiveManager: ArchiveManager
) {
    private val seqRegex = Regex("""(\d{2,4}|第\s*\d+\s*[话章集卷期]|ep?\s*\d+|s\d+e\d+|track\s*\d+)""", RegexOption.IGNORE_CASE)
    private val epRegex = Regex("""(ep?\s*\d+|第\s*\d+\s*[集话期]|s\d+e\d+|\[\d{2,3}\])""", RegexOption.IGNORE_CASE)
    private val trackRegex = Regex("""(^|\s|[-_.])\d{1,2}(\s|[-_.])""")
    private val coverNames = setOf("cover.jpg", "cover.png", "cover.webp", "folder.jpg", "folder.png", "poster.jpg", "comicinfo.xml")
    private val projectHints = setOf(
        "readme.md", "readme.txt", "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
        "package.json", "pnpm-workspace.yaml", "lerna.json", "docker-compose.yml", "docker-compose.yaml",
        "pom.xml", "requirements.txt", "pyproject.toml", "setup.py", "cargo.toml", "go.mod", "go.work",
        "cmakelists.txt", "makefile", "pubspec.yaml", "composer.json", "gemfile", ".git", ".gitignore",
        "project.godot", "export_presets.cfg", ".godot", "projectsettings", "src", "scenes", "scripts", "assets"
    )
    private val moduleDirNames = setOf(
        "frontend", "front-end", "web", "ui", "client", "app", "mobile", "android", "ios", "desktop",
        "backend", "back-end", "server", "api", "service", "services", "gateway", "worker",
        "ops", "devops", "deploy", "deployment", "infra", "docker", "k8s", "helm", "ci", "terraform", "scripts",
        "docs", "doc", "design", "assets", "resources", "resource", "data", "shared", "common", "core",
        "packages", "modules", "libs", "test", "tests", "e2e", "scenes", "addons", "prefabs", "materials",
        "前端", "后端", "服务端", "客户端", "移动端", "运维", "部署", "运营", "产品", "设计", "文档", "测试", "公共", "资源", "脚本", "数据"
    )
    private val umbrellaRootMarkers = setOf(
        ".git", "readme.md", "readme.txt", "docker-compose.yml", "docker-compose.yaml", "makefile",
        "settings.gradle", "settings.gradle.kts", "pnpm-workspace.yaml", "lerna.json", "go.work",
        "project.godot", "cargo.toml"
    )

    suspend fun evaluateFolder(
        dir: File,
        directFiles: List<File>,
        directSubdirs: List<File>,
        memories: List<CorrectionMemoryEntity>,
        confirmThreshold: Float,
        pendingThreshold: Float,
        childCollections: List<ResolvedCandidate> = emptyList()
    ): ResolvedCandidate? {
        if (directFiles.isEmpty() && directSubdirs.isEmpty()) return null
        if (dir.name.startsWith(".")) return null

        val nonHiddenFiles = directFiles.filter { !it.name.startsWith(".") }
        if (nonHiddenFiles.isEmpty() && directSubdirs.isEmpty()) return null

        // Check negative memory suppression first
        if (isSuppressed(dir.absolutePath, dir.name, memories)) {
            return null
        }

        val images = nonHiddenFiles.filter { MetadataSampler.isImage(it.name) }
        val audios = nonHiddenFiles.filter { MetadataSampler.isAudio(it.name) }
        val videos = nonHiddenFiles.filter { MetadataSampler.isVideo(it.name) }
        val docs = nonHiddenFiles.filter { MetadataSampler.isDoc(it.name) }
        val projectFiles = nonHiddenFiles.filter { MetadataSampler.isProjectOrCode(it.name) }
        val godotFiles = nonHiddenFiles.filter { MetadataSampler.ext(it.name) in MetadataSampler.godotExts }
        val unityFiles = nonHiddenFiles.filter { MetadataSampler.ext(it.name) in MetadataSampler.unityExts }
        val unrealFiles = nonHiddenFiles.filter { MetadataSampler.ext(it.name) in MetadataSampler.unrealExts }
        val design3dFiles = nonHiddenFiles.filter { MetadataSampler.ext(it.name) in MetadataSampler.design3dExts }
        val codeFiles = nonHiddenFiles.filter { MetadataSampler.ext(it.name) in MetadataSampler.codeExts }

        val stats = sampler.sampleFolder(nonHiddenFiles)
        val hasCoverOrMeta = nonHiddenFiles.any { it.name.lowercase() in coverNames || it.name.lowercase().endsWith(".nfo") || it.name.lowercase().endsWith(".m3u") }

        val buckets = mutableMapOf<CollectionType, MutableList<EvidenceEntity>>()
        val extraProjectTags = mutableSetOf<String>()
        fun addEv(type: CollectionType, ruleId: String, desc: String, weight: Float) {
            buckets.getOrPut(type) { mutableListOf() }
                .add(EvidenceEntity(collectionId = 0, ruleId = ruleId, description = desc, weight = weight))
        }

        // R001 / R002 / R003: Comic or Photo Set
        if (images.size >= 10) {
            val seqCount = images.count { seqRegex.containsMatchIn(it.nameWithoutExtension) }
            val seqRatio = seqCount.toFloat() / images.size.toFloat()
            if (seqRatio >= 0.70f) {
                addEv(CollectionType.COMIC, "R001", "含 ${images.size} 张图片且序号命名占比 ${(seqRatio * 100).toInt()}%", 0.55f)
            } else {
                addEv(CollectionType.PHOTO_SET, "R001P", "含 ${images.size} 张聚集图片", 0.55f)
            }
            if (stats.aspectRatioVarianceLow) {
                val target = if (seqRatio >= 0.70f) CollectionType.COMIC else CollectionType.PHOTO_SET
                addEv(target, "R002", "抽样图片宽高比高度一致", 0.20f)
            }
            if (hasCoverOrMeta) {
                val target = if (seqRatio >= 0.70f) CollectionType.COMIC else CollectionType.PHOTO_SET
                addEv(target, "R003", "存在封面或元数据文件 (cover/comicinfo)", 0.15f)
            }
        }

        // R004 / R005: Music Album
        if (audios.size >= 3) {
            if (stats.consistentAudioAlbum != null) {
                addEv(CollectionType.ALBUM, "R004", "含 ${audios.size} 首音频，ID3 专辑名一致: ${stats.consistentAudioAlbum}", 0.70f)
            } else {
                addEv(CollectionType.ALBUM, "R004B", "目录聚集 ${audios.size} 首音频文件", 0.45f)
            }
            val trackHits = audios.count { trackRegex.containsMatchIn(it.nameWithoutExtension) }
            if (trackHits >= 2) {
                addEv(CollectionType.ALBUM, "R005", "音频文件名含曲目/音轨序列", 0.15f)
            }
            if (hasCoverOrMeta) {
                addEv(CollectionType.ALBUM, "R003", "存在专辑封面或播放列表文件", 0.15f)
            }
        }

        // R006 / R007: Series
        if (videos.size >= 2) {
            val epHits = videos.count { epRegex.containsMatchIn(it.nameWithoutExtension) }
            if (epHits >= 2) {
                addEv(CollectionType.SERIES, "R006", "含 ${videos.size} 个剧集命名视频 (EP/集/话)", 0.65f)
            } else {
                addEv(CollectionType.SERIES, "R006B", "目录聚集 ${videos.size} 个视频文件", 0.45f)
            }
            if (stats.consistentVideoSpec) {
                addEv(CollectionType.SERIES, "R007", "抽样视频分辨率规格一致", 0.20f)
            }
            if (hasCoverOrMeta) {
                addEv(CollectionType.SERIES, "R003", "存在海报或 NFO 元数据", 0.15f)
            }
        }

        // R008 / R009: Course / Project (Godot, Unity, Unreal, Code, Design/3D)
        val allNamesLower = (directFiles.map { it.name.lowercase() } + directSubdirs.map { it.name.lowercase() }).toSet()
        val hasProjectHints = allNamesLower.any { it in projectHints }
        val hasUmbrellaMarker = allNamesLower.any { it in umbrellaRootMarkers }
        val matchedModuleDirs = directSubdirs.filter { d ->
            val lower = d.name.lowercase()
            lower in moduleDirNames || moduleDirNames.any { kw -> kw.length >= 2 && (lower.startsWith("${kw}_") || lower.startsWith("${kw}-") || lower.endsWith("_$kw") || lower.endsWith("-$kw")) }
        }
        val childProjectCollections = childCollections.filter {
            it.type == CollectionType.PROJECT || it.type == CollectionType.COURSE
        }
        val isMultiModuleUmbrella = matchedModuleDirs.size >= 2 ||
            (childProjectCollections.size >= 2 && (hasUmbrellaMarker || matchedModuleDirs.isNotEmpty())) ||
            (childProjectCollections.isNotEmpty() && matchedModuleDirs.isNotEmpty() && hasUmbrellaMarker)

        val hasGodotRoot = "project.godot" in allNamesLower || ".godot" in allNamesLower || godotFiles.size >= 2
        val hasUnityRoot = ("assets" in allNamesLower && "projectsettings" in allNamesLower) || unityFiles.size >= 2
        val hasUnrealRoot = unrealFiles.isNotEmpty()
        val mimeVariety = listOf(
            images.isNotEmpty(),
            videos.isNotEmpty(),
            docs.isNotEmpty(),
            audios.isNotEmpty(),
            projectFiles.isNotEmpty()
        ).count { it }

        when {
            hasGodotRoot -> {
                extraProjectTags += "Godot"
                val desc = if ("project.godot" in allNamesLower) {
                    "检测到 Godot 工程文件 (project.godot / .tscn / .gd)"
                } else {
                    "检测到 ${godotFiles.size} 个 Godot 场景/脚本文件 (.tscn/.tres/.gd)"
                }
                addEv(CollectionType.PROJECT, "R008G", desc, 0.85f)
            }
            hasUnityRoot -> {
                extraProjectTags += "Unity"
                addEv(CollectionType.PROJECT, "R008U", "检测到 Unity 工程结构或资源 (.unity/.prefab/.meta)", 0.85f)
            }
            hasUnrealRoot -> {
                extraProjectTags += "Unreal"
                addEv(CollectionType.PROJECT, "R008E", "检测到 Unreal 工程或资产 (.uproject/.uasset)", 0.85f)
            }
            isMultiModuleUmbrella -> {
                extraProjectTags += "多模块项目"
                val modNames = (matchedModuleDirs.map { it.name } + childProjectCollections.map { it.name }).distinct().take(5).joinToString("、")
                val totalMods = (matchedModuleDirs.map { it.absolutePath } + childProjectCollections.map { it.sourcePath }).distinct().size
                addEv(CollectionType.PROJECT, "R008M", "多模块项目容器：聚合 $modNames 等 $totalMods 个子模块", if (hasUmbrellaMarker || matchedModuleDirs.size >= 3) 0.90f else 0.82f)
            }
            design3dFiles.size >= 2 -> {
                extraProjectTags += "设计/3D"
                addEv(CollectionType.PROJECT, "R008D", "包含 ${design3dFiles.size} 个 3D/设计工程文件", 0.65f)
                if (directSubdirs.isNotEmpty() || hasProjectHints) {
                    addEv(CollectionType.PROJECT, "R009", "包含项目目录结构或说明文档", 0.25f)
                }
            }
            hasProjectHints || codeFiles.size >= 3 || (mimeVariety >= 2 && (docs.isNotEmpty() || projectFiles.isNotEmpty())) -> {
                val targetType = if (videos.isNotEmpty() && docs.isNotEmpty() && codeFiles.size < 3) {
                    CollectionType.COURSE
                } else {
                    CollectionType.PROJECT
                }
                if (targetType == CollectionType.PROJECT && codeFiles.isNotEmpty()) {
                    extraProjectTags += "代码工程"
                }
                addEv(targetType, "R008", "检测到项目配置文件、源码或跨类型资料聚合", 0.55f)
                if (directSubdirs.isNotEmpty() || codeFiles.size >= 4 || (hasProjectHints && projectFiles.isNotEmpty())) {
                    addEv(targetType, "R009", "包含稳定子目录或源码/文档工程组合", 0.30f)
                }
            }
        }

        // R012: Positive Boost Memory
        memories.filter { it.action == CorrectionAction.BOOST && it.correctedType != null }
            .forEach { mem ->
                val matches = when (mem.patternType) {
                    CorrectionPatternType.EXACT_PATH -> dir.absolutePath == mem.pattern
                    CorrectionPatternType.DIR_PATTERN -> dir.name.contains(mem.pattern, ignoreCase = true)
                    CorrectionPatternType.NAME_PATTERN -> nonHiddenFiles.any { it.name.contains(mem.pattern, ignoreCase = true) }
                    CorrectionPatternType.MIME_PATTERN -> false
                }
                if (matches) {
                    addEv(mem.correctedType!!, "R012", "命中用户正向纠正记忆 (${mem.pattern})", 0.25f)
                }
            }

        if (buckets.isEmpty()) return null

        val best = buckets.maxByOrNull { (_, evs) -> evs.sumOf { it.weight.toDouble() } } ?: return null
        val score = best.value.sumOf { it.weight.toDouble() }.toFloat().coerceIn(0f, 1f)
        if (score < pendingThreshold) return null

        val status = if (score >= confirmThreshold) CollectionStatus.CONFIRMED else CollectionStatus.CANDIDATE
        val coverFile = nonHiddenFiles.firstOrNull { it.name.lowercase() in setOf("cover.jpg", "cover.png", "cover.webp", "folder.jpg") }
            ?: images.firstOrNull()

        return ResolvedCandidate(
            name = dir.name,
            type = best.key,
            sourceType = CollectionSourceType.FOLDER,
            confidence = score,
            status = status,
            sourcePath = dir.absolutePath,
            coverPath = coverFile?.absolutePath,
            totalSize = nonHiddenFiles.sumOf { it.length() },
            memberCount = nonHiddenFiles.size,
            sourceLabel = inferSourceLabel(dir.absolutePath),
            evidences = best.value,
            childFileNames = nonHiddenFiles.map { it.name },
            extraTags = if (best.key == CollectionType.PROJECT) extraProjectTags.toList() else emptyList()
        )
    }

    suspend fun evaluateArchive(
        archiveFile: File,
        memories: List<CorrectionMemoryEntity>,
        confirmThreshold: Float,
        pendingThreshold: Float
    ): ResolvedCandidate? {
        if (!archiveFile.isFile || !MetadataSampler.isArchive(archiveFile.name)) return null
        if (isSuppressed(archiveFile.absolutePath, archiveFile.name, memories)) return null

        val lowerName = archiveFile.name.lowercase()
        val isSupportedInspectable = lowerName.endsWith(".zip") || lowerName.endsWith(".cbz") ||
            lowerName.endsWith(".7z") || lowerName.endsWith(".tar") ||
            lowerName.endsWith(".tar.gz") || lowerName.endsWith(".tgz")
        if (!isSupportedInspectable) {
            return if (archiveFile.length() > 1024 * 1024 && 0.65f >= pendingThreshold) {
                ResolvedCandidate(
                    name = archiveFile.nameWithoutExtension,
                    type = CollectionType.ARCHIVE,
                    sourceType = CollectionSourceType.ARCHIVE,
                    confidence = 0.65f,
                    status = CollectionStatus.CANDIDATE,
                    sourcePath = archiveFile.absolutePath,
                    coverPath = null,
                    totalSize = archiveFile.length(),
                    memberCount = 1,
                    sourceLabel = inferSourceLabel(archiveFile.absolutePath),
                    evidences = listOf(EvidenceEntity(collectionId = 0, ruleId = "R010A", description = "压缩包整体作为独立合集候选项", weight = 0.65f)),
                    childFileNames = emptyList()
                )
            } else null
        }

        val entries = archiveManager.listEntries(archiveFile).getOrNull()?.filter { !it.isDirectory } ?: return null
        if (entries.size < 3) return null

        val roots = entries.map { it.path.trimStart('/').substringBefore('/') }.distinct()
        val hasSingleRoot = roots.size == 1 && entries.any { it.path.contains('/') }
        val imgEntries = entries.filter { MetadataSampler.isImage(it.name) }
        val audioEntries = entries.filter { MetadataSampler.isAudio(it.name) }
        val videoEntries = entries.filter { MetadataSampler.isVideo(it.name) }

        val evidences = mutableListOf<EvidenceEntity>()
        var type = CollectionType.ARCHIVE

        if (hasSingleRoot && entries.size >= 5) {
            evidences.add(EvidenceEntity(collectionId = 0, ruleId = "R010", description = "压缩包含单根目录及 ${entries.size} 个内部文件", weight = 0.65f))
        }

        when {
            imgEntries.size >= 10 || (lowerName.endsWith(".cbz") && imgEntries.size >= 3) -> {
                type = CollectionType.COMIC
                val w = if (hasSingleRoot) 0.25f else 0.80f
                evidences.add(EvidenceEntity(collectionId = 0, ruleId = "R011", description = "压缩包内含 ${imgEntries.size} 张连贯漫画/图片页面", weight = w))
            }
            audioEntries.size >= 3 -> {
                type = CollectionType.ALBUM
                val w = if (hasSingleRoot) 0.25f else 0.75f
                evidences.add(EvidenceEntity(collectionId = 0, ruleId = "R011", description = "压缩包内含 ${audioEntries.size} 首音乐曲目", weight = w))
            }
            videoEntries.size >= 2 -> {
                type = CollectionType.SERIES
                val w = if (hasSingleRoot) 0.25f else 0.75f
                evidences.add(EvidenceEntity(collectionId = 0, ruleId = "R011", description = "压缩包内含 ${videoEntries.size} 个剧集视频", weight = w))
            }
        }

        if (evidences.isEmpty()) return null
        val score = evidences.sumOf { it.weight.toDouble() }.toFloat().coerceIn(0f, 1f)
        if (score < pendingThreshold) return null

        return ResolvedCandidate(
            name = archiveFile.nameWithoutExtension,
            type = type,
            sourceType = CollectionSourceType.ARCHIVE,
            confidence = score,
            status = if (score >= confirmThreshold) CollectionStatus.CONFIRMED else CollectionStatus.CANDIDATE,
            sourcePath = archiveFile.absolutePath,
            coverPath = null,
            totalSize = archiveFile.length(),
            memberCount = entries.size,
            sourceLabel = inferSourceLabel(archiveFile.absolutePath),
            evidences = evidences,
            childFileNames = entries.take(50).map { it.path }
        )
    }

    private fun isSuppressed(path: String, name: String, memories: List<CorrectionMemoryEntity>): Boolean {
        return memories.any { mem ->
            (mem.action == CorrectionAction.REJECT || mem.action == CorrectionAction.SUPPRESS) &&
                when (mem.patternType) {
                    CorrectionPatternType.EXACT_PATH -> path == mem.pattern
                    CorrectionPatternType.DIR_PATTERN -> name.equals(mem.pattern, ignoreCase = true)
                    CorrectionPatternType.NAME_PATTERN -> name.contains(mem.pattern, ignoreCase = true)
                    CorrectionPatternType.MIME_PATTERN -> false
                }
        }
    }

    fun inferSourceLabel(path: String): String? {
        val p = path.lowercase()
        return when {
            "/download" in p -> "Download"
            "/dcim" in p -> "DCIM"
            "/pictures" in p -> "Pictures"
            "/music" in p -> "Music"
            "/movies" in p -> "Movies"
            "micromsg" in p || "wechat" in p -> "WeChat"
            "qq" in p -> "QQ"
            "/documents" in p -> "Documents"
            else -> null
        }
    }
}
