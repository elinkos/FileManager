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
import androidx.compose.runtime.saveable.rememberSaveable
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
    val largeFlatItems by vm.largeFlatItems.collectAsState()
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

        val localApkCount = remember(apkPackages) { apkPackages.count { !it.isInstalledApp } }
        val tabs = listOf(
            "类型分类",
            "总览",
            "大文件 (${largeItems.size})",
            "相同文件 (${scopedDiffResult?.duplicateGroups?.size ?: dupGroups.size})",
            "残留 (${cleanupCandidates.size})",
            "安装包 ($localApkCount)"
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
                groupedItems = largeItems,
                flatItems = largeFlatItems,
                thresholdBytes = largeThreshold,
                hasSnapshot = snapshot != null,
                onSetThreshold = vm::setLargeThreshold,
                onRunAudit = vm::runAuditScan,
                onOpenItem = vm::openLargeItem,
                onDeleteItems = vm::deleteLargeItems,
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
                onCleanSelected = vm::cleanJunkCandidates,
                onStagePlan = vm::stageCleanupPlan,
                onRunAudit = vm::runAuditScan,
                onJumpToFolder = onJumpToFolder
            )
            5 -> AuditApkTab(
                apks = apkPackages,
                onScan = vm::scanApksOnly,
                onBackup = vm::backupApk,
                onDeleteLocals = vm::deleteLocalApks,
                onInstall = { apk ->
                    val f = File(apk.filePath)
                    if (f.exists()) {
                        val isStandardApk = f.extension.equals("apk", ignoreCase = true)
                        vm.openExternal(
                            FileNode(
                                ref = FileRef(BackendType.LOCAL, f.absolutePath),
                                parentPath = f.parent ?: "",
                                name = f.name,
                                isDirectory = false,
                                size = f.length(),
                                modified = f.lastModified(),
                                mimeType = if (isStandardApk) "application/vnd.android.package-archive" else "*/*"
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
    groupedItems: List<com.example.core.database.StorageLargeItemEntity>,
    flatItems: List<com.example.core.database.StorageLargeItemEntity>,
    thresholdBytes: Long,
    hasSnapshot: Boolean,
    onSetThreshold: (Long) -> Unit,
    onRunAudit: () -> Unit,
    onOpenItem: (com.example.core.database.StorageLargeItemEntity) -> Unit,
    onDeleteItems: (List<com.example.core.database.StorageLargeItemEntity>) -> Unit,
    onJumpToFolder: (String) -> Unit
) {
    val thresholds = listOf(
        10L * 1024 * 1024 to ">10 MB",
        50L * 1024 * 1024 to ">50 MB",
        100L * 1024 * 1024 to ">100 MB",
        500L * 1024 * 1024 to ">500 MB"
    )
    var flatMode by remember { mutableStateOf(false) }
    var checkedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    val currentList = if (flatMode) flatItems else groupedItems

    LaunchedEffect(flatMode, thresholdBytes, currentList.size) {
        val valid = currentList.map { it.path }.toSet()
        checkedPaths = checkedPaths.intersect(valid)
    }

    val selectedItems = remember(currentList, checkedPaths) {
        currentList.filter { it.path in checkedPaths }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                FilterChip(
                    selected = !flatMode,
                    onClick = { flatMode = false },
                    label = { Text("按合集聚合 (${groupedItems.size})") }
                )
            }
            item {
                FilterChip(
                    selected = flatMode,
                    onClick = { flatMode = true },
                    label = { Text("全部单文件 (${flatItems.size})") }
                )
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(thresholds, key = { it.first }) { (bytes, label) ->
                FilterChip(
                    selected = thresholdBytes == bytes,
                    onClick = { onSetThreshold(bytes) },
                    label = { Text(label) }
                )
            }
        }
        if (selectedItems.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "已选 ${selectedItems.size} 项 · ${HashUtils.formatSize(selectedItems.sumOf { it.sizeBytes })}",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        TextButton(onClick = { checkedPaths = currentList.map { it.path }.toSet() }) { Text("全选") }
                        TextButton(onClick = { checkedPaths = emptySet() }) { Text("清空") }
                        Button(onClick = {
                            onDeleteItems(selectedItems)
                            checkedPaths = emptySet()
                        }) { Text("移入回收站") }
                    }
                }
            }
        }

        if (currentList.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (!hasSnapshot && !flatMode) "尚未执行空间分析" else "当前阈值下未发现大文件",
                        style = MaterialTheme.typography.titleMedium
                    )
                    OutlinedButton(onClick = onRunAudit) {
                        Icon(Icons.Default.Analytics, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("开始分析")
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(currentList, key = { "${if (flatMode) "f" else "g"}_${it.collectionId ?: 0}_${it.fileIndexId ?: 0}_${it.path}" }) { item ->
                    val isCollectionRow = item.collectionId != null && item.fileIndexId == null
                    ElevatedCard(
                        onClick = { onOpenItem(item) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Checkbox(
                                checked = item.path in checkedPaths,
                                onCheckedChange = { c ->
                                    checkedPaths = if (c) checkedPaths + item.path else checkedPaths - item.path
                                }
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        if (isCollectionRow) Icons.Default.CollectionsBookmark else Icons.Default.InsertDriveFile,
                                        contentDescription = null,
                                        tint = if (isCollectionRow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        item.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(HashUtils.formatSize(item.sizeBytes), fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(formatTs(item.modified), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (isCollectionRow) {
                                        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(4.dp)) {
                                            Text("合集 · ${item.memberCount}项", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                        }
                                    } else if (item.collectionId != null) {
                                        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(4.dp)) {
                                            Text("合集内文件", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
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
                                    isDirectory = isCollectionRow && File(item.path).isDirectory,
                                    onOpenPath = onJumpToFolder
                                )
                            }
                        }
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
    onCleanSelected: (List<com.example.core.audit.CleanupCandidate>) -> Unit,
    onStagePlan: (List<com.example.core.audit.CleanupCandidate>) -> Unit,
    onRunAudit: () -> Unit,
    onJumpToFolder: (String) -> Unit
) {
    val categories = listOf("全部", "0 字节空文件", "临时/日志残留", "空文件夹")
    var selectedCategory by remember { mutableStateOf("全部") }
    var checkedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }

    val filtered = remember(candidates, selectedCategory) {
        if (selectedCategory == "全部") candidates else candidates.filter { it.category == selectedCategory }
    }

    LaunchedEffect(candidates) {
        val valid = candidates.map { it.path }.toSet()
        checkedPaths = checkedPaths.intersect(valid)
    }

    val selectedItems = remember(filtered, checkedPaths) {
        filtered.filter { it.path in checkedPaths }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (candidates.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("暂无空文件、空目录或临时残留", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = onRunAudit) {
                        Icon(Icons.Default.Analytics, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("重新扫描")
                    }
                }
            }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(categories, key = { it }) { cat ->
                    val count = if (cat == "全部") candidates.size else candidates.count { it.category == cat }
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text("$cat ($count)") }
                    )
                }
            }
            Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        if (selectedItems.isEmpty()) "共 ${filtered.size} 项，请勾选清理"
                        else "已选 ${selectedItems.size} 项 · ${HashUtils.formatSize(selectedItems.sumOf { it.size })}",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        TextButton(onClick = {
                            checkedPaths = if (selectedItems.size == filtered.size && filtered.isNotEmpty()) emptySet()
                            else filtered.map { it.path }.toSet()
                        }) {
                            Text(if (selectedItems.size == filtered.size && filtered.isNotEmpty()) "清空" else "全选")
                        }
                        OutlinedButton(
                            enabled = selectedItems.isNotEmpty(),
                            onClick = {
                                onStagePlan(selectedItems)
                                checkedPaths = emptySet()
                            }
                        ) { Text("存为计划") }
                        Button(
                            enabled = selectedItems.isNotEmpty(),
                            onClick = {
                                onCleanSelected(selectedItems)
                                checkedPaths = emptySet()
                            }
                        ) { Text("移入回收站") }
                    }
                }
            }
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(filtered, key = { it.path }) { item ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Checkbox(
                                checked = item.path in checkedPaths,
                                onCheckedChange = { c ->
                                    checkedPaths = if (c) checkedPaths + item.path else checkedPaths - item.path
                                }
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        item.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "${item.category} · ${HashUtils.formatSize(item.size)}",
                                        style = MaterialTheme.typography.labelSmall
                                    )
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
}

@Composable
private fun AuditApkTab(
    apks: List<ApkPackageInfo>,
    onScan: () -> Unit,
    onBackup: (ApkPackageInfo) -> Unit,
    onDeleteLocals: (List<ApkPackageInfo>) -> Unit,
    onInstall: (ApkPackageInfo) -> Unit,
    onJumpToFolder: (String) -> Unit
) {
    // 0: 本地安装包, 1: 可清理, 2: 未安装/可升级, 3: 已安装应用
    var filterMode by remember { mutableIntStateOf(0) }
    var checkedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var autoScannedOnce by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (apks.isEmpty() && !autoScannedOnce) {
            autoScannedOnce = true
            onScan()
        }
    }

    val localAll = remember(apks) { apks.filter { !it.isInstalledApp } }
    val cleanableList = remember(localAll) { localAll.filter { it.isSafeToClean } }
    val actionableList = remember(localAll) {
        localAll.filter { it.installStatus == ApkInstallStatus.NOT_INSTALLED || it.installStatus == ApkInstallStatus.NEWER_VERSION }
    }
    val installedList = remember(apks) { apks.filter { it.isInstalledApp } }

    val filtered = when (filterMode) {
        0 -> localAll
        1 -> cleanableList
        2 -> actionableList
        else -> installedList
    }
    val isLocalView = filterMode != 3

    LaunchedEffect(apks, filterMode) {
        val valid = localAll.map { it.filePath }.toSet()
        checkedPaths = checkedPaths.intersect(valid)
    }

    val selectedLocals = remember(filtered, checkedPaths, isLocalView) {
        if (!isLocalView) emptyList() else filtered.filter { !it.isInstalledApp && it.filePath in checkedPaths }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("本地安装包 ${localAll.size} 个 · 可清理 ${cleanableList.size} 个", style = MaterialTheme.typography.titleSmall)
                if (cleanableList.isNotEmpty()) {
                    Text(
                        "可释放 ${HashUtils.formatSize(cleanableList.sumOf { it.sizeBytes })}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            OutlinedButton(onClick = onScan) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("扫描安装包")
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                FilterChip(
                    selected = filterMode == 0,
                    onClick = { filterMode = 0 },
                    label = { Text("本地安装包 (${localAll.size})") }
                )
            }
            item {
                FilterChip(
                    selected = filterMode == 1,
                    onClick = { filterMode = 1 },
                    label = { Text("可清理 (${cleanableList.size})") }
                )
            }
            item {
                FilterChip(
                    selected = filterMode == 2,
                    onClick = { filterMode = 2 },
                    label = { Text("未安装/可升级 (${actionableList.size})") }
                )
            }
            item {
                FilterChip(
                    selected = filterMode == 3,
                    onClick = { filterMode = 3 },
                    label = { Text("已安装应用 (${installedList.size})") }
                )
            }
        }

        if (isLocalView && filtered.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        if (selectedLocals.isEmpty()) "勾选安装包后批量移入回收站"
                        else "已选 ${selectedLocals.size} 项 · ${HashUtils.formatSize(selectedLocals.sumOf { it.sizeBytes })}",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        if (filtered.any { it.isSafeToClean }) {
                            TextButton(onClick = {
                                checkedPaths = filtered.filter { it.isSafeToClean }.map { it.filePath }.toSet()
                            }) { Text("勾选可清理") }
                        }
                        if (selectedLocals.isNotEmpty()) {
                            TextButton(onClick = { checkedPaths = emptySet() }) { Text("清空") }
                        }
                        Button(
                            enabled = selectedLocals.isNotEmpty(),
                            onClick = {
                                onDeleteLocals(selectedLocals)
                                checkedPaths = emptySet()
                            }
                        ) { Text("移入回收站") }
                    }
                }
            }
        }

        if (apks.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("点击扫描检查本地安装包与已装版本对比", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = onScan) { Text("立即扫描") }
                }
            }
        } else if (filtered.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("当前筛选下暂无记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(filtered, key = { "${it.isInstalledApp}_${it.packageName}_${it.filePath}" }) { apk ->
                    val badgeBg = when (apk.installStatus) {
                        ApkInstallStatus.DUPLICATE -> SemanticDanger.copy(alpha = 0.16f)
                        ApkInstallStatus.ALREADY_INSTALLED, ApkInstallStatus.OLDER_VERSION -> SemanticWarning.copy(alpha = 0.18f)
                        ApkInstallStatus.NEWER_VERSION -> MaterialTheme.colorScheme.primaryContainer
                        ApkInstallStatus.INSTALLED_APP -> MaterialTheme.colorScheme.secondaryContainer
                        ApkInstallStatus.NOT_INSTALLED -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    val badgeFg = when (apk.installStatus) {
                        ApkInstallStatus.DUPLICATE -> SemanticDanger
                        ApkInstallStatus.ALREADY_INSTALLED, ApkInstallStatus.OLDER_VERSION -> SemanticWarning
                        ApkInstallStatus.NEWER_VERSION -> MaterialTheme.colorScheme.primary
                        ApkInstallStatus.INSTALLED_APP -> MaterialTheme.colorScheme.onSecondaryContainer
                        ApkInstallStatus.NOT_INSTALLED -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(start = if (!apk.isInstalledApp) 4.dp else 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            if (!apk.isInstalledApp) {
                                Checkbox(
                                    checked = apk.filePath in checkedPaths,
                                    onCheckedChange = { c ->
                                        checkedPaths = if (c) checkedPaths + apk.filePath else checkedPaths - apk.filePath
                                    }
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        apk.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Surface(color = badgeBg, shape = RoundedCornerShape(4.dp)) {
                                        Text(
                                            apk.installStatus.displayName,
                                            color = badgeFg,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (!apk.isInstalledApp && apk.signatureMismatch) {
                                        Spacer(Modifier.width(4.dp))
                                        Surface(color = SemanticDanger.copy(alpha = 0.16f), shape = RoundedCornerShape(4.dp)) {
                                            Text(
                                                "签名不同",
                                                color = SemanticDanger,
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    buildString {
                                        append(apk.packageName)
                                        append(" · v")
                                        append(apk.versionName)
                                        if (apk.versionCode > 0L) append(" (${apk.versionCode})")
                                        if (!apk.isInstalledApp && apk.installedVersionCode != null) {
                                            append(" · 已装 ${apk.installedVersionCode}")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "${HashUtils.formatSize(apk.sizeBytes)} · ${formatTs(apk.modified)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                ClickablePathRow(
                                    path = apk.filePath,
                                    isDirectory = false,
                                    onOpenPath = onJumpToFolder
                                )
                                if (apk.signatureSha256 != "无签名信息") {
                                    Text(
                                        "SHA-256: ${apk.signatureSha256}",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (!apk.isInstalledApp) {
                                        val isStandardApk = apk.filePath.lowercase().endsWith(".apk")
                                        OutlinedButton(onClick = { onDeleteLocals(listOf(apk)) }) {
                                            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("清理")
                                        }
                                        Button(onClick = { onInstall(apk) }) {
                                            Icon(
                                                if (isStandardApk) Icons.Default.Android else Icons.Default.OpenInNew,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(if (isStandardApk) "安装" else "打开")
                                        }
                                    } else {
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
    }
}
