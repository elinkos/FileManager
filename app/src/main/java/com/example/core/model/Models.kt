package com.example.core.model

import androidx.compose.runtime.Immutable

@Immutable
data class FileRef(
    val backendType: BackendType,
    val path: String,
    val uri: String? = null,
    val volumeId: String = "primary"
)

@Immutable
data class FileNode(
    val ref: FileRef,
    val parentPath: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val modified: Long,
    val created: Long = modified,
    val mimeType: String,
    val isHidden: Boolean = name.startsWith("."),
    val childCount: Int? = null,
    val flags: Set<BackendFlag> = emptySet(),
    val collectionId: Long? = null,
    val collectionName: String? = null,
    val collectionStatus: CollectionStatus? = null
)

@Immutable
data class BrowserTabState(
    val id: String,
    val title: String,
    val currentRef: FileRef,
    val sortField: SortField = SortField.NAME,
    val sortAscending: Boolean = true,
    val foldersFirst: Boolean = true,
    val viewMode: BrowserViewMode = BrowserViewMode.LIST,
    val selectedKeys: Set<String> = emptySet(),
    val lastClickedKey: String? = null,
    val calculatedFolderSizes: Map<String, Long> = emptyMap(),
    val canGoUp: Boolean = false
)

@Immutable
data class ClipboardState(
    val items: List<FileNode> = emptyList(),
    val isCut: Boolean = false
) {
    val isEmpty: Boolean get() = items.isEmpty()
}

@Immutable
data class TaskProgress(
    val id: String,
    val type: TaskType,
    val title: String,
    val detail: String = "",
    val processed: Int = 0,
    val total: Int = 0,
    val isIndeterminate: Boolean = false,
    val isRunning: Boolean = true,
    val isFailed: Boolean = false,
    val error: String? = null
)

@Immutable
data class VolumeInfo(
    val volumeId: String,
    val label: String,
    val rootPath: String,
    val totalBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long
)

@Immutable
data class ArchiveEntryNode(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val compressedSize: Long,
    val modified: Long
)

sealed interface RenameRule {
    val id: String
    val enabled: Boolean

    data class FindReplace(
        override val id: String,
        override val enabled: Boolean = true,
        val find: String,
        val replace: String,
        val useRegex: Boolean = false,
        val useWildcard: Boolean = false,
        val ignoreCase: Boolean = true,
        val deleteFromStartOffset: Int? = null,
        val deleteCount: Int = 0,
        val deleteFromEnd: Boolean = false
    ) : RenameRule

    data class InsertAffix(
        override val id: String,
        override val enabled: Boolean = true,
        val prefix: String = "",
        val suffix: String = "",
        val insertOffset: Int? = null,
        val insertText: String = ""
    ) : RenameRule

    data class SequenceNumber(
        override val id: String,
        override val enabled: Boolean = true,
        val start: Int = 1,
        val step: Int = 1,
        val padding: Int = 3,
        val atStart: Boolean = true,
        val separator: String = "_",
        val sortBy: RenameSortBy = RenameSortBy.NATURAL_NAME
    ) : RenameRule

    data class CaseAndExt(
        override val id: String,
        override val enabled: Boolean = true,
        val caseMode: CaseMode = CaseMode.UNCHANGED,
        val newExtension: String? = null,
        val removeExtension: Boolean = false
    ) : RenameRule

    data class TemplateVars(
        override val id: String,
        override val enabled: Boolean = true,
        val pattern: String // {CollectionName}, {ParentDir}, {Index}, {Date}, {Name}, {EXIF:DateTaken}, {EXIF:Model}, {ID3:Artist}, {ID3:Album}, {ID3:Title}, {ID3:Track}
    ) : RenameRule
}

enum class CaseMode(val label: String) {
    UNCHANGED("不变"),
    LOWER("全小写"),
    UPPER("全大写"),
    TITLE("首字母大写")
}

@Immutable
data class RenamePreviewItem(
    val originalPath: String,
    val originalName: String,
    val targetName: String,
    val collectionId: Long? = null,
    val backendType: BackendType = BackendType.LOCAL,
    val uri: String? = null,
    val hasConflict: Boolean = false,
    val conflictReason: String? = null
)

@Immutable
data class RenameMapping(
    val originalPath: String,
    val newPath: String,
    val backendType: BackendType = BackendType.LOCAL,
    val oldUri: String? = null,
    val newUri: String? = null
)

@Immutable
data class RenameBatch(
    val id: String,
    val timestamp: Long,
    val mappings: List<RenameMapping>
)

@Immutable
data class RenamePreset(
    val name: String,
    val rulesJson: String
)

@Immutable
data class ArchivePackOptions(
    val archiveName: String,
    val format: ArchiveFormat = ArchiveFormat.ZIP,
    val level: ZipCompressionLevel = ZipCompressionLevel.NORMAL,
    val password: String? = null,
    val splitSizeMb: Int = 0,
    val includeHidden: Boolean = false
)

@Immutable
data class ApkPackageInfo(
    val name: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sizeBytes: Long,
    val filePath: String,
    val signatureSha256: String,
    val isInstalledApp: Boolean = false
)

@Immutable
data class LocalSendPeer(
    val fingerprint: String,
    val alias: String,
    val ip: String,
    val port: Int = 53317,
    val protocol: String = "http",
    val deviceModel: String = "Android",
    val isCustomApp: Boolean = false,
    val isTrusted: Boolean = false,
    val lastSeenAt: Long = System.currentTimeMillis()
)

@Immutable
data class ArchivePasswordEntry(
    val id: String,
    val label: String,
    val password: String,
    val usedCount: Int = 0,
    val lastUsedAt: Long = System.currentTimeMillis()
)

@Immutable
data class IncomingFileOffer(
    val fileId: String,
    val fileName: String,
    val size: Long,
    val mimeType: String
)

data class IncomingTransferDecision(
    val acceptedFileIds: Set<String>,
    val disposition: ReceiveDisposition = ReceiveDisposition.PENDING_INTAKE,
    val targetCollectionName: String? = null,
    val targetCollectionType: CollectionType = CollectionType.PROJECT,
    val targetFolderPath: String? = null,
    val trustThisPeer: Boolean = false
)

@Immutable
data class SearchQuery(
    val raw: String,
    val includeTerms: List<String> = emptyList(),
    val orTerms: List<String> = emptyList(),
    val excludeTerms: List<String> = emptyList(),
    val typeFilter: String? = null,
    val minSizeBytes: Long? = null,
    val maxSizeBytes: Long? = null,
    val collectionFilter: String? = null,
    val tagFilter: String? = null,
    val includeHidden: Boolean = false
)

