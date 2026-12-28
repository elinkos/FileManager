package com.example.ui

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.FolioVaultApp
import com.example.core.ai.AiAssistantService
import com.example.core.ai.AiSkill
import com.example.core.archive.ArchivePasswordRequiredException
import com.example.core.audit.CleanupCandidate
import com.example.core.audit.DuplicateScopeMode
import com.example.core.audit.FolderDiffResult
import com.example.core.audit.ScopedDuplicateMember
import com.example.core.backend.HashUtils
import com.example.core.backend.IoDispatchers
import com.example.core.backend.LocalFileBackend
import com.example.core.backend.NaturalSort
import com.example.core.database.*
import com.example.core.model.*
import com.example.core.prefs.UserPrefs
import com.example.core.rename.BatchRenamer
import com.example.core.resolver.MetadataSampler
import com.example.core.resolver.ScanWorker
import com.example.core.search.SearchResultBundle
import com.example.core.transfer.IncomingTransferPrompt
import com.example.core.transfer.ReverseShareState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.Charset
import java.util.UUID

sealed interface PreviewModalState {
    data class ImagePreview(val node: FileNode) : PreviewModalState
    data class TextPreview(val node: FileNode, val charset: String = "UTF-8") : PreviewModalState
    data class ArchivePreview(
        val node: FileNode,
        val entries: List<ArchiveEntryNode>,
        val charset: String = "UTF-8",
        val isEncrypted: Boolean = false,
        val isSplitArchive: Boolean = false
    ) : PreviewModalState
    data class DetailsAndHash(
        val node: FileNode,
        val hashes: Triple<String, String, String>? = null,
        val computingHash: Boolean = false,
        val folderSizeBytes: Long? = null
    ) : PreviewModalState
}

@Immutable
data class ConflictDialogState(
    val title: String,
    val message: String,
    val onConfirm: (ConflictPolicy) -> Unit
)

@Immutable
data class CategorySummary(
    val category: FileCategory,
    val count: Int,
    val totalBytes: Long
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container: AppContainer = (application as FolioVaultApp).container
    private val db = container.db
    private val prefsRepo = container.prefsRepo
    private val router = container.backendRouter
    private val trashManager = container.trashManager
    private val archiveManager = container.archiveManager
    private val passwordVault = container.passwordVault
    private val thumbnailGenerator = container.thumbnailGenerator
    private val scannerEngine = container.scannerEngine
    private val hotZoneWatcher = container.hotZoneWatcher
    private val auditService = container.auditService
    private val apkInspector = container.apkInspector
    private val searchEngine = container.searchEngine
    private val batchRenamer = container.batchRenamer
    private val organizePlanService = container.organizePlanService
    private val backupService = container.backupService
    private val aiService = AiAssistantService()
    val localSendManager = container.localSendManager
    val taskQueue = container.taskQueue

    private val _requestedAuditTab = MutableStateFlow(0)
    val requestedAuditTab: StateFlow<Int> = _requestedAuditTab.asStateFlow()

    private val _requestedSettingsTab = MutableStateFlow(0)
    val requestedSettingsTab: StateFlow<Int> = _requestedSettingsTab.asStateFlow()

    private val _pendingSearchQuery = MutableStateFlow("")
    val pendingSearchQuery: StateFlow<String> = _pendingSearchQuery.asStateFlow()

    val aiSkills: StateFlow<List<AiSkill>> = prefsRepo.prefsFlow.map { p ->
        val custom = AiAssistantService.deserializeSkills(p.aiSkillsJson)
        if (custom.isEmpty()) AiAssistantService.builtInSkills else custom
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AiAssistantService.builtInSkills)

    private val _aiResponse = MutableStateFlow("")
    val aiResponse: StateFlow<String> = _aiResponse.asStateFlow()

    private val _aiLoading = MutableStateFlow(false)
    val aiLoading: StateFlow<Boolean> = _aiLoading.asStateFlow()

    private val _aiError = MutableStateFlow<String?>(null)
    val aiError: StateFlow<String?> = _aiError.asStateFlow()

    val prefs: StateFlow<UserPrefs> = prefsRepo.prefsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPrefs())

    val activeCollections: StateFlow<List<CollectionEntity>> = db.collectionDao()
        .observeByStatuses(listOf(CollectionStatus.CONFIRMED, CollectionStatus.LOCKED, CollectionStatus.MISSING))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pendingCollections: StateFlow<List<CollectionEntity>> = db.collectionDao()
        .observePending()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pendingCount: StateFlow<Int> = db.collectionDao()
        .observePendingCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val allTags: StateFlow<List<TagEntity>> = db.collectionDao()
        .observeAllTags()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allCollectionTags: StateFlow<List<CollectionTagCrossRef>> = db.collectionDao()
        .observeAllCollectionTags()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pendingIntakes: StateFlow<List<PendingIntakeEntity>> = db.transferDao()
        .observePendingIntakes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pendingIntakeCount: StateFlow<Int> = db.transferDao()
        .observePendingIntakeCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val indexedFileCount: StateFlow<Int> = db.fileIndexDao()
        .observeIndexedCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val trashEntries: StateFlow<List<TrashEntryEntity>> = db.trashDao()
        .observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bookmarks: StateFlow<List<BookmarkEntity>> = db.bookmarkDao()
        .observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val correctionMemories: StateFlow<List<CorrectionMemoryEntity>> = db.collectionDao()
        .observeCorrectionMemories()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val organizePlans: StateFlow<List<OrganizePlanEntity>> = db.organizePlanDao()
        .observePlans()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val unfinishedTransactions: StateFlow<List<TransferTransactionEntity>> = db.transferTxDao()
        .observeUnfinished()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val transferRecords: StateFlow<List<TransferRecordEntity>> = db.transferDao()
        .observeRecords()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val latestSnapshot: StateFlow<StorageSnapshotEntity?> = db.auditDao()
        .observeLatestSnapshot()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val folderStats: StateFlow<List<StorageFolderStatEntity>> = latestSnapshot
        .flatMapLatest { snap ->
            if (snap == null) flowOf(emptyList()) else db.auditDao().observeFolderStats(snap.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val extStats: StateFlow<List<StorageExtStatEntity>> = latestSnapshot
        .flatMapLatest { snap ->
            if (snap == null) flowOf(emptyList()) else db.auditDao().observeExtStats(snap.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _largeThresholdBytes = MutableStateFlow(10L * 1024 * 1024)
    val largeThresholdBytes: StateFlow<Long> = _largeThresholdBytes.asStateFlow()

    val largeItems: StateFlow<List<StorageLargeItemEntity>> = combine(latestSnapshot, _largeThresholdBytes) { snap, min ->
        snap to min
    }.flatMapLatest { (snap, min) ->
        if (snap == null) flowOf(emptyList()) else db.auditDao().observeLargeItems(snap.id, min)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _largeFlatRefreshTick = MutableStateFlow(0)
    val largeFlatItems: StateFlow<List<StorageLargeItemEntity>> = combine(
        latestSnapshot,
        _largeThresholdBytes,
        _largeFlatRefreshTick
    ) { snap, min, _ -> snap to min }.flatMapLatest { (_, min) ->
        flow { emit(auditService.findLargeSingleFiles(min)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val duplicateGroups: StateFlow<List<StorageDuplicateGroupEntity>> = latestSnapshot
        .flatMapLatest { snap ->
            if (snap == null) flowOf(emptyList()) else db.auditDao().observeDuplicateGroups(snap.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val duplicateMembers: StateFlow<List<StorageDuplicateMemberEntity>> = latestSnapshot
        .flatMapLatest { snap ->
            if (snap == null) flowOf(emptyList()) else db.auditDao().observeDuplicateMembers(snap.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _cleanupCandidates = MutableStateFlow<List<CleanupCandidate>>(emptyList())
    val cleanupCandidates: StateFlow<List<CleanupCandidate>> = _cleanupCandidates.asStateFlow()

    private val _apkPackages = MutableStateFlow<List<ApkPackageInfo>>(emptyList())
    val apkPackages: StateFlow<List<ApkPackageInfo>> = _apkPackages.asStateFlow()

    private val _selectedFileCategory = MutableStateFlow(FileCategory.IMAGES)
    val selectedFileCategory: StateFlow<FileCategory> = _selectedFileCategory.asStateFlow()

    private val _categorySortField = MutableStateFlow(SortField.MODIFIED)
    val categorySortField: StateFlow<SortField> = _categorySortField.asStateFlow()

    private val _categorySummaries = MutableStateFlow<List<CategorySummary>>(emptyList())
    val categorySummaries: StateFlow<List<CategorySummary>> = _categorySummaries.asStateFlow()

    val categoryFiles: StateFlow<List<FileIndexEntity>> = combine(_selectedFileCategory, prefs, _categorySortField) { cat, p, sort ->
        Triple(cat, p.showHiddenFiles, sort)
    }.flatMapLatest { (cat, showHidden, sort) ->
        flow {
            val exts = MetadataSampler.extensionsForCategory(cat)
            val rows = withContext(IoDispatchers.scan) {
                val raw = db.fileIndexDao().getFilesByExtensions(exts, showHidden, limit = 300)
                when (sort) {
                    SortField.SIZE -> raw.sortedByDescending { it.size }
                    SortField.NAME -> raw.sortedWith { a, b -> NaturalSort.compareNames(a.name, b.name) }
                    else -> raw.sortedByDescending { it.modified }
                }
            }
            emit(rows)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _scopedDiffResult = MutableStateFlow<FolderDiffResult?>(null)
    val scopedDiffResult: StateFlow<FolderDiffResult?> = _scopedDiffResult.asStateFlow()

    private val _scopedSearching = MutableStateFlow(false)
    val scopedSearching: StateFlow<Boolean> = _scopedSearching.asStateFlow()

    private val _batchRenameNodes = MutableStateFlow<List<FileNode>>(emptyList())
    val batchRenameNodes: StateFlow<List<FileNode>> = _batchRenameNodes.asStateFlow()

    private val _batchRenameCollectionName = MutableStateFlow<String?>(null)
    val batchRenameCollectionName: StateFlow<String?> = _batchRenameCollectionName.asStateFlow()

    private val _renameHistory = MutableStateFlow<List<RenameBatch>>(emptyList())
    val renameHistory: StateFlow<List<RenameBatch>> = _renameHistory.asStateFlow()

    private val scrollPositions = mutableMapOf<String, Pair<Int, Int>>()

    fun saveScrollPosition(tabId: String, path: String, index: Int, offset: Int) {
        scrollPositions["$tabId::$path"] = index to offset
    }

    fun getScrollPosition(tabId: String, path: String): Pair<Int, Int> {
        return scrollPositions["$tabId::$path"] ?: (0 to 0)
    }

    val reverseShareState: StateFlow<ReverseShareState> = localSendManager.reverseShare

    val archivePasswords: StateFlow<List<ArchivePasswordEntry>> = passwordVault.passwords

    val allTransferMessages: StateFlow<List<TransferMessageEntity>> = db.transferDao()
        .observeAllMessages()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _activeChatPeerFingerprint = MutableStateFlow<String?>(null)
    val activeChatPeerFingerprint: StateFlow<String?> = _activeChatPeerFingerprint.asStateFlow()

    val activeChatMessages: StateFlow<List<TransferMessageEntity>> = _activeChatPeerFingerprint
        .flatMapLatest { fp ->
            if (fp == null) flowOf(emptyList()) else db.transferDao().observeMessagesForPeer(fp)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _stagedTransferNodes = MutableStateFlow<List<FileNode>>(emptyList())
    val stagedTransferNodes: StateFlow<List<FileNode>> = _stagedTransferNodes.asStateFlow()

    val renamePresets: StateFlow<List<RenamePreset>> = prefs
        .map { parsePresets(it.renamePresetsJson) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val defaultRootPath: String by lazy {
        val ext = Environment.getExternalStorageDirectory()
        if (ext.exists() && ext.canRead()) ext.absolutePath
        else (application.getExternalFilesDir(null) ?: application.filesDir).absolutePath
    }

    private val _tabs = MutableStateFlow(
        listOf(
            BrowserTabState(
                id = "tab_main",
                title = "主存储",
                currentRef = FileRef(BackendType.LOCAL, defaultRootPath)
            )
        )
    )
    val tabs: StateFlow<List<BrowserTabState>> = _tabs.asStateFlow()

    private val _activeTabIndex = MutableStateFlow(0)
    val activeTabIndex: StateFlow<Int> = _activeTabIndex.asStateFlow()

    private val _dualPaneEnabled = MutableStateFlow(false)
    val dualPaneEnabled: StateFlow<Boolean> = _dualPaneEnabled.asStateFlow()

    private val _secondaryRef = MutableStateFlow(FileRef(BackendType.LOCAL, defaultRootPath))
    val secondaryRef: StateFlow<FileRef> = _secondaryRef.asStateFlow()

    private val _activePane = MutableStateFlow(0)
    val activePane: StateFlow<Int> = _activePane.asStateFlow()

    private val _tabEntries = MutableStateFlow<Map<String, List<FileNode>>>(emptyMap())
    val tabEntries: StateFlow<Map<String, List<FileNode>>> = _tabEntries.asStateFlow()

    private val _clipboard = MutableStateFlow(ClipboardState())
    val clipboard: StateFlow<ClipboardState> = _clipboard.asStateFlow()

    private val _lastRenameBatch = MutableStateFlow<RenameBatch?>(null)
    val lastRenameBatch: StateFlow<RenameBatch?> = _lastRenameBatch.asStateFlow()

    private val _searchResults = MutableStateFlow(SearchResultBundle(emptyList(), emptyList(), 0))
    val searchResults: StateFlow<SearchResultBundle> = _searchResults.asStateFlow()

    private val _previewModal = MutableStateFlow<PreviewModalState?>(null)
    val previewModal: StateFlow<PreviewModalState?> = _previewModal.asStateFlow()

    private val _conflictDialog = MutableStateFlow<ConflictDialogState?>(null)
    val conflictDialog: StateFlow<ConflictDialogState?> = _conflictDialog.asStateFlow()

    private val _snackbar = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val snackbar: SharedFlow<String> = _snackbar.asSharedFlow()

    private val _selectedCollectionId = MutableStateFlow<Long?>(null)
    val selectedCollectionId: StateFlow<Long?> = _selectedCollectionId.asStateFlow()

    val selectedCollection: StateFlow<CollectionEntity?> = _selectedCollectionId
        .flatMapLatest { id -> if (id == null) flowOf(null) else db.collectionDao().observeById(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val selectedCollectionMembers: StateFlow<List<CollectionMemberEntity>> = _selectedCollectionId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else db.collectionDao().observeMembers(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedCollectionEvidences: StateFlow<List<EvidenceEntity>> = _selectedCollectionId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else db.collectionDao().observeEvidences(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedCollectionTags: StateFlow<List<TagEntity>> = _selectedCollectionId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else db.collectionDao().observeTagsForCollection(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val incomingTransferPrompt: StateFlow<IncomingTransferPrompt?> = localSendManager.incomingPrompt

    var isPickerMode: Boolean = false

    init {
        refreshTab("tab_main")
        hotZoneWatcher.start()
        hotZoneWatcher.updateActiveDirectory(defaultRootPath)

        viewModelScope.launch {
            prefs.map { it.showHiddenFiles }.distinctUntilChanged().collect {
                refreshAllTabs()
                refreshCategorySummaries()
            }
        }
        viewModelScope.launch {
            prefs.map { it.trustedPeerFingerprints }.distinctUntilChanged().collect {
                localSendManager.refreshPeerTrustFlags(it)
            }
        }
        viewModelScope.launch {
            hotZoneWatcher.changes.collect {
                refreshAllTabs()
            }
        }
    }

    fun emitMessage(msg: String) {
        _snackbar.tryEmit(msg)
    }

    fun recoverUnfinishedTransactions() {
        viewModelScope.launch {
            val cleaned = router.recoverUnfinishedTransactions()
            if (cleaned > 0) emitMessage("已清理 $cleaned 条未完成传输残留分片")
        }
    }

    suspend fun loadThumbnail(node: FileNode): File? {
        if (node.isDirectory || node.ref.backendType != BackendType.LOCAL) return null
        return thumbnailGenerator.getOrCreateThumbnail(File(node.ref.path))
    }

    fun toggleShowHiddenFiles() {
        viewModelScope.launch {
            val next = !prefs.value.showHiddenFiles
            prefsRepo.setShowHiddenFiles(next)
            emitMessage(if (next) "已开启显示隐藏文件（含 .开头文件）" else "已隐藏点开头文件")
        }
    }

    fun setFoldersFirst(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setFoldersFirst(enabled)
            _tabs.update { list -> list.map { it.copy(foldersFirst = enabled) } }
            refreshAllTabs()
        }
    }

    fun setVerificationLevel(level: VerificationLevel) {
        viewModelScope.launch { prefsRepo.setVerificationLevel(level) }
    }

    fun setThresholds(confirm: Float, pending: Float) {
        viewModelScope.launch { prefsRepo.setThresholds(confirm, pending) }
    }

    fun setDeviceAlias(alias: String) {
        viewModelScope.launch { prefsRepo.setDeviceAlias(alias) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setDynamicColor(enabled) }
    }

    fun setShowCreatedDate(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setShowCreatedDate(enabled) }
    }

    fun setAutoBackgroundScan(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setAutoBackgroundScan(enabled)
            ScanWorker.schedule(getApplication(), enabled)
            emitMessage(if (enabled) "已开启后台电量充沛自动增量扫描" else "已关闭后台自动扫描")
        }
    }

    fun setCollectionsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setCollectionsEnabled(enabled)
            emitMessage(if (enabled) "已开启合集功能" else "已关闭合集功能")
        }
    }

    fun toggleCollectionScanRoot(path: String) {
        viewModelScope.launch {
            val clean = path.trim()
            if (clean.isEmpty()) return@launch
            val current = prefs.value.collectionScanRoots
            val next = if (clean in current) current - clean else current + clean
            prefsRepo.setCollectionScanRoots(next)
        }
    }

    fun addSafTree(uri: Uri) {
        viewModelScope.launch {
            val str = uri.toString()
            prefsRepo.addSafTreeUri(str)
            val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrDefault("SAF 目录")
            val ref = FileRef(BackendType.SAF, "/$docId", str, "saf")
            db.bookmarkDao().upsert(BookmarkEntity(title = "SAF: ${docId.substringAfterLast(':')}", path = str, uri = str, backendType = BackendType.SAF))
            openNewTab(ref, "SAF")
            emitMessage("已授权并挂载 SAF 目录树")
        }
    }

    fun getVolumeInfo(): VolumeInfo = auditService.getPrimaryVolumeInfo()

    // --- Tab & Navigation ---

    fun openNewTab(ref: FileRef = FileRef(BackendType.LOCAL, defaultRootPath), title: String? = null) {
        val id = "tab_${UUID.randomUUID().toString().take(6)}"
        val tabTitle = title ?: ref.path.substringAfterLast('/').ifBlank { "存储" }
        val newTab = BrowserTabState(
            id = id,
            title = tabTitle,
            currentRef = ref,
            foldersFirst = prefs.value.foldersFirst
        )
        _tabs.update { it + newTab }
        _activeTabIndex.value = _tabs.value.lastIndex
        refreshTab(id)
    }

    fun closeTab(index: Int) {
        val current = _tabs.value
        if (current.size <= 1) return
        val removed = current[index]
        _tabs.update { it.filterIndexed { i, _ -> i != index } }
        _tabEntries.update { it - removed.id }
        _activeTabIndex.value = _activeTabIndex.value.coerceAtMost(_tabs.value.lastIndex)
    }

    fun selectTab(index: Int) {
        if (index in _tabs.value.indices) {
            _activeTabIndex.value = index
            val tab = _tabs.value[index]
            if (tab.currentRef.backendType == BackendType.LOCAL) {
                hotZoneWatcher.updateActiveDirectory(tab.currentRef.path)
            }
            refreshTab(tab.id)
        }
    }

    fun toggleDualPane() {
        _dualPaneEnabled.update { !it }
        if (_dualPaneEnabled.value) {
            refreshSecondaryPane()
        }
    }

    fun setActivePane(pane: Int) {
        _activePane.value = pane
    }

    fun navigateTo(ref: FileRef, inSecondary: Boolean = false) {
        if (inSecondary) {
            _secondaryRef.value = ref
            refreshSecondaryPane()
            return
        }
        val idx = _activeTabIndex.value
        val tab = _tabs.value.getOrNull(idx) ?: return
        val updated = tab.copy(
            currentRef = ref,
            title = ref.path.substringAfterLast('/').ifBlank { "主存储" },
            selectedKeys = emptySet(),
            canGoUp = ref.path != "/" && ref.path != defaultRootPath
        )
        _tabs.update { list -> list.mapIndexed { i, t -> if (i == idx) updated else t } }
        if (ref.backendType == BackendType.LOCAL) {
            hotZoneWatcher.updateActiveDirectory(ref.path)
        }
        refreshTab(updated.id)

        if (ref.backendType == BackendType.LOCAL) {
            viewModelScope.launch {
                db.bookmarkDao().upsert(
                    BookmarkEntity(
                        title = ref.path.substringAfterLast('/').ifBlank { "存储" },
                        path = ref.path,
                        backendType = BackendType.LOCAL,
                        isPinned = false,
                        lastVisitedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun navigateUp(inSecondary: Boolean = false): Boolean {
        val current = if (inSecondary) _secondaryRef.value else _tabs.value.getOrNull(_activeTabIndex.value)?.currentRef ?: return false
        if (current.backendType == BackendType.LOCAL) {
            val f = File(current.path)
            val parent = f.parentFile ?: return false
            if (!parent.canRead()) return false
            navigateTo(FileRef(BackendType.LOCAL, parent.absolutePath), inSecondary)
            return true
        }
        return false
    }

    fun refreshAllTabs() {
        _tabs.value.forEach { refreshTab(it.id) }
        if (_dualPaneEnabled.value) refreshSecondaryPane()
    }

    fun refreshTab(tabId: String) {
        val tab = _tabs.value.find { it.id == tabId } ?: return
        viewModelScope.launch {
            val showHidden = prefs.value.showHiddenFiles
            val backend = router.backendFor(tab.currentRef.backendType)
            val nodes = backend.listChildren(tab.currentRef, showHidden).getOrElse {
                emitMessage(it.message ?: "无法读取目录")
                emptyList()
            }
            val enriched = enrichWithCollections(nodes)
            val sorted = NaturalSort.sortNodes(enriched, tab.sortField, tab.sortAscending, tab.foldersFirst)
            _tabEntries.update { it + (tabId to sorted) }
        }
    }

    fun refreshSecondaryPane() {
        viewModelScope.launch {
            val showHidden = prefs.value.showHiddenFiles
            val ref = _secondaryRef.value
            val nodes = router.backendFor(ref.backendType).listChildren(ref, showHidden).getOrDefault(emptyList())
            val enriched = enrichWithCollections(nodes)
            val sorted = NaturalSort.sortNodes(enriched, SortField.NAME, true, prefs.value.foldersFirst)
            _tabEntries.update { it + ("__secondary__" to sorted) }
        }
    }

    private suspend fun enrichWithCollections(nodes: List<FileNode>): List<FileNode> = withContext(IoDispatchers.scan) {
        val cols = db.collectionDao().getAllSync().associateBy { it.sourcePath }
        nodes.map { n ->
            val col = cols[n.ref.path]
            if (col != null) {
                n.copy(collectionId = col.id, collectionName = col.name, collectionStatus = col.status)
            } else n
        }
    }

    fun updateTabSort(field: SortField, ascending: Boolean) {
        val idx = _activeTabIndex.value
        val tab = _tabs.value.getOrNull(idx) ?: return
        _tabs.update { list -> list.mapIndexed { i, t -> if (i == idx) t.copy(sortField = field, sortAscending = ascending) else t } }
        refreshTab(tab.id)
    }

    fun cycleViewMode() {
        val idx = _activeTabIndex.value
        val tab = _tabs.value.getOrNull(idx) ?: return
        val next = when (tab.viewMode) {
            BrowserViewMode.LIST -> BrowserViewMode.COMPACT
            BrowserViewMode.COMPACT -> BrowserViewMode.GRID
            BrowserViewMode.GRID -> BrowserViewMode.LIST
        }
        _tabs.update { list -> list.mapIndexed { i, t -> if (i == idx) t.copy(viewMode = next) else t } }
    }

    // --- Multi-Select & Range Select ---

    fun toggleSelect(nodeKey: String) {
        val idx = _activeTabIndex.value
        val tab = _tabs.value.getOrNull(idx) ?: return
        val next = if (nodeKey in tab.selectedKeys) tab.selectedKeys - nodeKey else tab.selectedKeys + nodeKey
        _tabs.update { list -> list.mapIndexed { i, t -> if (i == idx) t.copy(selectedKeys = next, lastClickedKey = nodeKey) else t } }
    }

    fun selectRangeTo(nodeKey: String) {
        val idx = _activeTabIndex.value
        val tab = _tabs.value.getOrNull(idx) ?: return
        val entries = _tabEntries.value[tab.id].orEmpty()
        val anchorKey = tab.lastClickedKey
        val fromIdx = entries.indexOfFirst { it.ref.path == anchorKey }
        val toIdx = entries.indexOfFirst { it.ref.path == nodeKey }
        if (fromIdx < 0 || toIdx < 0) {
            toggleSelect(nodeKey)
            return
        }
        val range = minOf(fromIdx, toIdx)..maxOf(fromIdx, toIdx)
        val keys = entries.slice(range).map { it.ref.path }.toSet()
        _tabs.update { list -> list.mapIndexed { i, t -> if (i == idx) t.copy(selectedKeys = t.selectedKeys + keys) else t } }
    }

    fun selectAll() {
        val idx = _activeTabIndex.value
        val tab = _tabs.value.getOrNull(idx) ?: return
        val all = _tabEntries.value[tab.id].orEmpty().map { it.ref.path }.toSet()
        _tabs.update { list -> list.mapIndexed { i, t -> if (i == idx) t.copy(selectedKeys = all) else t } }
    }

    fun invertSelection() {
        val idx = _activeTabIndex.value
        val tab = _tabs.value.getOrNull(idx) ?: return
        val all = _tabEntries.value[tab.id].orEmpty().map { it.ref.path }.toSet()
        _tabs.update { list -> list.mapIndexed { i, t -> if (i == idx) t.copy(selectedKeys = all - t.selectedKeys) else t } }
    }

    fun clearSelection() {
        val idx = _activeTabIndex.value
        _tabs.update { list -> list.mapIndexed { i, t -> if (i == idx) t.copy(selectedKeys = emptySet()) else t } }
    }

    fun selectedNodesInActiveTab(): List<FileNode> {
        val tab = _tabs.value.getOrNull(_activeTabIndex.value) ?: return emptyList()
        val entries = _tabEntries.value[tab.id].orEmpty()
        return entries.filter { it.ref.path in tab.selectedKeys }
    }

    // --- On-Demand Folder Size ---

    fun computeFolderSizeOnDemand(node: FileNode) {
        if (!node.isDirectory) return
        val tab = _tabs.value.getOrNull(_activeTabIndex.value) ?: return
        viewModelScope.launch {
            val size = router.backendFor(node.ref.backendType)
                .computeFolderSize(node.ref, prefs.value.showHiddenFiles)
            _tabs.update { list ->
                list.map { t ->
                    if (t.id == tab.id) t.copy(calculatedFolderSizes = t.calculatedFolderSizes + (node.ref.path to size))
                    else t
                }
            }
            emitMessage("${node.name} 大小: ${HashUtils.formatSize(size)}")
        }
    }

    // --- File Operations, Clipboard, Trash, .nomedia, Bookmarks ---

    fun copyToClipboard(nodes: List<FileNode>, isCut: Boolean) {
        if (nodes.isEmpty()) return
        _clipboard.value = ClipboardState(nodes, isCut)
        clearSelection()
        emitMessage("${if (isCut) "已剪切" else "已复制"} ${nodes.size} 项到全局剪贴板")
    }

    fun clearClipboard() {
        _clipboard.value = ClipboardState()
    }

    fun dismissConflictDialog() {
        _conflictDialog.value = null
    }

    fun pasteClipboard(targetParent: FileRef? = null) {
        val clip = _clipboard.value
        if (clip.isEmpty) return
        val dst = targetParent ?: run {
            if (_dualPaneEnabled.value && _activePane.value == 1) _secondaryRef.value
            else _tabs.value.getOrNull(_activeTabIndex.value)?.currentRef
        } ?: return

        _conflictDialog.value = ConflictDialogState(
            title = if (clip.isCut) "移动 ${clip.items.size} 项到此处" else "复制 ${clip.items.size} 项到此处",
            message = "目标: ${dst.path}\n请选择遇到同名文件时的冲突策略（当前校验级别: ${prefs.value.verificationLevel.displayName}）："
        ) { policy ->
            _conflictDialog.value = null
            taskQueue.launchTask(TaskType.FILE_OP, if (clip.isCut) "移动文件" else "复制文件", false) { update ->
                val total = clip.items.size
                clip.items.forEachIndexed { i, item ->
                    update("正在处理 ${item.name}", i, total)
                    router.copyOrMove(item, dst, clip.isCut, policy, prefs.value.verificationLevel).getOrThrow()
                }
                if (clip.isCut) _clipboard.value = ClipboardState()
                refreshAllTabs()
                emitMessage("操作完成")
            }
        }
    }

    fun createNewFolder(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val targetRef = if (_dualPaneEnabled.value && _activePane.value == 1) _secondaryRef.value
        else _tabs.value.getOrNull(_activeTabIndex.value)?.currentRef ?: return
        viewModelScope.launch {
            router.backendFor(targetRef.backendType).createDirectory(targetRef, clean)
                .onSuccess {
                    refreshAllTabs()
                    emitMessage("已创建文件夹 $clean")
                }
                .onFailure { emitMessage(it.message ?: "创建失败") }
        }
    }

    fun toggleNomedia(folder: FileRef) {
        if (folder.backendType != BackendType.LOCAL) {
            emitMessage("仅本地存储目录支持一键管理 .nomedia")
            return
        }
        viewModelScope.launch(IoDispatchers.scan) {
            val f = File(folder.path, ".nomedia")
            if (f.exists()) {
                f.delete()
                emitMessage("已移除 .nomedia（媒体将恢复被系统相册索引）")
            } else {
                f.createNewFile()
                emitMessage("已创建 .nomedia（已屏蔽系统相册扫描，不刷爆图库）")
            }
            refreshAllTabs()
        }
    }

    fun addBookmark(ref: FileRef) {
        viewModelScope.launch {
            db.bookmarkDao().upsert(
                BookmarkEntity(
                    title = ref.path.substringAfterLast('/').ifBlank { "存储" },
                    path = ref.path,
                    uri = ref.uri,
                    backendType = ref.backendType,
                    isPinned = true
                )
            )
            emitMessage("已固定到书签")
        }
    }

    fun removeBookmark(id: Long) {
        viewModelScope.launch { db.bookmarkDao().deleteById(id) }
    }

    fun deleteToTrash(nodes: List<FileNode>) {
        if (nodes.isEmpty()) return
        taskQueue.launchTask(TaskType.FILE_OP, "移入回收站", false) { update ->
            nodes.forEachIndexed { idx, node ->
                update("正在移入 ${node.name}", idx, nodes.size)
                trashManager.moveToTrash(node, node.collectionId).getOrThrow()
            }
            clearSelection()
            refreshAllTabs()
            emitMessage("已将 ${nodes.size} 项移入回收站")
        }
    }

    fun restoreTrash(entry: TrashEntryEntity, policy: ConflictPolicy) {
        viewModelScope.launch {
            trashManager.restore(entry, policy)
                .onSuccess {
                    refreshAllTabs()
                    emitMessage("已恢复 ${entry.displayName}")
                }
                .onFailure { emitMessage(it.message ?: "恢复失败") }
        }
    }

    fun deleteTrashForever(entry: TrashEntryEntity) {
        viewModelScope.launch {
            trashManager.deleteForever(entry)
                .onSuccess { emitMessage("已彻底删除 ${entry.displayName}") }
                .onFailure { emitMessage(it.message ?: "彻底删除失败") }
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            trashManager.emptyTrash()
                .onSuccess { count -> emitMessage("已清空回收站 ($count 项)") }
                .onFailure { emitMessage(it.message ?: "清空回收站失败") }
        }
    }

    // --- Archive, Text Editor & Preview ---

    fun openNodePreview(node: FileNode) {
        if (node.isDirectory) {
            navigateTo(node.ref)
            return
        }
        val lower = node.name.lowercase()
        when {
            MetadataSampler.isImage(lower) -> {
                _previewModal.value = PreviewModalState.ImagePreview(node)
            }
            lower.endsWith(".zip") || lower.endsWith(".cbz") || lower.endsWith(".7z") ||
                lower.endsWith(".tar") || lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> {
                if (node.ref.backendType == BackendType.LOCAL) {
                    viewModelScope.launch {
                        val inspection = archiveManager.inspectArchive(File(node.ref.path), "AUTO").getOrElse {
                            emitMessage("无法读取压缩包目录: ${it.message}")
                            return@launch
                        }
                        _previewModal.value = PreviewModalState.ArchivePreview(
                            node = node,
                            entries = inspection.entries,
                            charset = inspection.detectedCharset,
                            isEncrypted = inspection.isEncrypted,
                            isSplitArchive = inspection.isSplitArchive
                        )
                    }
                } else {
                    _previewModal.value = PreviewModalState.DetailsAndHash(node)
                }
            }
            MetadataSampler.isDoc(lower) || lower.endsWith(".json") || lower.endsWith(".xml") ||
                lower.endsWith(".kt") || lower.endsWith(".txt") || lower.endsWith(".md") ||
                lower.endsWith(".log") || lower.endsWith(".csv") || lower.endsWith(".yaml") || lower.endsWith(".yml") -> {
                if (lower.endsWith(".pdf") || lower.endsWith(".doc") || lower.endsWith(".docx")) {
                    _previewModal.value = PreviewModalState.DetailsAndHash(node)
                } else {
                    _previewModal.value = PreviewModalState.TextPreview(node, "UTF-8")
                }
            }
            else -> {
                _previewModal.value = PreviewModalState.DetailsAndHash(node)
            }
        }
    }

    fun saveSmallTextFile(node: FileNode, newText: String, charsetName: String) {
        if (node.ref.backendType != BackendType.LOCAL) {
            emitMessage("仅本地文本文件支持直接保存编辑")
            return
        }
        viewModelScope.launch(IoDispatchers.heavy) {
            runCatching {
                val target = File(node.ref.path)
                val part = File(target.parentFile, "${target.name}.part")
                val cs = runCatching { Charset.forName(charsetName) }.getOrDefault(Charsets.UTF_8)
                part.writeText(newText, cs)
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                refreshAllTabs()
                emitMessage("已保存文本更改 (${HashUtils.formatSize(target.length())})")
            }.onFailure { emitMessage("保存失败: ${it.message}") }
        }
    }

    fun reloadArchiveCharset(node: FileNode, charset: String) {
        if (node.ref.backendType != BackendType.LOCAL) return
        viewModelScope.launch {
            val inspection = archiveManager.inspectArchive(File(node.ref.path), charset).getOrNull() ?: return@launch
            _previewModal.value = PreviewModalState.ArchivePreview(
                node = node,
                entries = inspection.entries,
                charset = inspection.detectedCharset,
                isEncrypted = inspection.isEncrypted,
                isSplitArchive = inspection.isSplitArchive
            )
        }
    }

    fun extractArchiveSmart(
        node: FileNode,
        charset: String,
        password: String? = null,
        autoRegisterCollection: Boolean = false,
        trashSourceAfter: Boolean = false,
        autoTryVault: Boolean = false,
        savePasswordLabel: String? = null
    ) {
        if (node.ref.backendType != BackendType.LOCAL) return
        val archiveFile = File(node.ref.path)
        val parentDir = archiveFile.parentFile ?: return
        taskQueue.launchTask(TaskType.ARCHIVE, "智能解压 ${node.name}") { update ->
            update("正在校验路径安全与空间...", 0, 1)
            val res = if (autoTryVault && password.isNullOrEmpty()) {
                val candidates = passwordVault.candidatesForAutoTry()
                update("正在依次尝试密码本 (${candidates.size} 条)...", 0, 1)
                val (extractRes, matched) = archiveManager.smartExtractWithCandidates(
                    archiveFile = archiveFile,
                    targetParentDir = parentDir,
                    candidates = candidates,
                    charsetName = charset
                ).getOrElse { err ->
                    if (err is ArchivePasswordRequiredException) {
                        emitMessage(err.message ?: "密码本未命中，请手动输入密码")
                    }
                    throw err
                }
                if (matched != null) {
                    passwordVault.recordSuccess(matched.id)
                    emitMessage("密码本「${matched.label}」自动解锁成功")
                }
                extractRes
            } else {
                val extractRes = archiveManager.smartExtract(archiveFile, parentDir, charset, password = password).getOrElse { err ->
                    if (err is ArchivePasswordRequiredException) {
                        emitMessage(err.message ?: "需要输入正确的解压密码")
                    }
                    throw err
                }
                if (!password.isNullOrEmpty()) {
                    val existing = archivePasswords.value.firstOrNull { it.password == password }
                    if (existing != null) {
                        passwordVault.recordSuccess(existing.id)
                    } else if (savePasswordLabel != null) {
                        passwordVault.addOrUpdate(savePasswordLabel.ifBlank { node.name.substringBeforeLast('.') }, password)
                    }
                }
                extractRes
            }
            if (autoRegisterCollection && res.outputDir.isDirectory) {
                val files = res.outputDir.listFiles()?.filter { it.isFile } ?: emptyList()
                val type = when {
                    files.count { MetadataSampler.isImage(it.name) } >= 3 -> CollectionType.COMIC
                    files.count { MetadataSampler.isAudio(it.name) } >= 2 -> CollectionType.ALBUM
                    files.count { MetadataSampler.isVideo(it.name) } >= 2 -> CollectionType.SERIES
                    else -> CollectionType.ARCHIVE
                }
                val cid = db.collectionDao().upsert(
                    CollectionEntity(
                        name = res.outputDir.name,
                        type = type,
                        sourceType = CollectionSourceType.FOLDER,
                        confidence = 1.0f,
                        status = CollectionStatus.CONFIRMED,
                        backendType = BackendType.LOCAL,
                        sourcePath = res.outputDir.absolutePath,
                        coverPath = files.firstOrNull { MetadataSampler.isImage(it.name) }?.absolutePath,
                        memberCount = files.size,
                        totalSize = files.sumOf { it.length() },
                        sourceLabel = container.collectionResolver.inferSourceLabel(res.outputDir.absolutePath),
                        userModified = true
                    )
                )
                val members = files.mapIndexed { idx, f ->
                    CollectionMemberEntity(
                        collectionId = cid,
                        filePath = f.absolutePath,
                        fileName = f.name,
                        mimeType = LocalFileBackend.guessMime(f.name),
                        size = f.length(),
                        orderIndex = idx
                    )
                }
                db.collectionDao().insertMembers(members)
            }
            if (trashSourceAfter) {
                trashManager.moveToTrash(node, node.collectionId)
            }
            _previewModal.value = null
            refreshAllTabs()
            emitMessage(
                "已解压 ${res.extractedCount} 个文件至 ${res.outputDir.name}" +
                    if (res.wrappedInSubfolder) "（已自动包裹防散落文件夹）" else ""
            )
        }
    }

    fun extractSingleArchiveEntry(
        archiveNode: FileNode,
        entry: ArchiveEntryNode,
        charset: String,
        password: String? = null
    ) {
        if (archiveNode.ref.backendType != BackendType.LOCAL) return
        viewModelScope.launch {
            val app = getApplication<FolioVaultApp>()
            archiveManager.extractSingleEntry(File(archiveNode.ref.path), entry.path, app.cacheDir, charset, password)
                .onSuccess { file ->
                    val tempNode = FileNode(
                        ref = FileRef(BackendType.LOCAL, file.absolutePath),
                        parentPath = file.parentFile?.absolutePath ?: "",
                        name = entry.name,
                        isDirectory = false,
                        size = file.length(),
                        modified = file.lastModified(),
                        mimeType = LocalFileBackend.guessMime(entry.name)
                    )
                    openNodePreview(tempNode)
                }
                .onFailure { emitMessage("按需提取失败: ${it.message}") }
        }
    }

    fun compressNodes(nodes: List<FileNode>, options: ArchivePackOptions, savePasswordLabel: String? = null) {
        val localFiles = nodes.filter { it.ref.backendType == BackendType.LOCAL }.map { File(it.ref.path) }
        if (localFiles.isEmpty()) {
            emitMessage("请选中本地文件进行打包")
            return
        }
        val parent = localFiles.first().parentFile ?: return
        val ext = options.format.ext
        val base = options.archiveName.trim().ifBlank { "archive_${System.currentTimeMillis() % 10000}" }
        val cleanName = if (base.lowercase().endsWith(".$ext")) base else "$base.$ext"
        val outFile = File(parent, cleanName)
        taskQueue.launchTask(TaskType.ARCHIVE, "打包生成 $cleanName") { update ->
            update("正在打包 (${options.format.displayName})...", 0, 1)
            archiveManager.createArchive(localFiles, outFile, options).getOrThrow()
            if (!options.password.isNullOrEmpty() && savePasswordLabel != null) {
                passwordVault.addOrUpdate(savePasswordLabel.ifBlank { cleanName.substringBeforeLast('.') }, options.password)
            }
            clearSelection()
            refreshAllTabs()
            emitMessage("已生成压缩包 $cleanName")
        }
    }

    fun addArchivePassword(label: String, password: String) {
        if (password.isEmpty()) {
            emitMessage("密码不能为空")
            return
        }
        viewModelScope.launch {
            passwordVault.addOrUpdate(label, password)
            emitMessage("已安全加密保存至密码本")
        }
    }

    fun updateArchivePasswordLabel(id: String, label: String) {
        viewModelScope.launch { passwordVault.updateLabel(id, label) }
    }

    fun removeArchivePassword(id: String) {
        viewModelScope.launch {
            passwordVault.remove(id)
            emitMessage("已从密码本移除")
        }
    }

    fun openNodeDetails(node: FileNode) {
        val currentTab = _tabs.value.getOrNull(_activeTabIndex.value)
        val cachedSize = currentTab?.calculatedFolderSizes?.get(node.ref.path)
        _previewModal.value = PreviewModalState.DetailsAndHash(
            node = node,
            hashes = null,
            computingHash = false,
            folderSizeBytes = cachedSize
        )
    }

    fun computeFolderSizeForModal(node: FileNode) {
        if (!node.isDirectory) return
        _previewModal.value = PreviewModalState.DetailsAndHash(node, null, computingHash = true, folderSizeBytes = null)
        viewModelScope.launch {
            val size = router.backendFor(node.ref.backendType).computeFolderSize(node.ref, prefs.value.showHiddenFiles)
            val tab = _tabs.value.getOrNull(_activeTabIndex.value)
            if (tab != null) {
                _tabs.update { list ->
                    list.map { t ->
                        if (t.id == tab.id) t.copy(calculatedFolderSizes = t.calculatedFolderSizes + (node.ref.path to size))
                        else t
                    }
                }
            }
            _previewModal.value = PreviewModalState.DetailsAndHash(node, null, computingHash = false, folderSizeBytes = size)
        }
    }

    fun computeNodeHashes(node: FileNode) {
        if (node.isDirectory) {
            openNodeDetails(node)
            return
        }
        if (node.ref.backendType != BackendType.LOCAL) {
            openNodeDetails(node)
            return
        }
        _previewModal.value = PreviewModalState.DetailsAndHash(node, null, computingHash = true)
        viewModelScope.launch(IoDispatchers.heavy) {
            val hashes = HashUtils.fileHashes(File(node.ref.path))
            _previewModal.value = PreviewModalState.DetailsAndHash(node, hashes, computingHash = false)
        }
    }

    fun closePreview() {
        _previewModal.value = null
    }

    fun openExternal(node: FileNode, hostContext: Context? = null) {
        val appCtx = getApplication<FolioVaultApp>()
        val launchCtx = hostContext ?: appCtx
        val isApk = node.name.lowercase().endsWith(".apk")

        if (isApk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!appCtx.packageManager.canRequestPackageInstalls()) {
                emitMessage("请先允许本应用「安装未知应用」权限")
                runCatching {
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${appCtx.packageName}")
                    ).apply {
                        if (launchCtx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    launchCtx.startActivity(permIntent)
                }
                return
            }
        }

        runCatching {
            val uri = if (node.ref.uri != null) {
                Uri.parse(node.ref.uri)
            } else {
                androidx.core.content.FileProvider.getUriForFile(
                    appCtx,
                    "${appCtx.packageName}.fileprovider",
                    File(node.ref.path)
                )
            }
            val mime = if (isApk) "application/vnd.android.package-archive" else node.mimeType
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                clipData = ClipData.newRawUri(node.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (launchCtx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launchCtx.startActivity(intent)
        }.onFailure {
            emitMessage(if (isApk) "无法调起系统安装器: ${it.message}" else "没有可打开此类型文件的系统应用")
        }
    }

    // --- Scanning & Collection Actions ---

    fun startFullScan() {
        taskQueue.launchTask(TaskType.SCAN, "扫描存储并主动识别合集") { update ->
            val roots = buildScanRoots()
            val summary = scannerEngine.scanRoots(roots) { dirs, path ->
                update("已扫描 $dirs 个目录: ${path.substringAfterLast('/')}", dirs, 0)
            }.getOrThrow()
            refreshAllTabs()
            refreshCategorySummaries()
            emitMessage("扫描完成: 索引 ${summary.indexedFiles} 文件，确认 ${summary.confirmedCollections} 个合集，待确认 ${summary.pendingCollections} 个")
        }
    }

    private fun buildScanRoots(): List<File> {
        val customRoots = prefs.value.collectionScanRoots
            .map { File(it) }
            .filter { it.exists() && it.isDirectory && it.canRead() }
        if (customRoots.isNotEmpty()) return customRoots

        return buildFullStorageRoots()
    }

    private fun buildFullStorageRoots(): List<File> {
        val ext = Environment.getExternalStorageDirectory()
        val app = getApplication<FolioVaultApp>()
        return if (ext.exists() && ext.canRead() && !ext.listFiles().isNullOrEmpty()) {
            listOf(ext)
        } else {
            listOfNotNull(app.getExternalFilesDir(null), app.filesDir)
        }
    }

    fun selectCollection(id: Long?) {
        _selectedCollectionId.value = id
    }

    fun confirmCollection(col: CollectionEntity, newType: CollectionType? = null) {
        viewModelScope.launch {
            val targetType = newType ?: col.type
            db.collectionDao().updateTypeAndStatus(col.id, targetType, CollectionStatus.CONFIRMED)
            if (newType != null && newType != col.type) {
                db.collectionDao().upsertCorrectionMemory(
                    CorrectionMemoryEntity(
                        patternType = CorrectionPatternType.EXACT_PATH,
                        pattern = col.sourcePath,
                        action = CorrectionAction.BOOST,
                        correctedType = newType
                    )
                )
            }
            emitMessage("已确认合集: ${col.name} (${targetType.displayName})")
        }
    }

    fun rejectCollection(col: CollectionEntity, suppressGloballyByName: Boolean = false) {
        viewModelScope.launch {
            db.collectionDao().updateStatus(col.id, CollectionStatus.REJECTED)
            db.collectionDao().upsertCorrectionMemory(
                CorrectionMemoryEntity(
                    patternType = if (suppressGloballyByName) CorrectionPatternType.DIR_PATTERN else CorrectionPatternType.EXACT_PATH,
                    pattern = if (suppressGloballyByName) col.name else col.sourcePath,
                    action = CorrectionAction.SUPPRESS
                )
            )
            emitMessage("已否定「${col.name}」并写入负向记忆，后续不再重复打扰")
        }
    }

    fun toggleLockCollection(col: CollectionEntity) {
        viewModelScope.launch {
            val next = if (col.status == CollectionStatus.LOCKED) CollectionStatus.CONFIRMED else CollectionStatus.LOCKED
            db.collectionDao().updateStatus(col.id, next)
            emitMessage(if (next == CollectionStatus.LOCKED) "已锁定合集（防止拆分或重归类）" else "已解除合集锁定")
        }
    }

    fun splitCollection(col: CollectionEntity) {
        viewModelScope.launch {
            db.collectionDao().updateStatus(col.id, CollectionStatus.SPLIT)
            db.fileIndexDao().bindCollectionForFolder(col.sourcePath, null, null)
            _selectedCollectionId.value = null
            emitMessage("已拆分合集「${col.name}」，成员恢复为普通文件")
        }
    }

    fun addTagToCollection(collectionId: Long, tagName: String, dimension: TagDimension) {
        val clean = tagName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val existing = db.collectionDao().getTag(clean, dimension)
            val tagId = existing?.id ?: db.collectionDao().insertTag(TagEntity(name = clean, dimension = dimension))
            db.collectionDao().insertCollectionTag(CollectionTagCrossRef(collectionId, tagId))
            emitMessage("已添加标签: $clean")
        }
    }

    fun removeTagFromCollection(collectionId: Long, tagId: Long) {
        viewModelScope.launch {
            db.collectionDao().removeCollectionTag(collectionId, tagId)
        }
    }

    fun mergeCollections(sourceCol: CollectionEntity, targetCol: CollectionEntity) {
        if (sourceCol.id == targetCol.id) return
        viewModelScope.launch(IoDispatchers.scan) {
            val srcMembers = db.collectionDao().getMembersSync(sourceCol.id)
            val dstMembers = db.collectionDao().getMembersSync(targetCol.id)
            val startOrder = dstMembers.size
            val moved = srcMembers.mapIndexed { idx, m ->
                m.copy(id = 0L, collectionId = targetCol.id, orderIndex = startOrder + idx)
            }
            if (moved.isNotEmpty()) db.collectionDao().insertMembers(moved)
            val allTagsForSrc = db.collectionDao().getAllCollectionTagsSync().filter { it.collectionId == sourceCol.id }
            allTagsForSrc.forEach { ct ->
                db.collectionDao().insertCollectionTag(CollectionTagCrossRef(targetCol.id, ct.tagId))
            }
            val newCount = targetCol.memberCount + sourceCol.memberCount
            val newSize = targetCol.totalSize + sourceCol.totalSize
            db.collectionDao().updateCounts(targetCol.id, newCount, newSize)
            db.collectionDao().deleteById(sourceCol.id)
            _selectedCollectionId.value = targetCol.id
            emitMessage("已将「${sourceCol.name}」合并入「${targetCol.name}」")
        }
    }

    fun reconnectMissingCollection(col: CollectionEntity, newPath: String) {
        val dir = File(newPath.trim())
        if (!dir.exists()) {
            emitMessage("目标路径不存在，无法重连")
            return
        }
        viewModelScope.launch(IoDispatchers.scan) {
            db.collectionDao().updateNameAndPath(col.id, dir.name, dir.absolutePath)
            db.collectionDao().updateStatus(col.id, CollectionStatus.CONFIRMED)
            if (dir.isDirectory) {
                val files = dir.listFiles()?.filter { it.isFile } ?: emptyList()
                db.collectionDao().deleteMembersForCollection(col.id)
                db.collectionDao().insertMembers(
                    files.mapIndexed { i, f ->
                        CollectionMemberEntity(
                            collectionId = col.id,
                            filePath = f.absolutePath,
                            fileName = f.name,
                            mimeType = LocalFileBackend.guessMime(f.name),
                            size = f.length(),
                            orderIndex = i
                        )
                    }
                )
                db.collectionDao().updateCounts(col.id, files.size, files.sumOf { it.length() })
            }
            emitMessage("已重连失联合集至 ${dir.absolutePath}")
        }
    }

    fun deleteCorrectionMemory(id: Long) {
        viewModelScope.launch { db.collectionDao().deleteCorrectionMemory(id) }
    }

    fun markCollectionFromFolder(node: FileNode, type: CollectionType) {
        viewModelScope.launch {
            val dir = File(node.ref.path)
            val files = dir.listFiles()?.filter { it.isFile } ?: emptyList()
            val id = db.collectionDao().upsert(
                CollectionEntity(
                    name = node.name,
                    type = type,
                    sourceType = if (node.isDirectory) CollectionSourceType.FOLDER else CollectionSourceType.ARCHIVE,
                    confidence = 1.0f,
                    status = CollectionStatus.LOCKED,
                    backendType = node.ref.backendType,
                    sourcePath = node.ref.path,
                    sourceUri = node.ref.uri,
                    coverPath = files.firstOrNull { MetadataSampler.isImage(it.name) }?.absolutePath,
                    memberCount = files.size.coerceAtLeast(1),
                    totalSize = if (node.isDirectory) files.sumOf { it.length() } else node.size,
                    sourceLabel = container.collectionResolver.inferSourceLabel(node.ref.path),
                    userModified = true
                )
            )
            refreshAllTabs()
            emitMessage("已将「${node.name}」设为锁定合集 (${type.displayName})")
            _selectedCollectionId.value = id
        }
    }

    // --- Audit, Duplicates, OrganizePlan & APK Inspector ---

    fun selectFileCategory(category: FileCategory) {
        _selectedFileCategory.value = category
    }

    fun setCategorySortField(field: SortField) {
        _categorySortField.value = field
    }

    fun runScopedDuplicateSearch(
        mode: DuplicateScopeMode,
        folderA: String,
        folderB: String,
        recursive: Boolean,
        minSizeBytes: Long,
        category: FileCategory?,
        matchByNameAndSizeOnly: Boolean
    ) {
        _scopedSearching.value = true
        viewModelScope.launch {
            auditService.findDuplicatesInScope(
                mode = mode,
                folderA = folderA,
                folderB = folderB,
                recursive = recursive,
                minSizeBytes = minSizeBytes,
                category = category,
                matchByNameAndSizeOnly = matchByNameAndSizeOnly
            ).onSuccess { res ->
                _scopedDiffResult.value = res
                emitMessage("查找完成：发现 ${res.duplicateGroups.size} 组相同文件")
            }.onFailure {
                emitMessage("查找失败: ${it.message}")
            }
            _scopedSearching.value = false
        }
    }

    fun deleteScopedDuplicateMembers(members: List<ScopedDuplicateMember>) {
        if (members.isEmpty()) return
        taskQueue.launchTask(TaskType.FILE_OP, "清理相同文件") { update ->
            members.forEachIndexed { idx, m ->
                update("移入回收站: ${m.fileName}", idx, members.size)
                val f = File(m.filePath)
                if (f.exists()) {
                    trashManager.moveToTrash(
                        FileNode(
                            ref = FileRef(BackendType.LOCAL, f.absolutePath),
                            parentPath = f.parentFile?.absolutePath ?: "",
                            name = f.name,
                            isDirectory = false,
                            size = f.length(),
                            modified = f.lastModified(),
                            mimeType = LocalFileBackend.guessMime(f.name)
                        ),
                        m.collectionId
                    )
                }
            }
            emitMessage("已将 ${members.size} 个文件移入回收站")
            refreshAllTabs()
        }
    }

    fun refreshCategorySummaries() {
        viewModelScope.launch(IoDispatchers.scan) {
            val showHidden = prefs.value.showHiddenFiles
            val dao = db.fileIndexDao()
            val list = FileCategory.entries.map { cat ->
                val exts = MetadataSampler.extensionsForCategory(cat)
                CategorySummary(
                    category = cat,
                    count = dao.countFilesByExtensions(exts, showHidden),
                    totalBytes = dao.sumSizeByExtensions(exts, showHidden)
                )
            }
            _categorySummaries.value = list
        }
    }

    fun openFileIndexNode(entity: FileIndexEntity) {
        openNodePreview(
            FileNode(
                ref = FileRef(entity.backendType, entity.path, entity.uri, entity.volumeId),
                parentPath = entity.parentPath,
                name = entity.name,
                isDirectory = entity.isDirectory,
                size = entity.size,
                modified = entity.modified,
                mimeType = entity.mimeType,
                isHidden = entity.isHidden,
                collectionId = entity.collectionId,
                collectionName = entity.collectionName
            )
        )
    }

    fun setLargeThreshold(bytes: Long) {
        _largeThresholdBytes.value = bytes
    }

    fun openLargeItem(item: StorageLargeItemEntity) {
        if (item.collectionId != null && item.fileIndexId == null) {
            selectCollection(item.collectionId)
            return
        }
        val f = File(item.path)
        if (!f.exists()) {
            emitMessage("文件已不存在，请重新执行分析")
            return
        }
        openNodePreview(
            FileNode(
                ref = FileRef(BackendType.LOCAL, f.absolutePath),
                parentPath = f.parentFile?.absolutePath ?: "",
                name = f.name,
                isDirectory = f.isDirectory,
                size = if (f.isFile) f.length() else item.sizeBytes,
                modified = f.lastModified(),
                mimeType = if (f.isDirectory) "vnd.android.document/directory" else LocalFileBackend.guessMime(f.name),
                collectionId = item.collectionId
            )
        )
    }

    fun runAuditScan() {
        taskQueue.launchTask(TaskType.AUDIT, "执行空间分析与三阶段查重") { update ->
            if (db.fileIndexDao().getAllFilesSync().isEmpty()) {
                update("首次运行，正在建立文件索引...", 0, 4)
                val roots = buildFullStorageRoots()
                scannerEngine.scanRoots(roots) { dirs, path ->
                    update("建立索引: 已扫 $dirs 个目录 · ${path.substringAfterLast('/')}", 0, 4)
                }
            }
            update("正在统计卷容量与物理/逻辑占用...", 1, 4)
            auditService.runFullAudit().getOrThrow()
            _largeFlatRefreshTick.value += 1
            update("正在扫描空文件与残留...", 2, 4)
            _cleanupCandidates.value = auditService.findCleanupCandidates()
            update("正在检查安装包与签名指纹...", 3, 4)
            _apkPackages.value = apkInspector.scanApks()
            refreshCategorySummaries()
            update("空间分析完成", 4, 4)
            emitMessage("空间分析与类型统计更新完成")
        }
    }

    fun scanApksOnly() {
        viewModelScope.launch {
            _apkPackages.value = apkInspector.scanApks()
            val localCount = _apkPackages.value.count { !it.isInstalledApp }
            val cleanable = _apkPackages.value.count { it.isSafeToClean }
            emitMessage("发现 $localCount 个本地安装包（可清理 $cleanable 个）")
        }
    }

    fun deleteLargeItems(items: List<StorageLargeItemEntity>) {
        if (items.isEmpty()) return
        taskQueue.launchTask(TaskType.FILE_OP, "清理大文件") { update ->
            var ok = 0
            var fail = 0
            items.forEachIndexed { idx, item ->
                update("移入回收站: ${item.displayName}", idx, items.size)
                val f = File(item.path)
                if (!f.exists()) {
                    fail++
                    return@forEachIndexed
                }
                val isDir = f.isDirectory
                val node = FileNode(
                    ref = FileRef(BackendType.LOCAL, f.absolutePath),
                    parentPath = f.parentFile?.absolutePath ?: "",
                    name = f.name,
                    isDirectory = isDir,
                    size = if (isDir) item.sizeBytes else f.length(),
                    modified = f.lastModified(),
                    mimeType = if (isDir) "vnd.android.document/directory" else LocalFileBackend.guessMime(f.name),
                    collectionId = item.collectionId
                )
                val res = trashManager.moveToTrash(node, item.collectionId)
                if (res.isSuccess) {
                    if (item.collectionId != null && item.fileIndexId == null) {
                        db.collectionDao().updateStatus(item.collectionId, CollectionStatus.MISSING)
                    }
                    ok++
                } else {
                    fail++
                }
            }
            auditService.runFullAudit()
            _largeFlatRefreshTick.value += 1
            _cleanupCandidates.value = auditService.findCleanupCandidates()
            refreshCategorySummaries()
            refreshAllTabs()
            if (fail == 0) emitMessage("已移入回收站 $ok 项")
            else emitMessage("已移入回收站 $ok 项，失败或不存在 $fail 项")
        }
    }

    fun deleteLocalApks(apks: List<ApkPackageInfo>) {
        val locals = apks.filter { !it.isInstalledApp }
        if (locals.isEmpty()) return
        taskQueue.launchTask(TaskType.FILE_OP, "清理本地安装包") { update ->
            var ok = 0
            var fail = 0
            locals.forEachIndexed { idx, apk ->
                update("移入回收站: ${apk.name}", idx, locals.size)
                val f = File(apk.filePath)
                if (!f.exists()) {
                    fail++
                    return@forEachIndexed
                }
                val node = FileNode(
                    ref = FileRef(BackendType.LOCAL, f.absolutePath),
                    parentPath = f.parentFile?.absolutePath ?: "",
                    name = f.name,
                    isDirectory = false,
                    size = f.length(),
                    modified = f.lastModified(),
                    mimeType = "application/vnd.android.package-archive"
                )
                val res = trashManager.moveToTrash(node, null)
                if (res.isSuccess) ok++ else fail++
            }
            _apkPackages.value = apkInspector.scanApks()
            _largeFlatRefreshTick.value += 1
            _cleanupCandidates.value = auditService.findCleanupCandidates()
            refreshCategorySummaries()
            refreshAllTabs()
            if (fail == 0) emitMessage("已将 $ok 个安装包移入回收站")
            else emitMessage("已移入回收站 $ok 个，失败或不存在 $fail 个")
        }
    }

    fun backupApk(info: ApkPackageInfo) {
        viewModelScope.launch {
            apkInspector.backupApk(info)
                .onSuccess { emitMessage("已导出 APK 备份: ${it.absolutePath}") }
                .onFailure { emitMessage("APK 备份失败: ${it.message}") }
        }
    }

    fun deleteDuplicateFiles(members: List<StorageDuplicateMemberEntity>) {
        if (members.isEmpty()) return
        taskQueue.launchTask(TaskType.FILE_OP, "安全清理重复文件") { update ->
            var ok = 0
            var fail = 0
            members.forEachIndexed { idx, m ->
                update("移入回收站: ${m.fileName}", idx, members.size)
                val f = File(m.filePath)
                if (!f.exists()) {
                    fail++
                    return@forEachIndexed
                }
                val node = FileNode(
                    ref = FileRef(BackendType.LOCAL, f.absolutePath),
                    parentPath = f.parentFile?.absolutePath ?: "",
                    name = f.name,
                    isDirectory = false,
                    size = f.length(),
                    modified = f.lastModified(),
                    mimeType = LocalFileBackend.guessMime(f.name)
                )
                if (trashManager.moveToTrash(node, m.collectionId).isSuccess) ok++ else fail++
            }
            auditService.runFullAudit()
            _largeFlatRefreshTick.value += 1
            refreshCategorySummaries()
            refreshAllTabs()
            if (fail == 0) emitMessage("已安全移入回收站 $ok 个重复文件")
            else emitMessage("已移入回收站 $ok 个，失败 $fail 个")
        }
    }

    fun cleanJunkCandidates(items: List<CleanupCandidate>) {
        if (items.isEmpty()) return
        taskQueue.launchTask(TaskType.FILE_OP, "清理空文件与残留") { update ->
            var ok = 0
            var fail = 0
            items.forEachIndexed { idx, item ->
                update("移入回收站: ${item.name}", idx, items.size)
                val f = File(item.path)
                if (!f.exists()) {
                    fail++
                    return@forEachIndexed
                }
                val node = FileNode(
                    ref = FileRef(BackendType.LOCAL, f.absolutePath),
                    parentPath = f.parentFile?.absolutePath ?: "",
                    name = f.name,
                    isDirectory = item.isDirectory,
                    size = item.size,
                    modified = f.lastModified(),
                    mimeType = if (item.isDirectory) "vnd.android.document/directory" else LocalFileBackend.guessMime(f.name)
                )
                if (trashManager.moveToTrash(node, null).isSuccess) ok++ else fail++
            }
            _cleanupCandidates.value = auditService.findCleanupCandidates()
            _largeFlatRefreshTick.value += 1
            refreshCategorySummaries()
            refreshAllTabs()
            if (fail == 0) emitMessage("已清理 $ok 项至回收站")
            else emitMessage("已清理 $ok 项，失败或不存在 $fail 项")
        }
    }

    fun stageCleanupPlan(items: List<CleanupCandidate>) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            organizePlanService.createCleanupPlan("残留清理计划 (${items.size}项)", items)
            emitMessage("已保存整理计划草稿，可在「设置/任务/计划」中执行或回滚")
        }
    }

    fun stageDuplicateCleanPlan(members: List<StorageDuplicateMemberEntity>) {
        if (members.isEmpty()) return
        viewModelScope.launch {
            organizePlanService.createDuplicateCleanPlan("重复文件去重计划 (${members.size}项)", members)
            emitMessage("已加入整理计划草稿")
        }
    }

    fun applyOrganizePlan(planId: Long) {
        taskQueue.launchTask(TaskType.FILE_OP, "执行整理计划 #$planId") { update ->
            update("正在按事务执行动作...", 0, 1)
            val count = organizePlanService.applyPlan(planId).getOrThrow()
            refreshAllTabs()
            emitMessage("整理计划已应用 ($count 项动作)")
        }
    }

    fun rollbackOrganizePlan(planId: Long) {
        taskQueue.launchTask(TaskType.FILE_OP, "回滚整理计划 #$planId") { update ->
            update("正在还原已执行动作...", 0, 1)
            val count = organizePlanService.rollbackPlan(planId).getOrThrow()
            refreshAllTabs()
            emitMessage("已回滚 $count 项动作")
        }
    }

    fun deleteOrganizePlan(planId: Long) {
        viewModelScope.launch { organizePlanService.deletePlan(planId) }
    }

    // --- Search ---

    fun runSearch(query: String) {
        viewModelScope.launch {
            _searchResults.value = searchEngine.search(query, prefs.value.showHiddenFiles)
        }
    }

    // --- Standalone Batch Renamer & Presets ---

    fun prepareBatchRename(nodes: List<FileNode>, collectionName: String? = null) {
        _batchRenameNodes.value = nodes
        _batchRenameCollectionName.value = collectionName
    }

    fun loadFolderIntoBatchRename(
        path: String,
        recursive: Boolean,
        includeFolders: Boolean,
        extFilter: String
    ) {
        val dir = File(path.trim())
        if (!dir.exists() || !dir.isDirectory) {
            emitMessage("目录不存在: $path")
            return
        }
        val allowed = extFilter.split(',', ' ', ';')
            .map { it.trim().trimStart('.').lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        viewModelScope.launch(IoDispatchers.scan) {
            val files = if (recursive) {
                dir.walkTopDown()
                    .onEnter { it.name != ".mng_trash" && it.name != ".mng_trash_fallback" }
                    .filter { it != dir }
                    .filter { includeFolders || it.isFile }
                    .filter { it.isDirectory || allowed.isEmpty() || it.extension.lowercase() in allowed }
                    .take(500)
                    .toList()
            } else {
                dir.listFiles().orEmpty()
                    .filter { includeFolders || it.isFile }
                    .filter { it.isDirectory || allowed.isEmpty() || it.extension.lowercase() in allowed }
                    .sortedWith { a, b -> NaturalSort.compareNames(a.name, b.name) }
            }
            _batchRenameNodes.value = files.map { f ->
                FileNode(
                    ref = FileRef(BackendType.LOCAL, f.absolutePath),
                    parentPath = f.parentFile?.absolutePath ?: dir.absolutePath,
                    name = f.name,
                    isDirectory = f.isDirectory,
                    size = if (f.isDirectory) 0L else f.length(),
                    modified = f.lastModified(),
                    mimeType = if (f.isDirectory) "vnd.android.document/directory" else LocalFileBackend.guessMime(f.name)
                )
            }
            _batchRenameCollectionName.value = null
            emitMessage("已载入 ${files.size} 项到批量更名")
        }
    }

    suspend fun preloadBatchRenameMeta(nodes: List<FileNode>, needMd5: Boolean = false, needMagicExt: Boolean = false) {
        batchRenamer.preloadMeta(nodes, needMd5, needMagicExt)
    }

    fun previewBatchRename(
        nodes: List<FileNode>,
        rules: List<RenameRule>,
        collectionName: String? = null,
        sortBy: RenameSortBy = RenameSortBy.ORIGINAL
    ): List<RenamePreviewItem> {
        return batchRenamer.buildPreview(nodes, rules, collectionName, sortBy)
    }

    fun executeBatchRename(preview: List<RenamePreviewItem>) {
        taskQueue.launchTask(TaskType.RENAME, "执行批量更名") { update ->
            update("正在执行原子重命名...", 0, preview.size)
            val batch = batchRenamer.execute(preview).getOrThrow()
            _lastRenameBatch.value = batch
            _renameHistory.update { listOf(batch) + it.take(19) }
            // Update active workspace node paths so preview stays fresh after rename
            val mappingByOrig = batch.mappings.associateBy { it.originalPath }
            _batchRenameNodes.update { list ->
                list.map { n ->
                    val hit = mappingByOrig[n.ref.path]
                    if (hit != null) {
                        val newName = hit.newPath.substringAfterLast('/')
                        n.copy(ref = n.ref.copy(path = hit.newPath, uri = hit.newUri ?: n.ref.uri), name = newName)
                    } else n
                }
            }
            refreshAllTabs()
            emitMessage("已完成 ${batch.mappings.size} 项更名（支持多步撤销）")
        }
    }

    fun undoLastRename() {
        val batch = _renameHistory.value.firstOrNull() ?: _lastRenameBatch.value ?: return
        viewModelScope.launch {
            batchRenamer.undo(batch)
                .onSuccess {
                    _renameHistory.update { it.drop(1) }
                    _lastRenameBatch.value = _renameHistory.value.firstOrNull()
                    refreshAllTabs()
                    emitMessage("已撤销上次批量更名")
                }
                .onFailure { emitMessage("撤销失败: ${it.message}") }
        }
    }

    fun applyBatchTimestamp(nodes: List<FileNode>, dateTimeText: String?, syncFromExif: Boolean) {
        viewModelScope.launch {
            val epochMs = if (!syncFromExif && !dateTimeText.isNullOrBlank()) {
                runCatching {
                    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).parse(dateTimeText.trim())?.time
                }.getOrNull()
            } else null
            if (!syncFromExif && epochMs == null) {
                emitMessage("时间格式错误，请使用 yyyy-MM-dd HH:mm")
                return@launch
            }
            batchRenamer.applyBatchTimestamp(nodes, epochMs, syncFromExif)
                .onSuccess { count ->
                    refreshAllTabs()
                    emitMessage("已更新 $count 项文件的修改时间")
                }
                .onFailure { emitMessage("修改时间失败: ${it.message}") }
        }
    }

    fun exportRenamePreviewLog(preview: List<RenamePreviewItem>) {
        viewModelScope.launch(IoDispatchers.heavy) {
            runCatching {
                val app = getApplication<FolioVaultApp>()
                val outDir = File(app.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: app.filesDir, "RenameLogs").apply { mkdirs() }
                val out = File(outDir, "rename_log_${System.currentTimeMillis()}.txt")
                val lines = preview.joinToString("\n") { "${it.originalName}  -->  ${it.targetName}" }
                out.writeText(lines, Charsets.UTF_8)
                out
            }.onSuccess { emitMessage("已导出映射日志: ${it.name}") }
                .onFailure { emitMessage("导出失败: ${it.message}") }
        }
    }

    fun saveRenamePreset(name: String, rules: List<RenameRule>) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val existing = renamePresets.value.filterNot { it.name == clean }
            val updated = existing + RenamePreset(clean, BatchRenamer.serializeRules(rules))
            prefsRepo.setRenamePresetsJson(encodePresets(updated))
            emitMessage("已保存更名预设「$clean」")
        }
    }

    fun deleteRenamePreset(name: String) {
        viewModelScope.launch {
            val updated = renamePresets.value.filterNot { it.name == name }
            prefsRepo.setRenamePresetsJson(encodePresets(updated))
        }
    }

    // --- LocalSend, Peer Trust, Reverse Browser Share & PendingIntake ---

    fun selectChatPeer(fingerprint: String?) {
        _activeChatPeerFingerprint.value = fingerprint
    }

    fun stageNodesForLocalSend(nodes: List<FileNode>) {
        _stagedTransferNodes.value = nodes
        if (nodes.isNotEmpty()) {
            emitMessage("已暂存 ${nodes.size} 项，请在传输会话中选择设备发送")
        }
    }

    fun clearStagedTransferNodes() {
        _stagedTransferNodes.value = emptyList()
    }

    fun sendChatText(peer: LocalSendPeer, text: String, kind: ChatMessageKind = ChatMessageKind.TEXT) {
        viewModelScope.launch {
            localSendManager.sendTextMessage(peer, text, kind)
                .onFailure { emitMessage(it.message ?: "发送消息失败") }
        }
    }

    fun respondIncomingTransfer(decision: IncomingTransferDecision?) {
        localSendManager.respondIncomingPrompt(decision)
    }

    fun toggleLocalSendDiscovery() {
        if (localSendManager.isDiscovering.value) {
            localSendManager.stopDiscoveryAndServer()
        } else {
            localSendManager.startDiscoveryAndServer(prefs.value.deviceAlias)
        }
    }

    fun togglePeerTrust(fingerprint: String) {
        viewModelScope.launch {
            prefsRepo.toggleTrustedPeer(fingerprint)
        }
    }

    fun startReverseShareCollection(col: CollectionEntity) {
        val dir = File(col.sourcePath)
        val files = if (dir.isDirectory) dir.walkTopDown().filter { it.isFile }.toList() else listOf(dir)
        localSendManager.startReverseBrowserShare(col.name, files, prefs.value.deviceAlias)
            .onSuccess { emitMessage("已开启浏览器共享（10分钟后自动关闭）") }
            .onFailure { emitMessage(it.message ?: "无法开启浏览器共享") }
    }

    fun stopReverseShare() {
        localSendManager.stopReverseBrowserShare()
        emitMessage("已停止局域网浏览器共享")
    }

    fun probeSubnetHttp() {
        taskQueue.launchTask(TaskType.TRANSFER, "HTTP 局域网探测") { update ->
            update("正在扫描同网段设备...", 0, 1)
            val count = localSendManager.scanSubnetFallback()
            emitMessage("HTTP 探测发现 $count 台设备")
        }
    }

    fun addManualPeer(ip: String, port: Int) {
        viewModelScope.launch {
            localSendManager.probeManualIp(ip, port)
                .onSuccess { emitMessage("已添加设备: ${it.alias} (${it.ip})") }
                .onFailure { emitMessage(it.message ?: "连接失败") }
        }
    }

    fun sendCollectionToPeer(peer: LocalSendPeer, col: CollectionEntity, packAsZip: Boolean) {
        val dir = File(col.sourcePath)
        val files = if (dir.isDirectory) dir.walkTopDown().filter { it.isFile }.toList() else listOf(dir)
        taskQueue.launchTask(TaskType.TRANSFER, "发送合集 ${col.name} -> ${peer.alias}") { update ->
            localSendManager.sendFiles(peer, files, packAsZipForStandardPeer = packAsZip, collectionTitle = col.name) { d, p, t ->
                update(d, p, t)
            }.getOrThrow()
            emitMessage("已发送合集「${col.name}」")
        }
    }

    fun sendNodesToPeer(peer: LocalSendPeer, nodes: List<FileNode>, packAsZip: Boolean) {
        val files = nodes.flatMap { n ->
            val f = File(n.ref.path)
            if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)
        }
        taskQueue.launchTask(TaskType.TRANSFER, "发送到 ${peer.alias}") { update ->
            localSendManager.sendFiles(peer, files, packAsZipForStandardPeer = packAsZip) { d, p, t ->
                update(d, p, t)
            }.getOrThrow()
            emitMessage("传输已完成")
        }
    }

    fun resolvePendingIntakeAsCollection(intake: PendingIntakeEntity, name: String, type: CollectionType) {
        viewModelScope.launch {
            val filesArr = JSONArray(intake.filesJson)
            val files = (0 until filesArr.length()).map { File(filesArr.getString(it)) }.filter { it.exists() }
            val colId = db.collectionDao().upsert(
                CollectionEntity(
                    name = name.ifBlank { "接收合集_${intake.id}" },
                    type = type,
                    sourceType = CollectionSourceType.FOLDER,
                    confidence = 1.0f,
                    status = CollectionStatus.CONFIRMED,
                    backendType = BackendType.LOCAL,
                    sourcePath = intake.targetDirPath,
                    coverPath = files.firstOrNull { MetadataSampler.isImage(it.name) }?.absolutePath,
                    memberCount = files.size,
                    totalSize = files.sumOf { it.length() },
                    sourceLabel = intake.sourceLabel,
                    userModified = true
                )
            )
            val members = files.mapIndexed { idx, f ->
                CollectionMemberEntity(
                    collectionId = colId,
                    filePath = f.absolutePath,
                    fileName = f.name,
                    mimeType = LocalFileBackend.guessMime(f.name),
                    size = f.length(),
                    orderIndex = idx
                )
            }
            db.collectionDao().insertMembers(members)
            db.transferDao().updatePendingIntakeStatus(intake.id, PendingIntakeStatus.NEW_COLLECTION)
            emitMessage("已创建合集「$name」")
        }
    }

    fun resolvePendingIntakeAsFiles(intake: PendingIntakeEntity) {
        viewModelScope.launch {
            db.transferDao().updatePendingIntakeStatus(intake.id, PendingIntakeStatus.SAVED_AS_FILES)
            emitMessage("已存为普通文件 (${intake.targetDirPath})")
        }
    }

    fun discardPendingIntake(intake: PendingIntakeEntity) {
        viewModelScope.launch(IoDispatchers.heavy) {
            File(intake.targetDirPath).deleteRecursively()
            db.transferDao().updatePendingIntakeStatus(intake.id, PendingIntakeStatus.DISCARDED)
            emitMessage("已丢弃待归档批次")
        }
    }

    fun handleIncomingSharedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val app = getApplication<FolioVaultApp>()
        viewModelScope.launch(IoDispatchers.heavy) {
            val dir = File(
                app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: app.filesDir,
                "ShareIntake/${System.currentTimeMillis()}"
            ).apply { mkdirs() }
            val saved = mutableListOf<File>()
            uris.forEachIndexed { idx, uri ->
                val out = File(dir, "shared_${idx + 1}")
                runCatching {
                    app.contentResolver.openInputStream(uri)?.use { ins ->
                        out.outputStream().use { fos -> ins.copyTo(fos) }
                    }
                    if (out.exists()) saved.add(out)
                }
            }
            if (saved.isNotEmpty()) {
                val arr = JSONArray().apply { saved.forEach { put(it.absolutePath) } }
                db.transferDao().insertPendingIntake(
                    PendingIntakeEntity(
                        sourceLabel = "系统分享接收",
                        targetDirPath = dir.absolutePath,
                        filesJson = arr.toString(),
                        fileCount = saved.size,
                        totalBytes = saved.sumOf { it.length() },
                        suggestedCollectionType = CollectionType.PROJECT,
                        suggestedEvidence = "从其他应用分享接收 ${saved.size} 个文件",
                        confidence = 0.70f
                    )
                )
                emitMessage("已接收 ${saved.size} 个分享文件至「待归档」")
            }
        }
    }

    // --- Backup, Export, Cache ---

    fun exportDirectoryManifest(asCsv: Boolean) {
        val tab = _tabs.value.getOrNull(_activeTabIndex.value) ?: return
        val entries = _tabEntries.value[tab.id].orEmpty()
        viewModelScope.launch {
            backupService.exportDirectoryManifest(File(tab.currentRef.path), entries, asCsv)
                .onSuccess { emitMessage("已导出清单至: ${it.name}") }
                .onFailure { emitMessage("导出失败: ${it.message}") }
        }
    }

    fun exportBackupJson() {
        viewModelScope.launch {
            backupService.exportBackupJson()
                .onSuccess { emitMessage("已导出配置与合集备份: ${it.absolutePath}") }
                .onFailure { emitMessage("备份失败: ${it.message}") }
        }
    }

    fun importBackupJson(uri: Uri) {
        val app = getApplication<FolioVaultApp>()
        viewModelScope.launch(IoDispatchers.heavy) {
            runCatching {
                val text = app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("无法读取备份文件")
                backupService.importBackupJson(text).getOrThrow()
            }.onSuccess { count ->
                emitMessage("已从备份恢复 $count 条合集与配置")
            }.onFailure { emitMessage("恢复失败: ${it.message}") }
        }
    }

    fun requestAuditTab(tabIndex: Int) {
        _requestedAuditTab.value = tabIndex
    }

    fun requestSettingsTab(tabIndex: Int) {
        _requestedSettingsTab.value = tabIndex
    }

    fun setPendingSearchQuery(query: String) {
        _pendingSearchQuery.value = query
        if (query.isNotBlank()) runSearch(query)
    }

    fun setAiEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setAiEnabled(enabled)
            emitMessage(if (enabled) "已开启 AI 助手" else "已关闭 AI 助手")
        }
    }

    fun setAiConfig(baseUrl: String, apiKey: String, model: String) {
        viewModelScope.launch {
            prefsRepo.setAiConfig(baseUrl, apiKey, model)
            emitMessage("已保存 AI 接口配置")
        }
    }

    fun testAiConnection(baseUrl: String, apiKey: String, model: String) {
        _aiLoading.value = true
        _aiError.value = null
        viewModelScope.launch {
            aiService.testConnection(baseUrl, apiKey, model)
                .onSuccess { emitMessage("连接成功: ${it.take(30)}") }
                .onFailure { emitMessage("连接失败: ${it.message}") }
            _aiLoading.value = false
        }
    }

    fun runAiSkill(skill: AiSkill, prompt: String, metadataContext: String?) {
        val p = prefs.value
        if (!p.aiEnabled || p.aiBaseUrl.isBlank()) {
            _aiError.value = "请先在设置中开启并配置 AI 接口"
            return
        }
        _aiLoading.value = true
        _aiError.value = null
        viewModelScope.launch {
            aiService.runSkill(p.aiBaseUrl, p.aiApiKey, p.aiModel, skill, prompt, metadataContext)
                .onSuccess { _aiResponse.value = it }
                .onFailure { _aiError.value = it.message ?: "请求失败" }
            _aiLoading.value = false
        }
    }

    fun addCustomAiSkill(name: String, systemPrompt: String) {
        viewModelScope.launch {
            val next = aiSkills.value + AiSkill(
                id = "custom_${UUID.randomUUID().toString().take(6)}",
                name = name.trim(),
                systemPrompt = systemPrompt.trim(),
                isBuiltIn = false,
                enabled = true
            )
            prefsRepo.setAiSkillsJson(AiAssistantService.serializeSkills(next))
            emitMessage("已添加 Skill: ${name.trim()}")
        }
    }

    fun toggleAiSkill(id: String) {
        viewModelScope.launch {
            val next = aiSkills.value.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
            prefsRepo.setAiSkillsJson(AiAssistantService.serializeSkills(next))
        }
    }

    fun deleteAiSkill(id: String) {
        viewModelScope.launch {
            val next = aiSkills.value.filterNot { it.id == id && !it.isBuiltIn }
            prefsRepo.setAiSkillsJson(AiAssistantService.serializeSkills(next))
        }
    }

    fun clearThumbnailAndPreviewCache() {
        val app = getApplication<FolioVaultApp>()
        viewModelScope.launch(IoDispatchers.heavy) {
            app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            batchRenamer.clearMetaCache()
            emitMessage("已清理缩略图与临时预览缓存")
        }
    }

    private fun parsePresets(json: String): List<RenamePreset> = runCatching {
        val arr = JSONArray(json)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            RenamePreset(o.getString("name"), o.getString("rulesJson"))
        }
    }.getOrDefault(emptyList())

    private fun encodePresets(presets: List<RenamePreset>): String {
        val arr = JSONArray()
        presets.forEach { p ->
            arr.put(JSONObject().apply {
                put("name", p.name)
                put("rulesJson", p.rulesJson)
            })
        }
        return arr.toString()
    }

    override fun onCleared() {
        super.onCleared()
        hotZoneWatcher.stop()
        localSendManager.stopDiscoveryAndServer()
    }
}
