package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.audit.DuplicateScopeMode
import com.example.core.audit.FolderDiffResult
import com.example.core.audit.ScopedDuplicateMember
import com.example.core.backend.HashUtils
import com.example.core.database.FileIndexEntity
import com.example.core.database.StorageDuplicateMemberEntity
import com.example.core.model.*
import com.example.ui.CategorySummary
import com.example.ui.MainViewModel
import com.example.ui.components.ClickablePathRow
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SemanticDanger
import com.example.ui.theme.SemanticWarning
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatTs(ts: Long): String {
    if (ts <= 0L) return "未知时间"
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ts))
}

@Composable
fun AuditScreen(
    vm: MainViewModel,
    onJumpToFolder: (String) -> Unit = {},
    onJumpToProjectCollections: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val snapshot by vm.latestSnapshot.collectAsState()
    val folderStats by vm.folderStats.collectAsState()
    val extStats by vm.extStats.collectAsState()
    val largeItems by vm.largeItems.collectAsState()
    val largeThreshold by vm.largeThresholdBytes.collectAsState()
    val dupGroups by vm.duplicateGroups.collectAsState()
    val dupMembers by vm.duplicateMembers.collectAsState()
    val cleanupCandidates by vm.cleanupCandidates.collectAsState()
    val apkPackages by vm.apkPackages.collectAsState()
    val categorySummaries by vm.categorySummaries.collectAsState()
    val selectedCategory by vm.selectedFileCategory.collectAsState()
    val categorySortField by vm.categorySortField.collectAsState()
    val categoryFiles by vm.categoryFiles.collectAsState()
    val activeCollections by vm.activeCollections.collectAsState()
    val scopedDiffResult by vm.scopedDiffResult.collectAsState()
    val scopedSearching by vm.scopedSearching.collectAsState()

    val projectColCount = remember(activeCollections) {
        activeCollections.count { it.type == CollectionType.PROJECT || it.type == CollectionType.COURSE }
    }

    val requestedTab by vm.requestedAuditTab.collectAsState()
    val volumeInfo = remember { vm.getVolumeInfo() }
    // 0: 类型分类, 1: 空间总览, 2: 大文件, 3: 相同文件查找, 4: 清理残留, 5: 安装包
    var subTab by remember { mutableIntStateOf(requestedTab) }

    LaunchedEffect(requestedTab) {
        subTab = requestedTab
    }

    LaunchedEffect(Unit) {
        vm.refreshCategorySummaries()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("空间与分类", style = MaterialTheme.typography.headlineMedium)
                    Text("类型浏览 · 空间分析 · 相同文件", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                com.example.ui.components.BorderedToggleIconButton(
                    checked = false,
                    onClick = { vm.runAuditScan() },
                    icon = Icons.Default.Analytics,
                    contentDescription = "分析",
                    modifier = Modifier.testTag("run_audit_button")
                )
            }
        }

        val tabs = listOf(
            "类型分类",
            "总览",
            "大文件 (${largeItems.size})",
            "相同文件 (${scopedDiffResult?.duplicateGroups?.size ?: dupGroups.size})",
            "残留 (${cleanupCandidates.size})",
            "安装包 (${apkPackages.size})"
        )
        ScrollableTabRow(selectedTabIndex = subTab, edgePadding = 12.dp) {
            tabs.forEachIndexed { idx, label ->
                Tab(selected = subTab == idx, onClick = { subTab = idx }, text = { Text(label) })
            }
        }

        when (subTab) {
            0 -> AuditTypeBrowseTab(
                summaries = categorySummaries,
                selectedCategory = selectedCategory,
                sortField = categorySortField,
                files = categoryFiles,
                projectCollectionCount = projectColCount,
                onSelectCategory = vm::selectFileCategory,
                onSetSort = vm::setCategorySortField,
                onScanNow = vm::startFullScan,
                onOpenFile = vm::openFileIndexNode,
                onJumpToFolder = onJumpToFolder,
                onJumpToProjects = onJumpToProjectCollections
            )
            1 -> AuditOverviewTab(volumeInfo, snapshot, folderStats, extStats, onJumpToFolder)
            2 -> AuditLargeFilesTab(
                itemsList = largeItems,
                thresholdBytes = largeThreshold,
                onSetThreshold = vm::setLargeThreshold,
                onSelectCollection = vm::selectCollection,
                onJumpToFolder = onJumpToFolder
            )
            3 -> AuditDuplicatesAndCompareTab(
                groups = dupGroups,
                members = dupMembers,
                scopedResult = scopedDiffResult,
                isSearching = scopedSearching,
                defaultRoot = volumeInfo.rootPath,
                onRunScopedSearch = vm::runScopedDuplicateSearch,
                onDeleteScoped = vm::deleteScopedDuplicateMembers,
                onDeleteSelected = vm::deleteDuplicateFiles,
                onStagePlan = vm::stageDuplicateCleanPlan,
                onJumpToFolder = onJumpToFolder
            )
            4 -> AuditCleanupTab(
                candidates = cleanupCandidates,
                onCleanAll = vm::cleanJunkCandidates,
                onStagePlan = vm::stageCleanupPlan,
                onJumpToFolder = onJumpToFolder
            )
            5 -> AuditApkTab(
                apks = apkPackages,
                onScan = vm::scanApksOnly,
                onBackup = vm::backupApk,
                onInstall = { apk ->
                    val f = File(apk.filePath)
                    if (f.exists()) {
                        vm.openExternal(
                            FileNode(
                                ref = FileRef(BackendType.LOCAL, f.absolutePath),
                                parentPath = f.parent ?: "",
                                name = f.name,
                                isDirectory = false,
                                size = f.length(),
                                modified = f.lastModified(),
                                mimeType = "application/vnd.android.package-archive"
                            ),
                            ctx
                        )
                    } else {
                        vm.emitMessage("安装包文件不存在")
                    }
                },
                onJumpToFolder = onJumpToFolder
            )
        }
    }
}

@Composable
private fun AuditTypeBrowseTab(
    summaries: List<CategorySummary>,
    selectedCategory: FileCategory,
    sortField: SortField,
    files: List<FileIndexEntity>,
    projectCollectionCount: Int,
    onSelectCategory: (FileCategory) -> Unit,
    onSetSort: (SortField) -> Unit,
    onScanNow: () -> Unit,
    onOpenFile: (FileIndexEntity) -> Unit,
    onJumpToFolder: (String) -> Unit,
    onJumpToProjects: () -> Unit
) {
    val totalIndexed = remember(summaries) { summaries.sumOf { it.count } }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.heightIn(max = 175.dp)
        ) {
            items(FileCategory.entries, key = { it.name }) { cat ->
                val stat = summaries.firstOrNull { it.category == cat }
                val selected = selectedCategory == cat
                ElevatedCard(
                    onClick = { onSelectCategory(cat) },
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = when (cat) {
                                    FileCategory.IMAGES -> Icons.Default.Image
                                    FileCategory.VIDEOS -> Icons.Default.Movie
                                    FileCategory.AUDIO -> Icons.Default.AudioFile
                                    FileCategory.DOCS -> Icons.Default.Description
                                    FileCategory.ARCHIVES -> Icons.Default.FolderZip
                                    FileCategory.APKS -> Icons.Default.Android
                                },
                                contentDescription = null,
                                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(cat.displayName, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                        Text(
                            if (stat != null) "${stat.count} 项 · ${HashUtils.formatSize(stat.totalBytes)}" else "0 项",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Projects belong naturally in Collections rather than dumping thousands of .json/.meta/.tscn files flat here
        Card(
            onClick = onJumpToProjects,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Workspaces, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "项目工程（Godot / Unity / 多模块源码等 $projectCollectionCount 个）已整体收纳于「合集」",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f)
                )
                Icon(Icons.Default.ChevronRight, contentDescription = "前往合集", modifier = Modifier.size(16.dp))
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                FilterChip(
                    selected = sortField == SortField.MODIFIED,
                    onClick = { onSetSort(SortField.MODIFIED) },
                    label = { Text("按时间 ↓") }
                )
            }
            item {
                FilterChip(
                    selected = sortField == SortField.SIZE,
                    onClick = { onSetSort(SortField.SIZE) },
                    label = { Text("按大小 ↓") }
                )
            }
            item {
                FilterChip(
                    selected = sortField == SortField.NAME,
                    onClick = { onSetSort(SortField.NAME) },
                    label = { Text("按名称") }
                )
            }
        }

        HorizontalDivider()

        if (totalIndexed == 0) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("尚未建立文件类型索引", style = MaterialTheme.typography.titleMedium)
                    Text("点击下方按钮扫描存储，即可按图片、视频、音频、文档、压缩包、安装包浏览。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = onScanNow) {
                        Icon(Icons.Default.Radar, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("立即扫描索引")
                    }
                }
            }
        } else if (files.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("当前「${selectedCategory.displayName}」分类暂无文件", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(files, key = { it.id }) { file ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenFile(file) }
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(file.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Spacer(Modifier.width(8.dp))
                                Text(HashUtils.formatSize(file.size), fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                            }
                            Text(
                                buildString {
                                    append(formatTs(file.modified))
                                    file.collectionName?.let { append(" · 合集: $it") }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            ClickablePathRow(
                                path = file.path,
                                isDirectory = false,
                                onOpenPath = onJumpToFolder
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditOverviewTab(
    volume: VolumeInfo,
    snapshot: com.example.core.database.StorageSnapshotEntity?,
    folderStats: List<com.example.core.database.StorageFolderStatEntity>,
    extStats: List<com.example.core.database.StorageExtStatEntity>,
    onJumpToFolder: (String) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "vol") {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(volume.label, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.weight(1f))
                        Text("可用 ${HashUtils.formatSize(volume.freeBytes)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    val ratio = if (volume.totalBytes > 0) volume.usedBytes.toFloat() / volume.totalBytes else 0f
                    LinearProgressIndicator(
                        progress = { ratio.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(8.dp)
                    )
                    Text(
                        "已用 ${HashUtils.formatSize(volume.usedBytes)} / 总计 ${HashUtils.formatSize(volume.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    snapshot?.let { snap ->
                        HorizontalDivider()
                        Text("分析时间: ${formatTs(snap.scannedAt)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text("已索引物理占用", style = MaterialTheme.typography.labelSmall)
                                Text(HashUtils.formatSize(snap.physicalIndexedBytes), style = MaterialTheme.typography.titleSmall, fontFamily = MonoFontFamily)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("叶子合集逻辑归属", style = MaterialTheme.typography.labelSmall)
                                Text(HashUtils.formatSize(snap.logicalCollectionBytes), style = MaterialTheme.typography.titleSmall, fontFamily = MonoFontFamily, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }

        if (snapshot == null) {
            item(key = "empty_snap") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "点击右上角「空间分析」，基于已索引文件生成卷占用、大文件合集聚合与重复文件报告。",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        if (extStats.isNotEmpty()) {
            item(key = "ext_hdr") { Text("扩展名占用分布", style = MaterialTheme.typography.titleMedium) }
            items(extStats.take(12), key = { it.ext }) { ext ->
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(6.dp)) {
                        Text(ext.ext.uppercase(), fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Text("${ext.fileCount} 文件", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text(HashUtils.formatSize(ext.sizeBytes), fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (folderStats.isNotEmpty()) {
            item(key = "dir_hdr") { Text("文件夹直接占用排行（点击路径直达目录）", style = MaterialTheme.typography.titleMedium) }
            items(folderStats.take(15), key = { it.folderPath }) { stat ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stat.folderName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(HashUtils.formatSize(stat.sizeBytes), fontFamily = MonoFontFamily, style = MaterialTheme.typography.titleSmall)
                        }
                        LinearProgressIndicator(progress = { stat.ratio.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        ClickablePathRow(
                            path = stat.folderPath,
                            isDirectory = true,
                            prefixLabel = "${stat.fileCount} 项 · ",
                            onOpenPath = onJumpToFolder
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditLargeFilesTab(
    itemsList: List<com.example.core.database.StorageLargeItemEntity>,
    thresholdBytes: Long,
    onSetThreshold: (Long) -> Unit,
    onSelectCollection: (Long) -> Unit,
    onJumpToFolder: (String) -> Unit
) {
    val thresholds = listOf(
        10L * 1024 * 1024 to ">10 MB",
        50L * 1024 * 1024 to ">50 MB",
        100L * 1024 * 1024 to ">100 MB",
        500L * 1024 * 1024 to ">500 MB"
    )
    Column(modifier = Modifier.fillMaxSize()) {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(thresholds, key = { it.first }) { (bytes, label) ->
                FilterChip(
                    selected = thresholdBytes == bytes,
                    onClick = { onSetThreshold(bytes) },
                    label = { Text(label) }
                )
            }
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            items(itemsList, key = { it.id }) { item ->
                ElevatedCard(
                    onClick = {
                        if (item.collectionId != null) onSelectCollection(item.collectionId)
                        else onJumpToFolder(item.path.substringBeforeLast('/', item.path))
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (item.collectionId != null) Icons.Default.CollectionsBookmark else Icons.Default.InsertDriveFile,
                                contentDescription = null,
                                tint = if (item.collectionId != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(item.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp))
                            Text(HashUtils.formatSize(item.sizeBytes), fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(formatTs(item.modified), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (item.collectionId != null) {
                                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(4.dp)) {
                                    Text("合集聚合 (${item.memberCount}项)", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                }
                            }
                            if (item.isOldDownload) {
                                Surface(color = SemanticWarning.copy(alpha = 0.16f), shape = RoundedCornerShape(4.dp)) {
                                    Text("旧下载", color = SemanticWarning, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                }
                            }
                        }
                        ClickablePathRow(
                            path = item.path,
                            isDirectory = item.collectionId != null,
                            onOpenPath = onJumpToFolder
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditDuplicatesAndCompareTab(
    groups: List<com.example.core.database.StorageDuplicateGroupEntity>,
    members: List<StorageDuplicateMemberEntity>,
    scopedResult: FolderDiffResult?,
    isSearching: Boolean,
    defaultRoot: String,
    onRunScopedSearch: (DuplicateScopeMode, String, String, Boolean, Long, FileCategory?, Boolean) -> Unit,
    onDeleteScoped: (List<ScopedDuplicateMember>) -> Unit,
    onDeleteSelected: (List<StorageDuplicateMemberEntity>) -> Unit,
    onStagePlan: (List<StorageDuplicateMemberEntity>) -> Unit,
    onJumpToFolder: (String) -> Unit
) {
    var scopeMode by remember { mutableStateOf(DuplicateScopeMode.GLOBAL) }
    var folderA by remember { mutableStateOf("$defaultRoot/Download") }
    var folderB by remember { mutableStateOf("$defaultRoot/Pictures") }
    var recursive by remember { mutableStateOf(true) }
    var minSizeBytes by remember { mutableStateOf(0L) }
    var filterCat by remember { mutableStateOf<FileCategory?>(null) }
    var fastNameSizeOnly by remember { mutableStateOf(false) }
    var diffViewTab by remember { mutableIntStateOf(0) } // 0: 相同文件, 1: 仅 A 有, 2: 仅 B 有
    var checkedScopedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showFinderConfig by remember { mutableStateOf(true) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Configurable Same-File Finder Panel
        Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("相同文件查找与目录比对", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { showFinderConfig = !showFinderConfig }) {
                        Text(if (showFinderConfig) "收起条件" else "展开条件")
                    }
                }
                if (showFinderConfig) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(DuplicateScopeMode.entries, key = { it.name }) { m ->
                            FilterChip(selected = scopeMode == m, onClick = { scopeMode = m }, label = { Text(m.displayName) })
                        }
                    }
                    if (scopeMode != DuplicateScopeMode.GLOBAL) {
                        OutlinedTextField(
                            value = folderA,
                            onValueChange = { folderA = it },
                            label = { Text(if (scopeMode == DuplicateScopeMode.COMPARE_TWO_FOLDERS) "文件夹 A 路径" else "目标文件夹路径") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (scopeMode == DuplicateScopeMode.COMPARE_TWO_FOLDERS) {
                        OutlinedTextField(
                            value = folderB,
                            onValueChange = { folderB = it },
                            label = { Text("文件夹 B 路径") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item { FilterChip(selected = recursive, onClick = { recursive = !recursive }, label = { Text("递归子目录") }) }
                        item { FilterChip(selected = fastNameSizeOnly, onClick = { fastNameSizeOnly = !fastNameSizeOnly }, label = { Text(if (fastNameSizeOnly) "极速:名+大小" else "精确:SHA-256") }) }
                        item { FilterChip(selected = minSizeBytes == 1024L * 1024L, onClick = { minSizeBytes = if (minSizeBytes == 0L) 1024L * 1024L else 0L }, label = { Text(">1 MB") }) }
                        item { FilterChip(selected = filterCat == null, onClick = { filterCat = null }, label = { Text("全部类型") }) }
                        items(FileCategory.entries, key = { "dc_${it.name}" }) { c ->
                            FilterChip(selected = filterCat == c, onClick = { filterCat = if (filterCat == c) null else c }, label = { Text(c.displayName) })
                        }
                    }
                    Button(
                        enabled = !isSearching,
                        onClick = {
                            checkedScopedPaths = emptySet()
                            diffViewTab = 0
                            onRunScopedSearch(scopeMode, folderA, folderB, recursive, minSizeBytes, filterCat, fastNameSizeOnly)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.FindInPage, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isSearching) "正在比对扫描..." else "开始查找相同文件")
                    }
                }
            }
        }

        if (scopedResult != null) {
            if (scopeMode == DuplicateScopeMode.COMPARE_TWO_FOLDERS) {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = diffViewTab == 0, onClick = { diffViewTab = 0 }, label = { Text("相同 (${scopedResult.duplicateGroups.size}组)") })
                    FilterChip(selected = diffViewTab == 1, onClick = { diffViewTab = 1 }, label = { Text("仅 A (${scopedResult.onlyInA.size})") })
                    FilterChip(selected = diffViewTab == 2, onClick = { diffViewTab = 2 }, label = { Text("仅 B (${scopedResult.onlyInB.size})") })
                }
            }
            if (checkedScopedPaths.isNotEmpty()) {
                val allScopedMembers = (scopedResult.duplicateGroups.flatMap { it.members } + scopedResult.onlyInA + scopedResult.onlyInB)
                    .filter { it.filePath in checkedScopedPaths }.distinctBy { it.filePath }
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("已勾选 ${allScopedMembers.size} 项", modifier = Modifier.weight(1f))
                        if (scopeMode == DuplicateScopeMode.COMPARE_TWO_FOLDERS && diffViewTab == 0) {
                            TextButton(onClick = {
                                checkedScopedPaths = scopedResult.duplicateGroups.flatMap { it.members }.filter { it.sideTag == "B" && !it.isProtected }.map { it.filePath }.toSet()
                            }) { Text("全选B端") }
                        }
                        Button(onClick = {
                            onDeleteScoped(allScopedMembers)
                            checkedScopedPaths = emptySet()
                        }) { Text("移入回收站") }
                    }
                }
            }
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                when (diffViewTab) {
                    0 -> {
                        if (scopedResult.duplicateGroups.isEmpty()) {
                            item { Text("未发现匹配的相同文件", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                        }
                        items(scopedResult.duplicateGroups, key = { it.key }) { g ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row {
                                        Text("${HashUtils.formatSize(g.singleSizeBytes)} × ${g.members.size} · ${if (g.isNameSizeFastMatch) "名+大小" else "SHA-256"}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        Text("可省 ${HashUtils.formatSize(g.reclaimableBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    g.members.forEach { m ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(
                                                checked = m.filePath in checkedScopedPaths,
                                                enabled = !m.isProtected,
                                                onCheckedChange = { c ->
                                                    checkedScopedPaths = if (c) checkedScopedPaths + m.filePath else checkedScopedPaths - m.filePath
                                                }
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    m.sideTag?.let { side ->
                                                        Surface(color = if (side == "A") MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(4.dp)) {
                                                            Text("目录$side", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                                                        }
                                                    }
                                                    Text(m.fileName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                                Text(formatTs(m.modified), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                ClickablePathRow(path = m.filePath, isDirectory = false, onOpenPath = onJumpToFolder)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    1 -> items(scopedResult.onlyInA, key = { it.filePath }) { m ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text("仅A: ${m.fileName} (${HashUtils.formatSize(m.size)} · ${formatTs(m.modified)})", style = MaterialTheme.typography.bodySmall)
                                ClickablePathRow(path = m.filePath, isDirectory = false, onOpenPath = onJumpToFolder)
                            }
                        }
                    }
                    2 -> items(scopedResult.onlyInB, key = { it.filePath }) { m ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text("仅B: ${m.fileName} (${HashUtils.formatSize(m.size)} · ${formatTs(m.modified)})", style = MaterialTheme.typography.bodySmall)
                                ClickablePathRow(path = m.filePath, isDirectory = false, onOpenPath = onJumpToFolder)
                            }
                        }
                    }
                }
            }
        } else {
            // Show legacy snapshot duplicates if user ran full audit
            val membersByGroup = remember(members) { members.groupBy { it.groupId } }
            var checkedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
            val selectedMembers = remember(members, checkedIds) { members.filter { it.id in checkedIds } }
            if (selectedMembers.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("已勾选 ${selectedMembers.size} 项", modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { onStagePlan(selectedMembers); checkedIds = emptySet() }) { Text("存为计划") }
                        Button(onClick = { onDeleteSelected(selectedMembers); checkedIds = emptySet() }) { Text("移入回收站") }
                    }
                }
            }
            if (groups.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("请选择范围后点击「开始查找相同文件」，支持全局、单目录及双目录对比", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                    items(groups, key = { it.id }) { g ->
                        val grpMembers = membersByGroup[g.id].orEmpty()
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("重复组 · ${HashUtils.formatSize(g.singleSizeBytes)} × ${g.count}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                    Text("可省 ${HashUtils.formatSize(g.reclaimableBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                grpMembers.forEach { m ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = m.id in checkedIds, enabled = !m.isProtected, onCheckedChange = { c ->
                                            checkedIds = if (c) checkedIds + m.id else checkedIds - m.id
                                        })
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(m.fileName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            ClickablePathRow(path = m.filePath, isDirectory = false, onOpenPath = onJumpToFolder)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditCleanupTab(
    candidates: List<com.example.core.audit.CleanupCandidate>,
    onCleanAll: (List<com.example.core.audit.CleanupCandidate>) -> Unit,
    onStagePlan: (List<com.example.core.audit.CleanupCandidate>) -> Unit,
    onJumpToFolder: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (candidates.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无空文件、空目录或临时残留", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("发现 ${candidates.size} 项残留", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                OutlinedButton(onClick = { onStagePlan(candidates) }) { Text("存为计划") }
                Button(onClick = { onCleanAll(candidates) }) { Text("全部移入回收站") }
            }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                items(candidates, key = { it.path }) { item ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(item.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text("${item.category} · ${HashUtils.formatSize(item.size)}", style = MaterialTheme.typography.labelSmall)
                            }
                            Text(formatTs(item.modified), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            ClickablePathRow(
                                path = item.path,
                                isDirectory = item.isDirectory,
                                onOpenPath = onJumpToFolder
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditApkTab(
    apks: List<ApkPackageInfo>,
    onScan: () -> Unit,
    onBackup: (ApkPackageInfo) -> Unit,
    onInstall: (ApkPackageInfo) -> Unit,
    onJumpToFolder: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("安装包与签名校验 (${apks.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onScan) { Text("刷新 APK") }
        }
        if (apks.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("点击「刷新 APK」检查本地安装包与签名指纹", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                items(apks, key = { "${it.packageName}_${it.filePath}" }) { apk ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(apk.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Surface(
                                    color = if (apk.isInstalledApp) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(4.dp)
                                ) {
                                    Text(if (apk.isInstalledApp) "已安装应用" else "本地 APK", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                }
                            }
                            Text("${apk.packageName} · v${apk.versionName} (${apk.versionCode}) · ${HashUtils.formatSize(apk.sizeBytes)}", style = MaterialTheme.typography.bodySmall)
                            ClickablePathRow(
                                path = apk.filePath,
                                isDirectory = false,
                                onOpenPath = onJumpToFolder
                            )
                            Text("SHA-256: ${apk.signatureSha256}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                                if (!apk.isInstalledApp) {
                                    Button(onClick = { onInstall(apk) }) {
                                        Icon(Icons.Default.Android, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("安装")
                                    }
                                }
                                OutlinedButton(onClick = { onBackup(apk) }) {
                                    Icon(Icons.Default.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("提取备份")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
