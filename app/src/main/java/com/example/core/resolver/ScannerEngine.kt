package com.example.core.resolver

import com.example.core.archive.ArchiveManager
import com.example.core.backend.IoDispatchers
import com.example.core.backend.LocalFileBackend
import com.example.core.backend.NaturalSort
import com.example.core.database.*
import com.example.core.model.*
import com.example.core.prefs.PreferencesRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class ScanSummary(
    val indexedFiles: Int,
    val confirmedCollections: Int,
    val pendingCollections: Int
)

class ScannerEngine(
    private val db: AppDatabase,
    private val resolver: CollectionResolver,
    private val archiveManager: ArchiveManager,
    private val prefsRepo: PreferencesRepository
) {
    private val scanMutex = Mutex()
    private val noiseDirNames = setOf(
        ".mng_trash", ".mng_trash_fallback", "node_modules", ".gradle", ".git",
        "__pycache__", "venv", ".venv", "lost+found", ".thumbnails", "thumbnails",
        "cache", ".cache", "code_cache", "temp", "tmp", "build", "dist", "obj", "library"
    )

    suspend fun scanRoots(
        roots: List<File>,
        onProgress: (processedDirs: Int, currentPath: String) -> Unit = { _, _ -> }
    ): Result<ScanSummary> = scanMutex.withLock {
        withContext(IoDispatchers.scan) {
            runCatching {
                val prefs = prefsRepo.prefsFlow.first()
                val memories = db.collectionDao().getCorrectionMemoriesSync()
                val existingCollections = db.collectionDao().getAllSync().associateBy { it.sourcePath }

                val fileBatch = ArrayList<FileIndexEntity>(500)
                var totalFilesIndexed = 0
                var confirmedCount = 0
                var pendingCount = 0
                var dirsScanned = 0

                // Bottom-up traversal order via post-order stack
                val visitedDirs = mutableListOf<File>()
                val queue = ArrayDeque<File>()
                roots.filter { it.exists() && it.isDirectory }.forEach { queue.add(it) }

                while (queue.isNotEmpty()) {
                    val dir = queue.removeFirst()
                    val path = dir.absolutePath
                    if (prefs.excludedPaths.any { path.contains(it, ignoreCase = true) }) continue
                    if (dir.name.lowercase() in noiseDirNames) continue
                    visitedDirs.add(dir)

                    val subs = dir.listFiles { f -> f.isDirectory && f.name.lowercase() !in noiseDirNames } ?: emptyArray()
                    for (sub in subs) {
                        queue.add(sub)
                    }
                }

                // Bottom-up cache so parent directories can recognize multi-module umbrella projects
                val resolvedByPath = mutableMapOf<String, Pair<Long, ResolvedCandidate>>()
                // Process deepest directories first (Bottom-Up)
                val bottomUpDirs = visitedDirs.sortedByDescending { it.absolutePath.count { ch -> ch == '/' } }

                for (dir in bottomUpDirs) {
                    dirsScanned++
                    if (dirsScanned % 10 == 0) onProgress(dirsScanned, dir.absolutePath)

                    val children = dir.listFiles() ?: continue
                    val directDirs = children.filter { it.isDirectory && it.name != ".mng_trash" }
                    val directFiles = children.filter { it.isFile }

                    // Index all entries into FileIndexEntity batch
                    for (child in children) {
                        if (child.name == ".mng_trash") continue
                        val mime = if (child.isDirectory) "vnd.android.document/directory"
                        else LocalFileBackend.guessMime(child.name)
                        fileBatch.add(
                            FileIndexEntity(
                                volumeId = "primary",
                                parentPath = dir.absolutePath,
                                path = child.absolutePath,
                                uri = null,
                                name = child.name,
                                ext = if (child.isDirectory) "" else child.extension.lowercase(),
                                size = if (child.isDirectory) 0L else child.length(),
                                modified = child.lastModified(),
                                mimeType = mime,
                                isDirectory = child.isDirectory,
                                isHidden = child.name.startsWith(".") || child.isHidden,
                                backendType = BackendType.LOCAL,
                                isTrashed = false
                            )
                        )
                        if (!child.isDirectory) totalFilesIndexed++

                        if (fileBatch.size >= 500) {
                            db.fileIndexDao().upsertInBatches(fileBatch.toList(), 500)
                            fileBatch.clear()
                        }
                    }

                    // Skip collection resolution when disabled or outside configured collectionScanRoots
                    if (!prefs.collectionsEnabled) continue
                    if (prefs.collectionScanRoots.isNotEmpty() &&
                        prefs.collectionScanRoots.none { root ->
                            val clean = root.trimEnd('/')
                            dir.absolutePath == clean || dir.absolutePath.startsWith("$clean/")
                        }
                    ) continue

                    // Check existing user-locked/confirmed collection protection
                    val existing = existingCollections[dir.absolutePath]
                    if (existing != null && (existing.status == CollectionStatus.LOCKED || existing.userModified)) {
                        syncFolderMembers(existing.id, existing.name, directFiles)
                        continue
                    }

                    // Gather already-resolved direct child collections for multi-module umbrella detection
                    val childEntries = directDirs.mapNotNull { resolvedByPath[it.absolutePath] }
                    val childCandidates = childEntries.map { it.second }

                    // Evaluate folder as candidate collection
                    val candidate = resolver.evaluateFolder(
                        dir = dir,
                        directFiles = directFiles,
                        directSubdirs = directDirs,
                        memories = memories,
                        confirmThreshold = prefs.confirmThreshold,
                        pendingThreshold = prefs.pendingThreshold,
                        childCollections = childCandidates
                    )

                    if (candidate != null) {
                        val savedId = persistCandidate(candidate, existing)
                        syncFolderMembers(savedId, candidate.name, directFiles)
                        resolvedByPath[dir.absolutePath] = savedId to candidate
                        // Link direct child collections under this umbrella project (prevent 3 unrelated top-level cards)
                        if (candidate.type == CollectionType.PROJECT && childEntries.isNotEmpty()) {
                            for ((childId, _) in childEntries) {
                                val childCol = db.collectionDao().getById(childId) ?: continue
                                if (childCol.parentCollectionId != savedId && childCol.status != CollectionStatus.LOCKED) {
                                    db.collectionDao().upsert(childCol.copy(parentCollectionId = savedId, updatedAt = System.currentTimeMillis()))
                                }
                            }
                            val aggMemberCount = candidate.memberCount + childEntries.sumOf { it.second.memberCount }
                            val aggTotalSize = candidate.totalSize + childEntries.sumOf { it.second.totalSize }
                            db.collectionDao().updateCounts(savedId, aggMemberCount, aggTotalSize)
                        }
                        if (candidate.status == CollectionStatus.CONFIRMED) confirmedCount++ else pendingCount++
                    }

                    // Evaluate archive files inside folder if not already inside a confirmed Project/Course
                    val isInsideProject = candidate != null &&
                        (candidate.type == CollectionType.PROJECT || candidate.type == CollectionType.COURSE)
                    if (!isInsideProject) {
                        for (file in directFiles) {
                            if (!MetadataSampler.isArchive(file.name)) continue
                            val existingArch = existingCollections[file.absolutePath]
                            if (existingArch != null && (existingArch.status == CollectionStatus.LOCKED || existingArch.userModified)) {
                                continue
                            }
                            val archCandidate = resolver.evaluateArchive(
                                archiveFile = file,
                                memories = memories,
                                confirmThreshold = prefs.confirmThreshold,
                                pendingThreshold = prefs.pendingThreshold
                            ) ?: continue
                            val savedId = persistCandidate(archCandidate, existingArch)
                            persistArchiveVirtualMembers(savedId, file)
                            if (archCandidate.status == CollectionStatus.CONFIRMED) confirmedCount++ else pendingCount++
                        }
                    }
                }

                if (fileBatch.isNotEmpty()) {
                    db.fileIndexDao().upsertInBatches(fileBatch.toList(), 500)
                    fileBatch.clear()
                }

                // Mark any collection whose source path vanished as MISSING (preserving user tags/memories)
                val allAfter = db.collectionDao().getAllSync()
                for (col in allAfter) {
                    if (col.backendType == BackendType.LOCAL && col.status != CollectionStatus.MISSING) {
                        if (!File(col.sourcePath).exists()) {
                            db.collectionDao().updateStatus(col.id, CollectionStatus.MISSING)
                        }
                    }
                }

                ScanSummary(totalFilesIndexed, confirmedCount, pendingCount)
            }
        }
    }

    private suspend fun persistCandidate(candidate: ResolvedCandidate, existing: CollectionEntity?): Long {
        val now = System.currentTimeMillis()
        val entity = CollectionEntity(
            id = existing?.id ?: 0L,
            name = candidate.name,
            type = candidate.type,
            sourceType = candidate.sourceType,
            parentCollectionId = existing?.parentCollectionId,
            confidence = candidate.confidence,
            status = candidate.status,
            backendType = BackendType.LOCAL,
            volumeId = "primary",
            sourcePath = candidate.sourcePath,
            sourceUri = null,
            coverPath = candidate.coverPath,
            memberCount = candidate.memberCount,
            totalSize = candidate.totalSize,
            sourceLabel = candidate.sourceLabel,
            userModified = existing?.userModified ?: false,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now
        )
        val id = db.collectionDao().upsert(entity)
        db.collectionDao().deleteEvidencesForCollection(id)
        db.collectionDao().insertEvidences(candidate.evidences.map { it.copy(collectionId = id) })

        // Attach TYPE, SOURCE, and detected engine/project tags automatically
        attachTag(id, candidate.type.displayName, TagDimension.TYPE)
        candidate.sourceLabel?.let { attachTag(id, it, TagDimension.SOURCE) }
        candidate.extraTags.forEach { attachTag(id, it, TagDimension.THEME) }
        return id
    }

    private suspend fun syncFolderMembers(collectionId: Long, collectionName: String, files: List<File>) {
        val sorted = files.sortedWith { a, b -> NaturalSort.compareNames(a.name, b.name) }
        val members = sorted.mapIndexed { idx, file ->
            val lower = file.name.lowercase()
            val role = when {
                lower in setOf("cover.jpg", "cover.png", "cover.webp", "folder.jpg") -> MemberRole.COVER
                lower == "comicinfo.xml" || lower == "info.json" || lower == ".nomedia" ||
                    lower.endsWith(".nfo") || lower.endsWith(".m3u") -> MemberRole.METADATA
                idx == 0 && MetadataSampler.isImage(file.name) -> MemberRole.COVER
                else -> MemberRole.MEMBER
            }
            CollectionMemberEntity(
                collectionId = collectionId,
                filePath = file.absolutePath,
                fileName = file.name,
                mimeType = LocalFileBackend.guessMime(file.name),
                size = file.length(),
                orderIndex = idx,
                role = role,
                memberStatus = MemberStatus.PRESENT
            )
        }
        db.collectionDao().deleteMembersForCollection(collectionId)
        db.collectionDao().insertMembers(members)
        val parentPath = files.firstOrNull()?.parentFile?.absolutePath ?: return
        db.fileIndexDao().bindCollectionForFolder(parentPath, collectionId, collectionName)
    }

    private suspend fun persistArchiveVirtualMembers(collectionId: Long, archiveFile: File) {
        val entries = archiveManager.listEntries(archiveFile).getOrNull()?.filter { !it.isDirectory } ?: return
        val sorted = entries.sortedWith { a, b -> NaturalSort.compareNames(a.path, b.path) }
        val members = sorted.take(500).mapIndexed { idx, entry ->
            val role = if (idx == 0 && MetadataSampler.isImage(entry.name)) MemberRole.COVER else MemberRole.MEMBER
            CollectionMemberEntity(
                collectionId = collectionId,
                fileIndexId = null,
                filePath = archiveFile.absolutePath,
                archiveEntryPath = entry.path,
                isVirtualEntry = true,
                fileName = entry.name,
                mimeType = LocalFileBackend.guessMime(entry.name),
                size = entry.size,
                orderIndex = idx,
                role = role,
                memberStatus = MemberStatus.PRESENT
            )
        }
        db.collectionDao().deleteMembersForCollection(collectionId)
        db.collectionDao().insertMembers(members)
    }

    private suspend fun attachTag(collectionId: Long, name: String, dimension: TagDimension) {
        val dao = db.collectionDao()
        var tag = dao.getTag(name, dimension)
        val tagId = if (tag != null) tag.id else {
            val inserted = dao.insertTag(TagEntity(name = name, dimension = dimension))
            if (inserted > 0) inserted else dao.getTag(name, dimension)?.id ?: return
        }
        dao.insertCollectionTag(CollectionTagCrossRef(collectionId, tagId))
    }
}
