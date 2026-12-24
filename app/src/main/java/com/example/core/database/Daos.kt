package com.example.core.database

import androidx.room.*
import com.example.core.model.*
import kotlinx.coroutines.flow.Flow

@Dao
interface CollectionDao {
    @Query("SELECT * FROM collections WHERE status IN (:statuses) ORDER BY updatedAt DESC")
    fun observeByStatuses(statuses: List<CollectionStatus>): Flow<List<CollectionEntity>>

    @Query("SELECT * FROM collections WHERE status = 'CANDIDATE' ORDER BY confidence DESC, updatedAt DESC")
    fun observePending(): Flow<List<CollectionEntity>>

    @Query("SELECT COUNT(*) FROM collections WHERE status = 'CANDIDATE'")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM collections")
    suspend fun getAllSync(): List<CollectionEntity>

    @Query("SELECT * FROM collections WHERE id = :id")
    suspend fun getById(id: Long): CollectionEntity?

    @Query("SELECT * FROM collections WHERE id = :id")
    fun observeById(id: Long): Flow<CollectionEntity?>

    @Query("SELECT * FROM collections WHERE sourcePath = :sourcePath LIMIT 1")
    suspend fun getBySourcePath(sourcePath: String): CollectionEntity?

    @Query("SELECT * FROM collections WHERE parentCollectionId = :parentId")
    suspend fun getChildren(parentId: Long): List<CollectionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(collection: CollectionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(collections: List<CollectionEntity>): List<Long>

    @Query("UPDATE collections SET status = :status, userModified = 1, updatedAt = :now WHERE id = :id")
    suspend fun updateStatus(id: Long, status: CollectionStatus, now: Long = System.currentTimeMillis())

    @Query("UPDATE collections SET type = :type, status = :status, userModified = 1, updatedAt = :now WHERE id = :id")
    suspend fun updateTypeAndStatus(id: Long, type: CollectionType, status: CollectionStatus, now: Long = System.currentTimeMillis())

    @Query("UPDATE collections SET name = :name, sourcePath = :path, updatedAt = :now WHERE id = :id")
    suspend fun updateNameAndPath(id: Long, name: String, path: String, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM collections WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM collections")
    suspend fun clearAll()

    // Members
    @Query("SELECT * FROM collection_members WHERE collectionId = :collectionId ORDER BY orderIndex ASC, fileName ASC")
    fun observeMembers(collectionId: Long): Flow<List<CollectionMemberEntity>>

    @Query("SELECT * FROM collection_members WHERE collectionId = :collectionId ORDER BY orderIndex ASC, fileName ASC")
    suspend fun getMembersSync(collectionId: Long): List<CollectionMemberEntity>

    @Query("SELECT * FROM collection_members WHERE filePath = :filePath LIMIT 1")
    suspend fun getMemberByPath(filePath: String): CollectionMemberEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMembers(members: List<CollectionMemberEntity>)

    @Query("DELETE FROM collection_members WHERE collectionId = :collectionId")
    suspend fun deleteMembersForCollection(collectionId: Long)

    @Query("DELETE FROM collection_members WHERE filePath = :filePath")
    suspend fun deleteMemberByPath(filePath: String)

    @Query("UPDATE collection_members SET filePath = :newPath, fileName = :newName WHERE filePath = :oldPath")
    suspend fun updateMemberPath(oldPath: String, newPath: String, newName: String)

    // Evidence
    @Query("SELECT * FROM evidences WHERE collectionId = :collectionId ORDER BY weight DESC")
    fun observeEvidences(collectionId: Long): Flow<List<EvidenceEntity>>

    @Query("SELECT * FROM evidences WHERE collectionId = :collectionId ORDER BY weight DESC")
    suspend fun getEvidencesSync(collectionId: Long): List<EvidenceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvidences(evidences: List<EvidenceEntity>)

    @Query("DELETE FROM evidences WHERE collectionId = :collectionId")
    suspend fun deleteEvidencesForCollection(collectionId: Long)

    // Tags
    @Query("""
        SELECT t.* FROM tags t
        INNER JOIN collection_tags ct ON t.id = ct.tagId
        WHERE ct.collectionId = :collectionId
        ORDER BY t.dimension, t.name
    """)
    fun observeTagsForCollection(collectionId: Long): Flow<List<TagEntity>>

    @Query("SELECT * FROM tags ORDER BY dimension, name")
    fun observeAllTags(): Flow<List<TagEntity>>

    @Query("SELECT * FROM tags WHERE name = :name AND dimension = :dimension LIMIT 1")
    suspend fun getTag(name: String, dimension: TagDimension): TagEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTag(tag: TagEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCollectionTag(crossRef: CollectionTagCrossRef)

    @Query("DELETE FROM collection_tags WHERE collectionId = :collectionId AND tagId = :tagId")
    suspend fun removeCollectionTag(collectionId: Long, tagId: Long)

    @Query("SELECT * FROM collection_tags")
    fun observeAllCollectionTags(): Flow<List<CollectionTagCrossRef>>

    @Query("SELECT * FROM collection_tags")
    suspend fun getAllCollectionTagsSync(): List<CollectionTagCrossRef>

    @Query("SELECT * FROM tags")
    suspend fun getAllTagsSync(): List<TagEntity>

    @Query("UPDATE collections SET memberCount = :count, totalSize = :totalSize, updatedAt = :now WHERE id = :id")
    suspend fun updateCounts(id: Long, count: Int, totalSize: Long, now: Long = System.currentTimeMillis())

    // Correction Memory
    @Query("SELECT * FROM correction_memories ORDER BY updatedAt DESC")
    fun observeCorrectionMemories(): Flow<List<CorrectionMemoryEntity>>

    @Query("SELECT * FROM correction_memories")
    suspend fun getCorrectionMemoriesSync(): List<CorrectionMemoryEntity>

    @Query("SELECT * FROM correction_memories WHERE patternType = :type AND pattern = :pattern LIMIT 1")
    suspend fun getCorrectionMemory(type: CorrectionPatternType, pattern: String): CorrectionMemoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCorrectionMemory(entity: CorrectionMemoryEntity): Long

    @Query("DELETE FROM correction_memories WHERE id = :id")
    suspend fun deleteCorrectionMemory(id: Long)
}

@Dao
interface FileIndexDao {
    @Query("SELECT COUNT(*) FROM file_index WHERE isTrashed = 0")
    fun observeIndexedCount(): Flow<Int>

    @Query("SELECT * FROM file_index WHERE parentPath = :parentPath AND isTrashed = 0 AND (:showHidden = 1 OR isHidden = 0)")
    suspend fun listChildrenSync(parentPath: String, showHidden: Boolean): List<FileIndexEntity>

    @Query("SELECT * FROM file_index WHERE path = :path LIMIT 1")
    suspend fun getByPath(path: String): FileIndexEntity?

    @Query("SELECT * FROM file_index WHERE isTrashed = 0 AND isDirectory = 0")
    suspend fun getAllFilesSync(): List<FileIndexEntity>

    @Query("SELECT * FROM file_index WHERE isTrashed = 0")
    suspend fun getAllEntriesSync(): List<FileIndexEntity>

    @Query("""
        SELECT * FROM file_index
        WHERE isTrashed = 0
        AND (:includeHidden = 1 OR isHidden = 0)
        AND (name LIKE '%' || :term || '%' OR COALESCE(collectionName, '') LIKE '%' || :term || '%' OR COALESCE(tagsCache, '') LIKE '%' || :term || '%' OR path LIKE '%' || :term || '%')
        ORDER BY isDirectory DESC, modified DESC
        LIMIT :limit
    """)
    suspend fun searchByTerm(term: String, includeHidden: Boolean, limit: Int = 300): List<FileIndexEntity>

    @Query("""
        SELECT file_index.* FROM file_index
        JOIN file_index_fts ON file_index.id = file_index_fts.rowid
        WHERE file_index_fts MATCH :ftsQuery
        AND file_index.isTrashed = 0
        AND (:includeHidden = 1 OR file_index.isHidden = 0)
        ORDER BY file_index.isDirectory DESC, file_index.modified DESC
        LIMIT :limit
    """)
    suspend fun searchFts(ftsQuery: String, includeHidden: Boolean, limit: Int = 300): List<FileIndexEntity>

    @Query("""
        SELECT * FROM file_index
        WHERE isTrashed = 0
        AND (:includeHidden = 1 OR isHidden = 0)
        ORDER BY isDirectory DESC, modified DESC
        LIMIT :limit
    """)
    suspend fun getRecentOrAllLimited(includeHidden: Boolean, limit: Int = 500): List<FileIndexEntity>

    @Query("""
        SELECT * FROM file_index
        WHERE isTrashed = 0
        AND isDirectory = 0
        AND (:includeHidden = 1 OR isHidden = 0)
        AND ext IN (:exts)
        ORDER BY modified DESC
        LIMIT :limit
    """)
    suspend fun getFilesByExtensions(exts: List<String>, includeHidden: Boolean, limit: Int = 300): List<FileIndexEntity>

    @Query("""
        SELECT COUNT(*) FROM file_index
        WHERE isTrashed = 0
        AND isDirectory = 0
        AND (:includeHidden = 1 OR isHidden = 0)
        AND ext IN (:exts)
    """)
    suspend fun countFilesByExtensions(exts: List<String>, includeHidden: Boolean): Int

    @Query("""
        SELECT COALESCE(SUM(size), 0) FROM file_index
        WHERE isTrashed = 0
        AND isDirectory = 0
        AND (:includeHidden = 1 OR isHidden = 0)
        AND ext IN (:exts)
    """)
    suspend fun sumSizeByExtensions(exts: List<String>, includeHidden: Boolean): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<FileIndexEntity>)

    @Transaction
    suspend fun upsertInBatches(items: List<FileIndexEntity>, batchSize: Int = 500) {
        items.chunked(batchSize).forEach { chunk ->
            upsertAll(chunk)
        }
    }

    @Query("UPDATE file_index SET collectionId = :collectionId, collectionName = :collectionName WHERE parentPath = :parentPath OR path = :parentPath")
    suspend fun bindCollectionForFolder(parentPath: String, collectionId: Long?, collectionName: String?)

    @Query("UPDATE file_index SET path = :newPath, name = :newName, parentPath = :newParent, isHidden = :isHidden WHERE path = :oldPath")
    suspend fun updatePath(oldPath: String, newPath: String, newName: String, newParent: String, isHidden: Boolean)

    @Query("UPDATE file_index SET hashFast = :hashFast WHERE id = :id")
    suspend fun updateHashFast(id: Long, hashFast: String)

    @Query("UPDATE file_index SET hashFull = :hashFull WHERE id = :id")
    suspend fun updateHashFull(id: Long, hashFull: String)

    @Query("UPDATE file_index SET isTrashed = :trashed WHERE path = :path OR path LIKE :path || '/%'")
    suspend fun markTrashed(path: String, trashed: Boolean)

    @Query("DELETE FROM file_index WHERE path = :path OR path LIKE :path || '/%'")
    suspend fun deleteByPathPrefix(path: String)

    @Query("DELETE FROM file_index")
    suspend fun clearAll()
}

@Dao
interface TrashDao {
    @Query("SELECT * FROM trash_entries ORDER BY deletedAt DESC")
    fun observeAll(): Flow<List<TrashEntryEntity>>

    @Query("SELECT * FROM trash_entries ORDER BY deletedAt DESC")
    suspend fun getAllSync(): List<TrashEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: TrashEntryEntity): Long

    @Query("DELETE FROM trash_entries WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM trash_entries")
    suspend fun clearAll()
}

@Dao
interface AuditDao {
    @Query("SELECT * FROM storage_snapshots ORDER BY scannedAt DESC LIMIT 1")
    fun observeLatestSnapshot(): Flow<StorageSnapshotEntity?>

    @Query("SELECT * FROM storage_folder_stats WHERE snapshotId = :snapshotId ORDER BY sizeBytes DESC LIMIT 40")
    fun observeFolderStats(snapshotId: Long): Flow<List<StorageFolderStatEntity>>

    @Query("SELECT * FROM storage_ext_stats WHERE snapshotId = :snapshotId ORDER BY sizeBytes DESC")
    fun observeExtStats(snapshotId: Long): Flow<List<StorageExtStatEntity>>

    @Query("SELECT * FROM storage_large_items WHERE snapshotId = :snapshotId AND sizeBytes >= :minBytes ORDER BY sizeBytes DESC LIMIT 200")
    fun observeLargeItems(snapshotId: Long, minBytes: Long): Flow<List<StorageLargeItemEntity>>

    @Query("SELECT * FROM storage_duplicate_groups WHERE snapshotId = :snapshotId ORDER BY reclaimableBytes DESC")
    fun observeDuplicateGroups(snapshotId: Long): Flow<List<StorageDuplicateGroupEntity>>

    @Query("SELECT * FROM storage_duplicate_members WHERE groupId IN (SELECT id FROM storage_duplicate_groups WHERE snapshotId = :snapshotId)")
    fun observeDuplicateMembers(snapshotId: Long): Flow<List<StorageDuplicateMemberEntity>>

    @Insert
    suspend fun insertSnapshot(snapshot: StorageSnapshotEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolderStats(items: List<StorageFolderStatEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExtStats(items: List<StorageExtStatEntity>)

    @Insert
    suspend fun insertLargeItems(items: List<StorageLargeItemEntity>)

    @Insert
    suspend fun insertDuplicateGroup(group: StorageDuplicateGroupEntity): Long

    @Insert
    suspend fun insertDuplicateMembers(members: List<StorageDuplicateMemberEntity>)

    @Query("DELETE FROM storage_snapshots")
    suspend fun clearSnapshots()
    @Query("DELETE FROM storage_folder_stats")
    suspend fun clearFolderStats()
    @Query("DELETE FROM storage_ext_stats")
    suspend fun clearExtStats()
    @Query("DELETE FROM storage_large_items")
    suspend fun clearLargeItems()
    @Query("DELETE FROM storage_duplicate_groups")
    suspend fun clearDupGroups()
    @Query("DELETE FROM storage_duplicate_members")
    suspend fun clearDupMembers()

    @Transaction
    suspend fun clearAllAudit() {
        clearDupMembers()
        clearDupGroups()
        clearLargeItems()
        clearExtStats()
        clearFolderStats()
        clearSnapshots()
    }
}

@Dao
interface TransferDao {
    @Query("SELECT * FROM transfer_records ORDER BY createdAt DESC LIMIT 100")
    fun observeRecords(): Flow<List<TransferRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecord(record: TransferRecordEntity): Long

    @Query("UPDATE transfer_records SET status = :status, errorMessage = :error, completedAt = :completedAt WHERE id = :id")
    suspend fun updateRecordStatus(id: Long, status: TransferStatus, error: String? = null, completedAt: Long? = System.currentTimeMillis())

    @Query("SELECT * FROM pending_intakes WHERE status = 'PENDING' ORDER BY createdAt DESC")
    fun observePendingIntakes(): Flow<List<PendingIntakeEntity>>

    @Query("SELECT COUNT(*) FROM pending_intakes WHERE status = 'PENDING'")
    fun observePendingIntakeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingIntake(intake: PendingIntakeEntity): Long

    @Query("UPDATE pending_intakes SET status = :status WHERE id = :id")
    suspend fun updatePendingIntakeStatus(id: Long, status: PendingIntakeStatus)

    @Query("SELECT * FROM transfer_messages WHERE peerFingerprint = :peerFingerprint ORDER BY createdAt ASC LIMIT 200")
    fun observeMessagesForPeer(peerFingerprint: String): Flow<List<TransferMessageEntity>>

    @Query("SELECT * FROM transfer_messages ORDER BY createdAt DESC LIMIT 300")
    fun observeAllMessages(): Flow<List<TransferMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: TransferMessageEntity): Long

    @Query("UPDATE transfer_messages SET status = :status, disposition = COALESCE(:disposition, disposition), collectionId = COALESCE(:collectionId, collectionId), localDirPath = COALESCE(:localDirPath, localDirPath) WHERE id = :id")
    suspend fun updateMessage(
        id: Long,
        status: TransferStatus,
        disposition: ReceiveDisposition? = null,
        collectionId: Long? = null,
        localDirPath: String? = null
    )
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks ORDER BY isPinned DESC, lastVisitedAt DESC")
    fun observeAll(): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks")
    suspend fun getAllSync(): List<BookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(bookmark: BookmarkEntity): Long

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface OrganizePlanDao {
    @Query("SELECT * FROM organize_plans ORDER BY createdAt DESC LIMIT 40")
    fun observePlans(): Flow<List<OrganizePlanEntity>>

    @Query("SELECT * FROM organize_actions WHERE planId = :planId ORDER BY id ASC")
    suspend fun getActionsForPlan(planId: Long): List<OrganizeActionEntity>

    @Insert
    suspend fun insertPlan(plan: OrganizePlanEntity): Long

    @Insert
    suspend fun insertActions(actions: List<OrganizeActionEntity>)

    @Query("UPDATE organize_plans SET status = :status, appliedAt = :appliedAt WHERE id = :id")
    suspend fun updatePlanStatus(id: Long, status: OrganizePlanStatus, appliedAt: Long? = null)

    @Query("UPDATE organize_actions SET status = :status, errorMessage = :error WHERE id = :id")
    suspend fun updateActionStatus(id: Long, status: OrganizeActionStatus, error: String? = null)

    @Query("DELETE FROM organize_plans WHERE id = :id")
    suspend fun deletePlan(id: Long)
}

@Dao
interface TransferTransactionDao {
    @Query("SELECT * FROM transfer_transactions WHERE state IN ('PENDING', 'COPYING', 'VERIFYING', 'ROLLING_BACK') ORDER BY updatedAt DESC")
    fun observeUnfinished(): Flow<List<TransferTransactionEntity>>

    @Query("SELECT * FROM transfer_transactions WHERE state IN ('PENDING', 'COPYING', 'VERIFYING', 'ROLLING_BACK')")
    suspend fun getUnfinishedSync(): List<TransferTransactionEntity>

    @Insert
    suspend fun insert(tx: TransferTransactionEntity): Long

    @Query("UPDATE transfer_transactions SET state = :state, partPathsJson = :partsJson, errorMessage = :error, updatedAt = :now WHERE id = :id")
    suspend fun updateState(
        id: Long,
        state: TransferTxState,
        partsJson: String? = null,
        error: String? = null,
        now: Long = System.currentTimeMillis()
    )
}
