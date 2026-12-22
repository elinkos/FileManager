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
    val category: String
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
        largeThresholdBytes: Long = 20L * 1024 * 1024,
        oldDownloadDays: Int = 30
    ): Result<Long> = withContext(IoDispatchers.heavy) {
        runCatching {
            val vol = getPrimaryVolumeInfo()
            val allFiles = db.fileIndexDao().getAllFilesSync()
            val allCollections = db.collectionDao().getAllSync()
            val activeCollections = allCollections.filter {
                it.status == CollectionStatus.CONFIRMED || it.status == CollectionStatus.LOCKED
            }

            // Only sum leaf collections to prevent parent-child double counting
            val parentIds = activeCollections.mapNotNull { it.parentCollectionId }.toSet()
            val leafCollections = activeCollections.filter { it.id !in parentIds }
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
                if (f.collectionId == null && f.size >= largeThresholdBytes) {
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

    suspend fun findCleanupCandidates(): List<CleanupCandidate> = withContext(IoDispatchers.scan) {
        val entries = db.fileIndexDao().getAllEntriesSync()
        val list = mutableListOf<CleanupCandidate>()
        val junkExts = setOf("tmp", "log", "bak")
        for (e in entries) {
            val f = File(e.path)
            if (!f.exists()) continue
            when {
                !e.isDirectory && e.size == 0L && e.name != ".nomedia" ->
                    list.add(CleanupCandidate(e.path, e.name, 0L, false, "0 字节空文件"))
                !e.isDirectory && e.ext in junkExts ->
                    list.add(CleanupCandidate(e.path, e.name, e.size, false, "临时/日志残留"))
                !e.isDirectory && e.ext == "apk" ->
                    list.add(CleanupCandidate(e.path, e.name, e.size, false, "APK 安装包"))
                e.isDirectory && (f.list()?.isEmpty() == true) && !e.name.startsWith(".") ->
                    list.add(CleanupCandidate(e.path, e.name, 0L, true, "空文件夹"))
            }
        }
        list.take(200)
    }
}
