package com.example.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.example.core.model.*

class Converters {
    @TypeConverter fun toCollectionType(v: String) = CollectionType.valueOf(v)
    @TypeConverter fun fromCollectionType(v: CollectionType) = v.name

    @TypeConverter fun toCollectionSourceType(v: String) = CollectionSourceType.valueOf(v)
    @TypeConverter fun fromCollectionSourceType(v: CollectionSourceType) = v.name

    @TypeConverter fun toCollectionStatus(v: String) = CollectionStatus.valueOf(v)
    @TypeConverter fun fromCollectionStatus(v: CollectionStatus) = v.name

    @TypeConverter fun toBackendType(v: String) = BackendType.valueOf(v)
    @TypeConverter fun fromBackendType(v: BackendType) = v.name

    @TypeConverter fun toMemberRole(v: String) = MemberRole.valueOf(v)
    @TypeConverter fun fromMemberRole(v: MemberRole) = v.name

    @TypeConverter fun toMemberStatus(v: String) = MemberStatus.valueOf(v)
    @TypeConverter fun fromMemberStatus(v: MemberStatus) = v.name

    @TypeConverter fun toTagDimension(v: String) = TagDimension.valueOf(v)
    @TypeConverter fun fromTagDimension(v: TagDimension) = v.name

    @TypeConverter fun toCorrectionPatternType(v: String) = CorrectionPatternType.valueOf(v)
    @TypeConverter fun fromCorrectionPatternType(v: CorrectionPatternType) = v.name

    @TypeConverter fun toCorrectionAction(v: String) = CorrectionAction.valueOf(v)
    @TypeConverter fun fromCorrectionAction(v: CorrectionAction) = v.name

    @TypeConverter fun toTrashType(v: String) = TrashType.valueOf(v)
    @TypeConverter fun fromTrashType(v: TrashType) = v.name

    @TypeConverter fun toDupLevel(v: String) = DuplicateVerificationLevel.valueOf(v)
    @TypeConverter fun fromDupLevel(v: DuplicateVerificationLevel) = v.name

    @TypeConverter fun toTransferDir(v: String) = TransferDirection.valueOf(v)
    @TypeConverter fun fromTransferDir(v: TransferDirection) = v.name

    @TypeConverter fun toTransferStatus(v: String) = TransferStatus.valueOf(v)
    @TypeConverter fun fromTransferStatus(v: TransferStatus) = v.name

    @TypeConverter fun toPendingIntakeStatus(v: String) = PendingIntakeStatus.valueOf(v)
    @TypeConverter fun fromPendingIntakeStatus(v: PendingIntakeStatus) = v.name

    @TypeConverter fun toOrganizePlanStatus(v: String) = OrganizePlanStatus.valueOf(v)
    @TypeConverter fun fromOrganizePlanStatus(v: OrganizePlanStatus) = v.name

    @TypeConverter fun toOrganizeActionType(v: String) = OrganizeActionType.valueOf(v)
    @TypeConverter fun fromOrganizeActionType(v: OrganizeActionType) = v.name

    @TypeConverter fun toOrganizeActionStatus(v: String) = OrganizeActionStatus.valueOf(v)
    @TypeConverter fun fromOrganizeActionStatus(v: OrganizeActionStatus) = v.name

    @TypeConverter fun toConflictPolicy(v: String) = ConflictPolicy.valueOf(v)
    @TypeConverter fun fromConflictPolicy(v: ConflictPolicy) = v.name

    @TypeConverter fun toTransferTxState(v: String) = TransferTxState.valueOf(v)
    @TypeConverter fun fromTransferTxState(v: TransferTxState) = v.name

    @TypeConverter fun toChatMessageKind(v: String) = ChatMessageKind.valueOf(v)
    @TypeConverter fun fromChatMessageKind(v: ChatMessageKind) = v.name

    @TypeConverter fun toReceiveDisposition(v: String) = ReceiveDisposition.valueOf(v)
    @TypeConverter fun fromReceiveDisposition(v: ReceiveDisposition) = v.name
}

@Database(
    entities = [
        CollectionEntity::class,
        CollectionMemberEntity::class,
        TagEntity::class,
        CollectionTagCrossRef::class,
        EvidenceEntity::class,
        CorrectionMemoryEntity::class,
        FileIndexEntity::class,
        TrashEntryEntity::class,
        StorageSnapshotEntity::class,
        StorageFolderStatEntity::class,
        StorageExtStatEntity::class,
        StorageLargeItemEntity::class,
        StorageDuplicateGroupEntity::class,
        StorageDuplicateMemberEntity::class,
        TransferRecordEntity::class,
        PendingIntakeEntity::class,
        BookmarkEntity::class,
        OrganizePlanEntity::class,
        OrganizeActionEntity::class,
        TransferTransactionEntity::class,
        FileIndexFtsEntity::class,
        TransferMessageEntity::class
    ],
    version = 3,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun collectionDao(): CollectionDao
    abstract fun fileIndexDao(): FileIndexDao
    abstract fun trashDao(): TrashDao
    abstract fun auditDao(): AuditDao
    abstract fun transferDao(): TransferDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun organizePlanDao(): OrganizePlanDao
    abstract fun transferTxDao(): TransferTransactionDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "foliovault.db"
            ).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
}
