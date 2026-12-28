package com.example.core.audit

import android.os.Environment
import android.os.StatFs
import com.example.core.backend.HashUtils
import com.example.core.backend.IoDispatchers
import com.example.core.database.*
import com.example.core.model.*
import kotlinx.coroutines.withContext
import java.io.File

data class CleanupCandidate(
    val path: String,
    val name: String,
    val size: Long,
    val isDirectory: Boolean,
    val category: String,
    val modified: Long = 0L
)

enum class DuplicateScopeMode(val displayName: String) {
    GLOBAL("全局索引"),
    SINGLE_FOLDER("指定文件夹"),
    COMPARE_TWO_FOLDERS("对比两个文件夹")
}

data class ScopedDuplicateMember(
    val filePath: String,
    val fileName: String,
    val size: Long,
    val modified: Long,
    val sideTag: String? = null, // "A" or "B" in compare mode
    val collectionId: Long? = null,
    val collectionName: String? = null,
    val isProtected: Boolean = false
)

data class ScopedDuplicateGroup(
    val key: String,
    val singleSizeBytes: Long,
    val members: List<ScopedDuplicateMember>,
    val isNameSizeFastMatch: Boolean = false,
    val isOver4GbSample: Boolean = false
) {
    val reclaimableBytes: Long get() = singleSizeBytes * (members.size - 1).coerceAtLeast(0)
}

data class FolderDiffResult(
    val duplicateGroups: List<ScopedDuplicateGroup>,
    val onlyInA: List<ScopedDuplicateMember>,
    val onlyInB: List<ScopedDuplicateMember>
)

class StorageAuditService(private val db: AppDatabase) {

    fun getPrimaryVolumeInfo(): VolumeInfo {
        val root = Environment.getExternalStorageDirectory()
        return runCatching {
            val sf = StatFs(root.absolutePath)
            val total = sf.totalBytes
            val free = sf.availableBytes
            VolumeInfo(
                volumeId = "primary",
                label = "内部存储",
                rootPath = root.absolutePath,
                totalBytes = total,
                usedBytes = (total - free).coerceAtLeast(0L),
                freeBytes = free
            )
        }.getOrElse {
            VolumeInfo("primary", "内部存储", root.absolutePath, 0L, 0L, 0L)
        }
    }

    /**
     * Runs storage audit + 3-stage duplicate detection into normalized Room tables.
     * - Distinguishes physical indexed bytes vs leaf-collection logical footprint (avoids parent-child double counting)
     * - Protects COVER / METADATA structural members in duplicate groups
     * - Uses deterministic sampling for >4GB files
     */
    suspend fun runFullAudit(
        largeThresholdBytes: Long = 10L * 1024 * 1024,
        oldDownloadDays: Int = 30
    ): Result<Long> = withContext(IoDispatchers.heavy) {
        runCatching {
            val vol = getPrimaryVolumeInfo()
            val allFiles = db.fileIndexDao().getAllFilesSync().filter {
                !it.path.contains("/.mng_trash/") &&
                    !it.path.contains("/.mng_trash_fallback/") &&
                    File(it.path).exists()
            }
            val allCollections = db.collectionDao().getAllSync()
            val activeCollections = allCollections.filter {
                (it.status == CollectionStatus.CONFIRMED || it.status == CollectionStatus.LOCKED) &&
                    File(it.sourcePath).exists()
            }

            // Only sum leaf collections to prevent parent-child double counting
            val parentIds = activeCollections.mapNotNull { it.parentCollectionId }.toSet()
            val leafCollections = activeCollections.filter { it.id !in parentIds }
            val coveredCollectionIds = leafCollections.map { it.id }.toSet()
            val logicalCollectionBytes = leafCollections.sumOf { it.totalSize }
            val physicalIndexedBytes = allFiles.sumOf { it.size }

            db.auditDao().clearAllAudit()

            val snapshotId = db.auditDao().insertSnapshot(
                StorageSnapshotEntity(
                    volumeId = vol.volumeId,
                    totalBytes = vol.totalBytes,
                    usedBytes = vol.usedBytes,
                    freeBytes = vol.freeBytes,
                    physicalIndexedBytes = physicalIndexedBytes,
                    logicalCollectionBytes = logicalCollectionBytes
                )
            )

            // Folder stats
            val folderTotals = allFiles.groupBy { it.parentPath }
                .map { (path, list) ->
                    val size = list.sumOf { it.size }
                    StorageFolderStatEntity(
                        snapshotId = snapshotId,
                        folderPath = path,
                        folderName = path.substringAfterLast('/', path),
                        sizeBytes = size,
                        fileCount = list.size,
                        ratio = if (physicalIndexedBytes > 0) size.toFloat() / physicalIndexedBytes else 0f
                    )
                }
                .sortedByDescending { it.sizeBytes }
                .take(40)
            db.auditDao().insertFolderStats(folderTotals)

            // Extension stats
            val extStats = allFiles.groupBy { it.ext.ifBlank { "无扩展名" } }
                .map { (ext, list) ->
                    StorageExtStatEntity(
                        snapshotId = snapshotId,
                        ext = ext,
                        sizeBytes = list.sumOf { it.size },
                        fileCount = list.size
                    )
                }
                .sortedByDescending { it.sizeBytes }
                .take(25)
            db.auditDao().insertExtStats(extStats)

            // Large items aggregated by Collection first, then uncollected single files
            val now = System.currentTimeMillis()
            val oldCutoff = now - oldDownloadDays * 24L * 3600L * 1000L
            val largeItems = mutableListOf<StorageLargeItemEntity>()

            for (col in leafCollections) {
                if (col.totalSize >= largeThresholdBytes) {
                    largeItems.add(
                        StorageLargeItemEntity(
                            snapshotId = snapshotId,
                            collectionId = col.id,
                            fileIndexId = null,
                            displayName = col.name,
                            path = col.sourcePath,
                            sizeBytes = col.totalSize,
                            memberCount = col.memberCount,
                            isOldDownload = col.sourcePath.contains("/Download", ignoreCase = true) && col.updatedAt < oldCutoff,
                            modified = col.updatedAt
                        )
                    )
                }
            }
            for (f in allFiles) {
                // Include files not already covered by an active leaf collection (prevents CANDIDATE/MISSING/parent-collection files from vanishing)
                if ((f.collectionId == null || f.collectionId !in coveredCollectionIds) && f.size >= largeThresholdBytes) {
                    largeItems.add(
                        StorageLargeItemEntity(
                            snapshotId = snapshotId,
                            collectionId = null,
                            fileIndexId = f.id,
                            displayName = f.name,
                            path = f.path,
                            sizeBytes = f.size,
                            memberCount = 1,
                            isOldDownload = f.path.contains("/Download", ignoreCase = true) && f.modified < oldCutoff,
                            modified = f.modified
                        )
                    )
                }
            }
            db.auditDao().insertLargeItems(largeItems.sortedByDescending { it.sizeBytes }.take(200))

            // 3-Stage Duplicate Detection
            runThreeStageDuplicates(snapshotId, allFiles, activeCollections)
            snapshotId
        }
    }

    private suspend fun runThreeStageDuplicates(
        snapshotId: Long,
        allFiles: List<FileIndexEntity>,
        activeCollections: List<CollectionEntity>
    ) {
        val colMap = activeCollections.associateBy { it.id }
        val fourGb = 4L * 1024 * 1024 * 1024

        // Stage 1: Group by exact size > 0
        val sizeGroups = allFiles.filter { it.size > 0L }.groupBy { it.size }.filterValues { it.size >= 2 }

        // Stage 2: Fast 4KB head/mid/tail hash
        val fastHashMap = mutableMapOf<String, MutableList<FileIndexEntity>>()
        for ((_, group) in sizeGroups) {
            for (fileEntity in group) {
                val file = File(fileEntity.path)
                if (!file.exists()) continue
                val fast = fileEntity.hashFast ?: HashUtils.fastSampleHash(file)?.also {
                    db.fileIndexDao().updateHashFast(fileEntity.id, it)
                } ?: continue
                fastHashMap.getOrPut(fast) { mutableListOf() }.add(fileEntity)
            }
        }

        // Stage 3: Full SHA-256 (<=4GB) or Deterministic Multi-Offset Sample (>4GB)
        for ((_, fastCandidates) in fastHashMap.filterValues { it.size >= 2 }) {
            val fullGroups = mutableMapOf<String, Pair<DuplicateVerificationLevel, MutableList<FileIndexEntity>>>()
            for (fileEntity in fastCandidates) {
                val file = File(fileEntity.path)
                if (!file.exists()) continue
                val isOver4Gb = fileEntity.size > fourGb
                val level = if (isOver4Gb) DuplicateVerificationLevel.DETERMINISTIC_SAMPLE else DuplicateVerificationLevel.FULL_SHA256
                val hash = if (isOver4Gb) {
                    HashUtils.deterministicLargeSampleSha256(file)
                } else {
                    fileEntity.hashFull ?: file.inputStream().buffered().use {
                        HashUtils.streamDigest(it, "SHA-256")
                    }.also { db.fileIndexDao().updateHashFull(fileEntity.id, it) }
                } ?: continue

                fullGroups.getOrPut(hash) { level to mutableListOf() }.second.add(fileEntity)
            }

            for ((hash, pair) in fullGroups) {
                val (level, members) = pair
                if (members.size < 2) continue
                val singleSize = members.first().size
                val groupId = db.auditDao().insertDuplicateGroup(
                    StorageDuplicateGroupEntity(
                        snapshotId = snapshotId,
                        hashValue = hash,
                        verificationLevel = level,
                        singleSizeBytes = singleSize,
                        count = members.size,
                        reclaimableBytes = singleSize * (members.size - 1)
                    )
                )

                val memberEntities = members.map { f ->
                    val colMember = db.collectionDao().getMemberByPath(f.path)
                    val role = colMember?.role ?: MemberRole.MEMBER
                    val protected = role == MemberRole.COVER || role == MemberRole.METADATA
                    StorageDuplicateMemberEntity(
                        groupId = groupId,
                        fileIndexId = f.id,
                        fileName = f.name,
                        filePath = f.path,
                        collectionId = f.collectionId,
                        collectionName = f.collectionId?.let { colMap[it]?.name } ?: f.collectionName,
                        role = role,
                        isProtected = protected
                    )
                }
                db.auditDao().insertDuplicateMembers(memberEntities)
            }
        }
    }

    suspend fun findLargeSingleFiles(
        minBytes: Long = 10L * 1024 * 1024,
        oldDownloadDays: Int = 30
    ): List<StorageLargeItemEntity> = withContext(IoDispatchers.scan) {
        val now = System.currentTimeMillis()
        val oldCutoff = now - oldDownloadDays * 24L * 3600L * 1000L
        db.fileIndexDao().getAllFilesSync()
            .asSequence()
            .filter { f ->
                f.size >= minBytes &&
                    !f.path.contains("/.mng_trash/") &&
                    !f.path.contains("/.mng_trash_fallback/") &&
                    File(f.path).exists()
            }
            .sortedByDescending { it.size }
            .take(300)
            .map { f ->
                StorageLargeItemEntity(
                    id = -f.id,
                    snapshotId = 0L,
                    collectionId = f.collectionId,
                    fileIndexId = f.id,
                    displayName = f.name,
                    path = f.path,
                    sizeBytes = f.size,
                    memberCount = 1,
                    isOldDownload = f.path.contains("/Download", ignoreCase = true) && f.modified < oldCutoff,
                    modified = f.modified
                )
            }
            .toList()
    }

    suspend fun findCleanupCandidates(): List<CleanupCandidate> = withContext(IoDispatchers.scan) {
        val entries = db.fileIndexDao().getAllEntriesSync()
        val list = mutableListOf<CleanupCandidate>()
        val junkExts = setOf("tmp", "log", "bak")
        val protectedDirNames = setOf(
            "download", "downloads", "documents", "pictures", "dcim", "movies",
            "music", "alarms", "notifications", "ringtones", "podcasts",
            "audiobooks", "recordings", "android"
        )
        val extRootPath = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrDefault("/storage/emulated/0")
        for (e in entries) {
            if (e.path.contains("/.mng_trash/") || e.path.contains("/.mng_trash_fallback/")) continue
            val f = File(e.path)
            if (!f.exists()) continue
            val isProtectedStandardDir = e.isDirectory &&
                e.name.lowercase() in protectedDirNames &&
                (e.parentPath == extRootPath || e.parentPath.endsWith("/emulated/0"))
            when {
                !e.isDirectory && e.size == 0L && e.name != ".nomedia" ->
                    list.add(CleanupCandidate(e.path, e.name, 0L, false, "0 字节空文件", e.modified))
                !e.isDirectory && e.ext.lowercase() in junkExts ->
                    list.add(CleanupCandidate(e.path, e.name, e.size, false, "临时/日志残留", e.modified))
                e.isDirectory && !isProtectedStandardDir && (f.list()?.isEmpty() == true) && !e.name.startsWith(".") ->
                    list.add(CleanupCandidate(e.path, e.name, 0L, true, "空文件夹", e.modified))
            }
        }
        list.sortedWith(
            compareByDescending<CleanupCandidate> { it.size }
                .thenBy { it.category }
                .thenBy { it.name.lowercase() }
        ).take(300)
    }

    suspend fun findDuplicatesInScope(
        mode: DuplicateScopeMode,
        folderA: String = "",
        folderB: String = "",
        recursive: Boolean = true,
        minSizeBytes: Long = 0L,
        category: FileCategory? = null,
        matchByNameAndSizeOnly: Boolean = false
    ): Result<FolderDiffResult> = withContext(IoDispatchers.heavy) {
        runCatching {
            val allowedExts = category?.let { com.example.core.resolver.MetadataSampler.extensionsForCategory(it).toSet() }
            val activeCols = db.collectionDao().getAllSync().associateBy { it.id }

            fun matchesFilter(file: File): Boolean {
                if (!file.isFile) return false
                if (file.length() <= 0L || file.length() < minSizeBytes) return false
                if (allowedExts != null && file.extension.lowercase() !in allowedExts) return false
                return true
            }

            fun collectFolderFiles(path: String): List<File> {
                val root = File(path.trim())
                if (!root.exists() || !root.isDirectory) return emptyList()
                return if (recursive) {
                    root.walkTopDown().onEnter { it.name != ".mng_trash" && it.name != ".mng_trash_fallback" }
                        .filter { matchesFilter(it) }.take(15000).toList()
                } else {
                    root.listFiles()?.filter { matchesFilter(it) } ?: emptyList()
                }
            }

            suspend fun toMember(file: File, sideTag: String?): ScopedDuplicateMember {
                val idx = db.fileIndexDao().getByPath(file.absolutePath)
                val cm = db.collectionDao().getMemberByPath(file.absolutePath)
                val isProt = cm?.role == MemberRole.COVER || cm?.role == MemberRole.METADATA
                return ScopedDuplicateMember(
                    filePath = file.absolutePath,
                    fileName = file.name,
                    size = file.length(),
                    modified = file.lastModified(),
                    sideTag = sideTag,
                    collectionId = idx?.collectionId,
                    collectionName = idx?.collectionId?.let { activeCols[it]?.name } ?: idx?.collectionName,
                    isProtected = isProt
                )
            }

            val itemsA: List<Pair<File, String?>> = when (mode) {
                DuplicateScopeMode.GLOBAL -> {
                    db.fileIndexDao().getAllFilesSync()
                        .map { File(it.path) }
                        .filter { it.exists() && matchesFilter(it) }
                        .map { it to null }
                }
                DuplicateScopeMode.SINGLE_FOLDER -> collectFolderFiles(folderA).map { it to null }
                DuplicateScopeMode.COMPARE_TWO_FOLDERS -> collectFolderFiles(folderA).map { it to "A" }
            }
            val itemsB: List<Pair<File, String?>> = if (mode == DuplicateScopeMode.COMPARE_TWO_FOLDERS) {
                collectFolderFiles(folderB).map { it to "B" }
            } else emptyList()

            val combined = (itemsA + itemsB).distinctBy { it.first.absolutePath }
            val fourGb = 4L * 1024 * 1024 * 1024

            if (matchByNameAndSizeOnly) {
                val groups = combined.groupBy { "${it.first.name.lowercase()}::${it.first.length()}" }
                    .filterValues { list ->
                        list.size >= 2 && (mode != DuplicateScopeMode.COMPARE_TWO_FOLDERS ||
                            (list.any { it.second == "A" } && list.any { it.second == "B" }))
                    }
                    .map { (k, list) ->
                        val members = list.map { (f, side) -> toMember(f, side) }
                        ScopedDuplicateGroup(k, list.first().first.length(), members, isNameSizeFastMatch = true)
                    }
                    .sortedByDescending { it.reclaimableBytes }

                val dupPaths = groups.flatMap { g -> g.members.map { it.filePath } }.toSet()
                val onlyA = if (mode == DuplicateScopeMode.COMPARE_TWO_FOLDERS) {
                    itemsA.filter { it.first.absolutePath !in dupPaths }.take(200).map { toMember(it.first, "A") }
                } else emptyList()
                val onlyB = if (mode == DuplicateScopeMode.COMPARE_TWO_FOLDERS) {
                    itemsB.filter { it.first.absolutePath !in dupPaths }.take(200).map { toMember(it.first, "B") }
                } else emptyList()
                return@runCatching FolderDiffResult(groups, onlyA, onlyB)
            }

            // Content hash mode: Size -> Fast 4KB sample -> SHA-256 / Deterministic >4GB sample
            val sizeGroups = combined.groupBy { it.first.length() }.filterValues { it.size >= 2 }
            val fastMap = mutableMapOf<String, MutableList<Pair<File, String?>>>()
            for ((_, list) in sizeGroups) {
                for (pair in list) {
                    val fast = HashUtils.fastSampleHash(pair.first) ?: continue
                    fastMap.getOrPut(fast) { mutableListOf() }.add(pair)
                }
            }

            val resultGroups = mutableListOf<ScopedDuplicateGroup>()
            for ((_, fastList) in fastMap.filterValues { it.size >= 2 }) {
                val fullMap = mutableMapOf<String, Pair<Boolean, MutableList<Pair<File, String?>>>>()
                for (pair in fastList) {
                    val isOver4G = pair.first.length() > fourGb
                    val hash = if (isOver4G) {
                        HashUtils.deterministicLargeSampleSha256(pair.first)
                    } else {
                        pair.first.inputStream().buffered().use { HashUtils.streamDigest(it, "SHA-256") }
                    } ?: continue
                    fullMap.getOrPut(hash) { isOver4G to mutableListOf() }.second.add(pair)
                }
                for ((hash, hp) in fullMap) {
                    val (isOver4G, list) = hp
                    if (list.size < 2) continue
                    if (mode == DuplicateScopeMode.COMPARE_TWO_FOLDERS &&
                        !(list.any { it.second == "A" } && list.any { it.second == "B" })
                    ) continue
                    resultGroups.add(
                        ScopedDuplicateGroup(
                            key = hash,
                            singleSizeBytes = list.first().first.length(),
                            members = list.map { (f, side) -> toMember(f, side) },
                            isNameSizeFastMatch = false,
                            isOver4GbSample = isOver4G
                        )
                    )
                }
            }

            val sortedGroups = resultGroups.sortedByDescending { it.reclaimableBytes }
            val dupPaths = sortedGroups.flatMap { g -> g.members.map { it.filePath } }.toSet()
            val onlyA = if (mode == DuplicateScopeMode.COMPARE_TWO_FOLDERS) {
                itemsA.filter { it.first.absolutePath !in dupPaths }.take(200).map { toMember(it.first, "A") }
            } else emptyList()
            val onlyB = if (mode == DuplicateScopeMode.COMPARE_TWO_FOLDERS) {
                itemsB.filter { it.first.absolutePath !in dupPaths }.take(200).map { toMember(it.first, "B") }
            } else emptyList()
            FolderDiffResult(sortedGroups, onlyA, onlyB)
        }
    }
}
