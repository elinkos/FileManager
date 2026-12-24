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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.backend.HashUtils
import com.example.core.database.FileIndexEntity
import com.example.core.database.StorageDuplicateMemberEntity
import com.example.core.model.ApkPackageInfo
import com.example.core.model.DuplicateVerificationLevel
import com.example.core.model.FileCategory
import com.example.ui.CategorySummary
import com.example.ui.MainViewModel
import com.example.ui.components.ClickablePathRow
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SemanticDanger
import com.example.ui.theme.SemanticWarning

@Composable
fun AuditScreen(
    vm: MainViewModel,
    onJumpToFolder: (String) -> Unit = {}
) {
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
    val categoryFiles by vm.categoryFiles.collectAsState()

    val volumeInfo = remember { vm.getVolumeInfo() }
    // 0: 类型分类, 1: 空间总览, 2: 大文件, 3: 重复文件, 4: 清理残留, 5: 安装包
    var subTab by remember { mutableIntStateOf(0) }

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
                    Text("类型分类浏览 · 存储分析 · 去重清理", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(
                    onClick = { vm.runAuditScan() },
                    modifier = Modifier.testTag("run_audit_button")
                ) {
                    Icon(Icons.Default.Analytics, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("空间分析")
                }
            }
        }

        val tabs = listOf(
            "类型分类",
            "总览",
            "大文件 (${largeItems.size})",
            "重复 (${dupGroups.size})",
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
                files = categoryFiles,
                onSelectCategory = vm::selectFileCategory,
                onScanNow = vm::startFullScan,
                onOpenFile = vm::openFileIndexNode,
                onJumpToFolder = onJumpToFolder
            )
            1 -> AuditOverviewTab(volumeInfo, snapshot, folderStats, extStats, onJumpToFolder)
            2 -> AuditLargeFilesTab(
                itemsList = largeItems,
                thresholdBytes = largeThreshold,
                onSetThreshold = vm::setLargeThreshold,
                onSelectCollection = vm::selectCollection,
                onJumpToFolder = onJumpToFolder
            )
            3 -> AuditDuplicatesTab(
                groups = dupGroups,
                members = dupMembers,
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
                onJumpToFolder = onJumpToFolder
            )
        }
    }
}

@Composable
private fun AuditTypeBrowseTab(
    summaries: List<CategorySummary>,
    selectedCategory: FileCategory,
    files: List<FileIndexEntity>,
    onSelectCategory: (FileCategory) -> Unit,
    onScanNow: () -> Unit,
    onOpenFile: (FileIndexEntity) -> Unit,
    onJumpToFolder: (String) -> Unit
) {
    val totalIndexed = remember(summaries) { summaries.sumOf { it.count } }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.heightIn(max = 220.dp)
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
                                    FileCategory.PROJECTS -> Icons.Default.Code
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

        HorizontalDivider()

        if (totalIndexed == 0) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("尚未建立文件类型索引", style = MaterialTheme.typography.titleMedium)
                    Text("点击下方按钮扫描存储，即可按图片、视频、音频、文档、压缩包、工程源码、安装包分类浏览。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                            file.collectionName?.let { cn ->
                                Text("所属合集: $cn", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                            }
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
    volume: com.example.core.model.VolumeInfo,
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
                        "点击右上角「空间分析」，基于已索引文件生成卷占用、大文件合集聚合与三阶段查重报告。",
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
private fun AuditDuplicatesTab(
    groups: List<com.example.core.database.StorageDuplicateGroupEntity>,
    members: List<StorageDuplicateMemberEntity>,
    onDeleteSelected: (List<StorageDuplicateMemberEntity>) -> Unit,
    onStagePlan: (List<StorageDuplicateMemberEntity>) -> Unit,
    onJumpToFolder: (String) -> Unit
) {
    val membersByGroup = remember(members) { members.groupBy { it.groupId } }
    var checkedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var confirmOver4Gb by remember { mutableStateOf(false) }

    val selectedMembers = remember(members, checkedIds) { members.filter { it.id in checkedIds } }

    Column(modifier = Modifier.fillMaxSize()) {
        if (selectedMembers.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已勾选 ${selectedMembers.size} 个重复项", modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        onStagePlan(selectedMembers)
                        checkedIds = emptySet()
                    }) { Text("存为计划") }
                    Button(onClick = {
                        val hasOver4G = groups.any { g ->
                            g.verificationLevel == DuplicateVerificationLevel.DETERMINISTIC_SAMPLE &&
                                membersByGroup[g.id].orEmpty().any { it.id in checkedIds }
                        }
                        if (hasOver4G) confirmOver4Gb = true else {
                            onDeleteSelected(selectedMembers)
                            checkedIds = emptySet()
                        }
                    }) {
                        Text("移入回收站")
                    }
                }
            }
        }

        if (groups.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("未发现重复文件（三阶段校验：大小 -> 抽样CRC -> SHA-256）", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                items(groups, key = { it.id }) { g ->
                    val grpMembers = membersByGroup[g.id].orEmpty()
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("重复组 · 单文件 ${HashUtils.formatSize(g.singleSizeBytes)} × ${g.count}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                Text("可省 ${HashUtils.formatSize(g.reclaimableBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            if (g.verificationLevel == DuplicateVerificationLevel.DETERMINISTIC_SAMPLE) {
                                Text(">4GB 超大文件：当前为多段确定性采样匹配，删除前请二次确认", style = MaterialTheme.typography.labelSmall, color = SemanticWarning)
                            }
                            grpMembers.forEach { m ->
                                val isChecked = m.id in checkedIds
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    Checkbox(
                                        checked = isChecked,
                                        enabled = !m.isProtected,
                                        onCheckedChange = { c ->
                                            checkedIds = if (c) checkedIds + m.id else checkedIds - m.id
                                        }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text(m.fileName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                            if (m.isProtected) {
                                                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(4.dp)) {
                                                    Text("结构保护 (${m.role.displayName})", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                                                }
                                            }
                                            m.collectionName?.let { cn ->
                                                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(4.dp)) {
                                                    Text("合集: $cn", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                                                }
                                            }
                                        }
                                        ClickablePathRow(
                                            path = m.filePath,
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
        }
    }

    if (confirmOver4Gb) {
        AlertDialog(
            onDismissRequest = { confirmOver4Gb = false },
            title = { Text("超大文件 (>4GB) 删除确认") },
            text = { Text("所选包含超过 4GB 的采样校验文件，确认移入回收站吗？（可通过回收站恢复）") },
            confirmButton = {
                Button(onClick = {
                    onDeleteSelected(selectedMembers)
                    checkedIds = emptySet()
                    confirmOver4Gb = false
                }, colors = ButtonDefaults.buttonColors(containerColor = SemanticDanger)) { Text("确认移入回收站") }
            },
            dismissButton = { TextButton(onClick = { confirmOver4Gb = false }) { Text("取消") } }
        )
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
                            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(onClick = { onBackup(apk) }) {
                                    Icon(Icons.Default.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("提取备份 APK")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
