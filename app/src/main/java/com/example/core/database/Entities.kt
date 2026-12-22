package com.example.core.database

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.core.model.*

@Immutable
@Entity(
    tableName = "collections",
    indices = [
        Index(value = ["sourcePath"], unique = true),
        Index(value = ["status"]),
        Index(value = ["type"]),
        Index(value = ["parentCollectionId"])
    ]
)
data class CollectionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val type: CollectionType,
    val sourceType: CollectionSourceType,
    val parentCollectionId: Long? = null,
    val confidence: Float,
    val status: CollectionStatus,
    val backendType: BackendType,
    val volumeId: String = "primary",
    val sourcePath: String,
    val sourceUri: String? = null,
    val coverPath: String? = null,
    val memberCount: Int = 0,
    val totalSize: Long = 0L,
    val contentFingerprint: String? = null,
    val sourceLabel: String? = null,
    val userModified: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(
    tableName = "collection_members",
    foreignKeys = [
        ForeignKey(
            entity = CollectionEntity::class,
            parentColumns = ["id"],
            childColumns = ["collectionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["collectionId"]),
        Index(value = ["filePath"]),
        Index(value = ["fileIndexId"])
    ]
)
data class CollectionMemberEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val collectionId: Long,
    val fileIndexId: Long? = null,
    val filePath: String,
    val fileUri: String? = null,
    val archiveEntryPath: String? = null,
    val isVirtualEntry: Boolean = false,
    val fileName: String,
    val mimeType: String,
    val size: Long,
    val orderIndex: Int,
    val role: MemberRole = MemberRole.MEMBER,
    val memberStatus: MemberStatus = MemberStatus.PRESENT
)

@Immutable
@Entity(
    tableName = "tags",
    indices = [Index(value = ["name", "dimension"], unique = true)]
)
data class TagEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val dimension: TagDimension,
    val colorHex: Long? = null
)

@Entity(
    tableName = "collection_tags",
    primaryKeys = ["collectionId", "tagId"],
    foreignKeys = [
        ForeignKey(entity = CollectionEntity::class, parentColumns = ["id"], childColumns = ["collectionId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagEntity::class, parentColumns = ["id"], childColumns = ["tagId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index(value = ["tagId"])]
)
data class CollectionTagCrossRef(
    val collectionId: Long,
    val tagId: Long
)

@Immutable
@Entity(
    tableName = "evidences",
    foreignKeys = [
        ForeignKey(entity = CollectionEntity::class, parentColumns = ["id"], childColumns = ["collectionId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index(value = ["collectionId"])]
)
data class EvidenceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val collectionId: Long,
    val ruleId: String,
    val description: String,
    val weight: Float,
    val createdAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(
    tableName = "correction_memories",
    indices = [Index(value = ["patternType", "pattern"], unique = true)]
)
data class CorrectionMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val patternType: CorrectionPatternType,
    val pattern: String,
    val action: CorrectionAction,
    val correctedType: CollectionType? = null,
    val hitCount: Int = 1,
    val updatedAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(
    tableName = "file_index",
    indices = [
        Index(value = ["path"], unique = true),
        Index(value = ["parentPath"]),
        Index(value = ["name"]),
        Index(value = ["collectionId"]),
        Index(value = ["size"]),
        Index(value = ["isTrashed"]),
        Index(value = ["isHidden"])
    ]
)
data class FileIndexEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val volumeId: String = "primary",
    val parentPath: String,
    val path: String,
    val uri: String? = null,
    val name: String,
    val ext: String = "",
    val size: Long,
    val modified: Long,
    val mimeType: String,
    val isDirectory: Boolean,
    val isHidden: Boolean = false,
    val collectionId: Long? = null,
    val collectionName: String? = null,
    val tagsCache: String? = null,
    val backendType: BackendType = BackendType.LOCAL,
    val hashFast: String? = null,
    val hashFull: String? = null,
    val isTrashed: Boolean = false
)

@Fts4(contentEntity = FileIndexEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "file_index_fts")
data class FileIndexFtsEntity(
    val name: String,
    val collectionName: String?,
    val tagsCache: String?,
    val path: String
)

@Immutable
@Entity(tableName = "trash_entries")
data class TrashEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trashType: TrashType,
    val displayName: String,
    val originalPath: String,
    val originalUri: String? = null,
    val trashPath: String,
    val backendType: BackendType,
    val volumeId: String = "primary",
    val collectionId: Long? = null,
    val isDirectory: Boolean = false,
    val size: Long = 0L,
    val deletedAt: Long = System.currentTimeMillis(),
    val expireAt: Long? = null
)

@Immutable
@Entity(tableName = "storage_snapshots")
data class StorageSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val volumeId: String,
    val totalBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long,
    val physicalIndexedBytes: Long,
    val logicalCollectionBytes: Long,
    val scannedAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(
    tableName = "storage_folder_stats",
    primaryKeys = ["snapshotId", "folderPath"]
)
data class StorageFolderStatEntity(
    val snapshotId: Long,
    val folderPath: String,
    val folderName: String,
    val sizeBytes: Long,
    val fileCount: Int,
    val ratio: Float
)

@Immutable
@Entity(
    tableName = "storage_ext_stats",
    primaryKeys = ["snapshotId", "ext"]
)
data class StorageExtStatEntity(
    val snapshotId: Long,
    val ext: String,
    val sizeBytes: Long,
    val fileCount: Int
)

@Immutable
@Entity(
    tableName = "storage_large_items",
    indices = [Index(value = ["snapshotId", "sizeBytes"])]
)
data class StorageLargeItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val snapshotId: Long,
    val collectionId: Long? = null,
    val fileIndexId: Long? = null,
    val displayName: String,
    val path: String,
    val sizeBytes: Long,
    val memberCount: Int = 1,
    val isOldDownload: Boolean = false,
    val modified: Long
)

@Immutable
@Entity(
    tableName = "storage_duplicate_groups",
    indices = [Index(value = ["snapshotId"])]
)
data class StorageDuplicateGroupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val snapshotId: Long,
    val hashValue: String,
    val verificationLevel: DuplicateVerificationLevel,
    val singleSizeBytes: Long,
    val count: Int,
    val reclaimableBytes: Long
)

@Immutable
@Entity(
    tableName = "storage_duplicate_members",
    indices = [Index(value = ["groupId"])]
)
data class StorageDuplicateMemberEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val groupId: Long,
    val fileIndexId: Long,
    val fileName: String,
    val filePath: String,
    val collectionId: Long? = null,
    val collectionName: String? = null,
    val role: MemberRole = MemberRole.MEMBER,
    val isProtected: Boolean = false
)

@Immutable
@Entity(tableName = "transfer_records")
data class TransferRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val direction: TransferDirection,
    val sessionId: String,
    val peerFingerprint: String,
    val peerAlias: String,
    val isPeerCustomApp: Boolean = false,
    val filesCount: Int,
    val totalBytes: Long,
    val status: TransferStatus,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

@Immutable
@Entity(tableName = "pending_intakes")
data class PendingIntakeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val transferId: Long? = null,
    val sourceLabel: String = "LocalSend",
    val targetDirPath: String,
    val filesJson: String,
    val fileCount: Int = 0,
    val totalBytes: Long = 0L,
    val suggestedCollectionType: CollectionType? = null,
    val suggestedEvidence: String? = null,
    val confidence: Float? = null,
    val status: PendingIntakeStatus = PendingIntakeStatus.PENDING,
    val createdAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(
    tableName = "bookmarks",
    indices = [Index(value = ["path"], unique = true)]
)
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val path: String,
    val uri: String? = null,
    val backendType: BackendType = BackendType.LOCAL,
    val isPinned: Boolean = true,
    val lastVisitedAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(tableName = "organize_plans")
data class OrganizePlanEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val status: OrganizePlanStatus = OrganizePlanStatus.DRAFT,
    val actionCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val appliedAt: Long? = null
)

@Immutable
@Entity(
    tableName = "organize_actions",
    foreignKeys = [
        ForeignKey(entity = OrganizePlanEntity::class, parentColumns = ["id"], childColumns = ["planId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index(value = ["planId"])]
)
data class OrganizeActionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val planId: Long,
    val actionType: OrganizeActionType,
    val fromPath: String,
    val fromUri: String? = null,
    val toPath: String? = null,
    val toUri: String? = null,
    val collectionId: Long? = null,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
    val status: OrganizeActionStatus = OrganizeActionStatus.PENDING,
    val errorMessage: String? = null
)

@Immutable
@Entity(tableName = "transfer_transactions")
data class TransferTransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val isMove: Boolean,
    val collectionId: Long? = null,
    val srcBackend: BackendType,
    val dstBackend: BackendType,
    val dstParentPath: String,
    val state: TransferTxState = TransferTxState.PENDING,
    val manifestJson: String,
    val partPathsJson: String = "[]",
    val errorMessage: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

@Immutable
@Entity(
    tableName = "transfer_messages",
    indices = [
        Index(value = ["peerFingerprint"]),
        Index(value = ["createdAt"])
    ]
)
data class TransferMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val peerFingerprint: String,
    val peerAlias: String,
    val direction: TransferDirection,
    val kind: ChatMessageKind,
    val textContent: String,
    val filesJson: String = "[]",
    val totalBytes: Long = 0L,
    val sessionId: String? = null,
    val disposition: ReceiveDisposition? = null,
    val status: TransferStatus = TransferStatus.COMPLETED,
    val collectionId: Long? = null,
    val localDirPath: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

