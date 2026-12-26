package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.core.backend.HashUtils
import com.example.core.database.CollectionEntity
import com.example.core.database.CollectionMemberEntity
import com.example.core.database.EvidenceEntity
import com.example.core.database.TagEntity
import com.example.core.model.*
import com.example.ui.MainViewModel
import com.example.ui.components.BatchRenameDialog
import com.example.ui.components.BorderedToggleIconButton
import com.example.ui.components.ClickablePathRow
import com.example.ui.components.CollectionTypeBadge
import com.example.ui.components.ConfidencePill
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SemanticDanger
import com.example.ui.theme.SemanticWarning
import java.io.File

@Composable
fun CollectionsScreen(
    vm: MainViewModel,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTasks: () -> Unit,
    onOpenBatchRename: (List<FileNode>, String?) -> Unit = { _, _ -> },
    onJumpToFolder: (FileRef) -> Unit,
    onJumpToTransfer: () -> Unit
) {
    val collections by vm.activeCollections.collectAsState()
    val pendingCollections by vm.pendingCollections.collectAsState()
    val pendingCount by vm.pendingCount.collectAsState()
    val pendingIntakeCount by vm.pendingIntakeCount.collectAsState()
    val indexedCount by vm.indexedFileCount.collectAsState()
    val allTags by vm.allTags.collectAsState()
    val allCollectionTags by vm.allCollectionTags.collectAsState()
    val renamePresets by vm.renamePresets.collectAsState()
    val tasks by vm.taskQueue.tasks.collectAsState()
    val runningTaskCount = tasks.count { it.isRunning }

    val selectedCol by vm.selectedCollection.collectAsState()
    val selectedMembers by vm.selectedCollectionMembers.collectAsState()
    val selectedEvidences by vm.selectedCollectionEvidences.collectAsState()
    val selectedTags by vm.selectedCollectionTags.collectAsState()

    var filterType by remember { mutableStateOf<CollectionType?>(null) }
    var filterTagId by remember { mutableStateOf<Long?>(null) }
    var onlyLocked by remember { mutableStateOf(false) }
    var showPendingSheet by remember { mutableStateOf(false) }
    var renameCollectionMembers by remember { mutableStateOf<Pair<CollectionEntity, List<FileNode>>?>(null) }
    var mergeSourceCol by remember { mutableStateOf<CollectionEntity?>(null) }
    var reconnectTargetCol by remember { mutableStateOf<CollectionEntity?>(null) }

    val tagColIds = remember(allCollectionTags, filterTagId) {
        if (filterTagId == null) null
        else allCollectionTags.filter { it.tagId == filterTagId }.map { it.collectionId }.toSet()
    }

    val visibleCollectionIds = remember(collections) { collections.map { it.id }.toSet() }
    val filteredCollections = remember(collections, filterType, onlyLocked, tagColIds, visibleCollectionIds) {
        collections.filter { col ->
            val hideUnderUmbrella = col.parentCollectionId != null &&
                col.parentCollectionId in visibleCollectionIds &&
                filterType == null && filterTagId == null && !onlyLocked
            !hideUnderUmbrella &&
                (filterType == null || col.type == filterType) &&
                (!onlyLocked || col.status == CollectionStatus.LOCKED) &&
                (tagColIds == null || col.id in tagColIds)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Editorial Vault Header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            MaterialTheme.colorScheme.surface
                        )
                    )
                )
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("合集视图", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "${collections.size} 个合集受保护 · 已索引 $indexedCount 项",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    BorderedToggleIconButton(
                        checked = false,
                        onClick = { vm.startFullScan() },
                        icon = Icons.Default.DocumentScanner,
                        contentDescription = "扫描",
                        modifier = Modifier.testTag("scan_collections_button")
                    )
                    BorderedToggleIconButton(
                        checked = false,
                        onClick = onOpenSearch,
                        icon = Icons.Default.Search,
                        contentDescription = "搜索",
                        modifier = Modifier.testTag("open_search_button")
                    )
                    BadgedBox(
                        badge = {
                            if (runningTaskCount > 0) {
                                Badge { Text("$runningTaskCount") }
                            }
                        }
                    ) {
                        BorderedToggleIconButton(
                            checked = runningTaskCount > 0,
                            onClick = onOpenTasks,
                            icon = Icons.Default.PendingActions,
                            contentDescription = "任务队列",
                            modifier = Modifier.testTag("open_tasks_button")
                        )
                    }
                    BorderedToggleIconButton(
                        checked = false,
                        onClick = onOpenSettings,
                        icon = Icons.Default.Tune,
                        contentDescription = "设置",
                        modifier = Modifier.testTag("open_settings_button")
                    )
                }
            }
        }

        // Banners for Pending Confirmation & Pending Intake
        if (pendingCount > 0 || pendingIntakeCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (pendingCount > 0) {
                    ElevatedCard(
                        onClick = { showPendingSheet = true },
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier.weight(1f).testTag("pending_review_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.HelpOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("待确认 ($pendingCount)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text("点击查看证据并确认", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                if (pendingIntakeCount > 0) {
                    ElevatedCard(
                        onClick = onJumpToTransfer,
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                        modifier = Modifier.weight(1f).testTag("pending_intake_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.MoveToInbox, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("待归档 ($pendingIntakeCount)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text("接收文件等待处理", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }

        // Filter Chips (Type + Tags)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "all") {
                FilterChip(
                    selected = filterType == null && !onlyLocked && filterTagId == null,
                    onClick = { filterType = null; onlyLocked = false; filterTagId = null },
                    label = { Text("全部 (${collections.size})") }
                )
            }
            item(key = "locked") {
                FilterChip(
                    selected = onlyLocked,
                    onClick = { onlyLocked = !onlyLocked },
                    leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("已锁定") }
                )
            }
            items(CollectionType.entries.filter { it != CollectionType.UNKNOWN }, key = { it.name }) { type ->
                FilterChip(
                    selected = filterType == type,
                    onClick = { filterType = if (filterType == type) null else type },
                    label = { Text(type.displayName) }
                )
            }
            items(allTags, key = { "tag_${it.id}" }) { tag ->
                FilterChip(
                    selected = filterTagId == tag.id,
                    onClick = { filterTagId = if (filterTagId == tag.id) null else tag.id },
                    leadingIcon = { Icon(Icons.Default.Label, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(tag.name) }
                )
            }
        }

        if (filteredCollections.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_collection_empty_1797910827736),
                        contentDescription = "空合集插画",
                        modifier = Modifier.size(220.dp, 165.dp).clip(RoundedCornerShape(18.dp)),
                        contentScale = ContentScale.Crop
                    )
                    Text("尚未识别到合集", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "文件管理器会主动将漫画、音乐专辑、剧集、课程与压缩包识别为合集整体，绝不拆散内部文件。\n请先授予存储权限或 SAF 目录树，再点击开始扫描。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { vm.startFullScan() },
                            modifier = Modifier.testTag("empty_scan_button")
                        ) {
                            Icon(Icons.Default.Radar, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("立即扫描")
                        }
                        OutlinedButton(onClick = onOpenSettings) {
                            Text("授权目录 / SAF")
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filteredCollections, key = { it.id }) { col ->
                    CollectionCard(
                        col = col,
                        onClick = { vm.selectCollection(col.id) },
                        onToggleLock = { vm.toggleLockCollection(col) }
                    )
                }
            }
        }
    }

    // Collection Detail Modal Sheet
    selectedCol?.let { col ->
        CollectionDetailDialog(
            col = col,
            members = selectedMembers,
            evidences = selectedEvidences,
            tags = selectedTags,
            onDismiss = { vm.selectCollection(null) },
            onToggleLock = { vm.toggleLockCollection(col) },
            onToggleNomedia = {
                vm.toggleNomedia(FileRef(col.backendType, col.sourcePath, col.sourceUri, col.volumeId))
            },
            onOpenInBrowser = {
                vm.selectCollection(null)
                val target = if (col.sourceType == CollectionSourceType.FOLDER) {
                    FileRef(col.backendType, col.sourcePath, col.sourceUri, col.volumeId)
                } else {
                    FileRef(col.backendType, File(col.sourcePath).parent ?: col.sourcePath, col.sourceUri, col.volumeId)
                }
                onJumpToFolder(target)
            },
            onSplit = { vm.splitCollection(col) },
            onAddTag = { name, dim -> vm.addTagToCollection(col.id, name, dim) },
            onRemoveTag = { tagId -> vm.removeTagFromCollection(col.id, tagId) },
            onRequestMerge = { mergeSourceCol = col },
            onRequestReconnect = { reconnectTargetCol = col },
            onOpenMember = { m ->
                val f = File(m.filePath)
                if (f.exists() && !m.isVirtualEntry) {
                    vm.openNodePreview(
                        FileNode(
                            ref = FileRef(col.backendType, m.filePath, m.fileUri),
                            parentPath = f.parent ?: "",
                            name = m.fileName,
                            isDirectory = false,
                            size = m.size,
                            modified = f.lastModified(),
                            mimeType = m.mimeType,
                            collectionId = col.id,
                            collectionName = col.name
                        )
                    )
                } else {
                    vm.emitMessage("虚拟压缩包条目请在文件管理器打开原包浏览或单文件提取")
                }
            },
            onBatchRenameMembers = {
                val nodes = selectedMembers.filter { !it.isVirtualEntry }.mapNotNull { m ->
                    val f = File(m.filePath)
                    if (!f.exists()) null else FileNode(
                        ref = FileRef(BackendType.LOCAL, f.absolutePath),
                        parentPath = f.parent ?: "",
                        name = f.name,
                        isDirectory = false,
                        size = f.length(),
                        modified = f.lastModified(),
                        mimeType = m.mimeType,
                        collectionId = col.id,
                        collectionName = col.name
                    )
                }
                if (nodes.isNotEmpty()) {
                    vm.selectCollection(null)
                    onOpenBatchRename(nodes, col.name)
                } else {
                    vm.emitMessage("仅物理文件夹合集支持成员批量更名")
                }
            },
            onDeleteCollection = {
                val f = File(col.sourcePath)
                if (f.exists()) {
                    vm.deleteToTrash(
                        listOf(
                            FileNode(
                                ref = FileRef(col.backendType, col.sourcePath, col.sourceUri),
                                parentPath = f.parent ?: "",
                                name = col.name,
                                isDirectory = col.sourceType == CollectionSourceType.FOLDER,
                                size = col.totalSize,
                                modified = col.updatedAt,
                                mimeType = "vnd.android.document/directory",
                                collectionId = col.id,
                                collectionName = col.name
                            )
                        )
                    )
                    vm.selectCollection(null)
                }
            }
        )
    }

    if (showPendingSheet) {
        PendingReviewDialog(
            pending = pendingCollections,
            onConfirm = { col, type -> vm.confirmCollection(col, type) },
            onReject = { col, global -> vm.rejectCollection(col, global) },
            onOpenFolder = { col ->
                showPendingSheet = false
                val target = if (col.sourceType == CollectionSourceType.FOLDER) {
                    FileRef(col.backendType, col.sourcePath, col.sourceUri, col.volumeId)
                } else {
                    FileRef(col.backendType, File(col.sourcePath).parent ?: col.sourcePath, col.sourceUri, col.volumeId)
                }
                onJumpToFolder(target)
            },
            onDismiss = { showPendingSheet = false }
        )
    }

    renameCollectionMembers?.let { (col, nodes) ->
        BatchRenameDialog(
            nodes = nodes,
            collectionName = col.name,
            presets = renamePresets,
            preloadMeta = vm::preloadBatchRenameMeta,
            buildPreview = vm::previewBatchRename,
            onSavePreset = vm::saveRenamePreset,
            onDeletePreset = vm::deleteRenamePreset,
            onExecute = vm::executeBatchRename,
            onDismiss = { renameCollectionMembers = null }
        )
    }

    mergeSourceCol?.let { src ->
        val others = collections.filter { it.id != src.id }
        AlertDialog(
            onDismissRequest = { mergeSourceCol = null },
            title = { Text("将「${src.name}」合并入...") },
            text = {
                if (others.isEmpty()) {
                    Text("暂无其他可合并的目标合集")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(others, key = { it.id }) { target ->
                            OutlinedCard(
                                onClick = {
                                    vm.mergeCollections(src, target)
                                    mergeSourceCol = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(target.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    CollectionTypeBadge(target.type)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { mergeSourceCol = null }) { Text("取消") } }
        )
    }

    reconnectTargetCol?.let { col ->
        var newPath by remember { mutableStateOf(col.sourcePath) }
        AlertDialog(
            onDismissRequest = { reconnectTargetCol = null },
            title = { Text("重连失联合集「${col.name}」") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("输入移动后的新文件夹或压缩包完整路径：", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = newPath,
                        onValueChange = { newPath = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.reconnectMissingCollection(col, newPath)
                    reconnectTargetCol = null
                }) { Text("重连") }
            },
            dismissButton = { TextButton(onClick = { reconnectTargetCol = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun CollectionCard(
    col: CollectionEntity,
    onClick: () -> Unit,
    onToggleLock: () -> Unit
) {
    val ctx = LocalContext.current
    ElevatedCard(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().testTag("collection_card_${col.id}")
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (col.coverPath != null && File(col.coverPath).exists()) {
                    AsyncImage(
                        model = ImageRequest.Builder(ctx)
                            .data(File(col.coverPath))
                            .size(200)
                            .crossfade(true)
                            .build(),
                        contentDescription = "${col.name} 封面",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = when (col.type) {
                            CollectionType.COMIC -> Icons.Default.MenuBook
                            CollectionType.ALBUM -> Icons.Default.Album
                            CollectionType.SERIES -> Icons.Default.Movie
                            CollectionType.COURSE, CollectionType.PROJECT -> Icons.Default.Workspaces
                            CollectionType.ARCHIVE -> Icons.Default.FolderZip
                            else -> Icons.Default.Collections
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        col.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (col.status == CollectionStatus.MISSING) {
                        Surface(color = SemanticDanger.copy(alpha = 0.14f), shape = RoundedCornerShape(6.dp)) {
                            Text("失联", color = SemanticDanger, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CollectionTypeBadge(col.type)
                    ConfidencePill(col.confidence)
                    col.sourceLabel?.let { src ->
                        Text(src, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    "${col.memberCount} 个成员 · ${HashUtils.formatSize(col.totalSize)} · ${if (col.sourceType == CollectionSourceType.ARCHIVE) "压缩包虚拟合集" else "文件夹合集"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onToggleLock, modifier = Modifier.testTag("lock_collection_${col.id}")) {
                Icon(
                    imageVector = if (col.status == CollectionStatus.LOCKED) Icons.Default.Lock else Icons.Outlined.LockOpen,
                    contentDescription = if (col.status == CollectionStatus.LOCKED) "已锁定保护" else "点击锁定保护",
                    tint = if (col.status == CollectionStatus.LOCKED) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CollectionDetailDialog(
    col: CollectionEntity,
    members: List<CollectionMemberEntity>,
    evidences: List<EvidenceEntity>,
    tags: List<TagEntity>,
    onDismiss: () -> Unit,
    onToggleLock: () -> Unit,
    onToggleNomedia: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onSplit: () -> Unit,
    onAddTag: (String, TagDimension) -> Unit,
    onRemoveTag: (Long) -> Unit,
    onRequestMerge: () -> Unit,
    onRequestReconnect: () -> Unit,
    onOpenMember: (CollectionMemberEntity) -> Unit,
    onBatchRenameMembers: () -> Unit,
    onDeleteCollection: () -> Unit
) {
    var newTagName by remember { mutableStateOf("") }
    val existingTagNames = remember(tags) { tags.map { it.name }.toSet() }
    val statusPresets = listOf("未读", "进行中", "已完成", "搁置")
    val quickPresets = listOf("收藏", "常用", "重要", "待整理")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(col.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${col.type.displayName} · ${col.memberCount} 成员 · ${HashUtils.formatSize(col.totalSize)}", style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = onToggleLock) {
                    Icon(
                        if (col.status == CollectionStatus.LOCKED) Icons.Default.Lock else Icons.Outlined.LockOpen,
                        contentDescription = "锁定开关",
                        tint = if (col.status == CollectionStatus.LOCKED) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "path") {
                    ClickablePathRow(
                        path = col.sourcePath,
                        isDirectory = col.sourceType == CollectionSourceType.FOLDER,
                        onOpenPath = { onOpenInBrowser() }
                    )
                }
                if (col.status == CollectionStatus.MISSING) {
                    item(key = "reconnect") {
                        Button(onClick = onRequestReconnect, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Link, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("重连失联路径")
                        }
                    }
                }
                item(key = "tags_editor") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("标签标记（方便按进度或用途筛选，点选即可添加/移除）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (tags.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(tags, key = { it.id }) { tag ->
                                    InputChip(
                                        selected = true,
                                        onClick = { onRemoveTag(tag.id) },
                                        label = { Text(tag.name) },
                                        trailingIcon = { Icon(Icons.Default.Close, contentDescription = "移除标签", modifier = Modifier.size(14.dp)) }
                                    )
                                }
                            }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(statusPresets, key = { "st_$it" }) { label ->
                                val active = label in existingTagNames
                                FilterChip(
                                    selected = active,
                                    onClick = {
                                        val hit = tags.firstOrNull { it.name == label }
                                        if (hit != null) onRemoveTag(hit.id) else onAddTag(label, TagDimension.STATUS)
                                    },
                                    label = { Text(label) }
                                )
                            }
                            items(quickPresets, key = { "qk_$it" }) { label ->
                                val active = label in existingTagNames
                                FilterChip(
                                    selected = active,
                                    onClick = {
                                        val hit = tags.firstOrNull { it.name == label }
                                        if (hit != null) onRemoveTag(hit.id) else onAddTag(label, TagDimension.THEME)
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = newTagName,
                                onValueChange = { newTagName = it },
                                placeholder = { Text("自定义标签（如：毕业设计 / 必看）") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(onClick = {
                                onAddTag(newTagName, TagDimension.CUSTOM)
                                newTagName = ""
                            }) { Text("添加") }
                        }
                    }
                }
                item(key = "actions") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = onOpenInBrowser, modifier = Modifier.weight(1f)) {
                            Text("定位目录", maxLines = 1)
                        }
                        OutlinedButton(onClick = onBatchRenameMembers, modifier = Modifier.weight(1f)) {
                            Text("批量更名", maxLines = 1)
                        }
                        OutlinedButton(onClick = onRequestMerge, modifier = Modifier.weight(1f)) {
                            Text("合并", maxLines = 1)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        if (col.sourceType == CollectionSourceType.FOLDER) {
                            OutlinedButton(onClick = onToggleNomedia, modifier = Modifier.weight(1f)) {
                                Text(".nomedia", maxLines = 1)
                            }
                        }
                        OutlinedButton(onClick = onSplit, modifier = Modifier.weight(1f)) {
                            Text("拆分", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onDeleteCollection,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = SemanticDanger),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("回收站", maxLines = 1)
                        }
                    }
                }
                if (evidences.isNotEmpty()) {
                    item(key = "ev_header") {
                        Text("识别证据 (${(col.confidence * 100).toInt()}%)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    items(evidences, key = { "ev_${it.id}_${it.ruleId}" }) { ev ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("• ${ev.description}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            Text("+${(ev.weight * 100).toInt()}%", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                item(key = "mem_header") {
                    Text("成员列表 (${members.size})", style = MaterialTheme.typography.titleSmall)
                }
                items(members.take(100), key = { it.id }) { m ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onOpenMember(m) }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            m.fileName,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (m.role != MemberRole.MEMBER) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier.padding(horizontal = 4.dp)
                            ) {
                                Text(m.role.displayName, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                            }
                        }
                        Text(HashUtils.formatSize(m.size), fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun PendingReviewDialog(
    pending: List<CollectionEntity>,
    onConfirm: (CollectionEntity, CollectionType?) -> Unit,
    onReject: (CollectionEntity, Boolean) -> Unit,
    onOpenFolder: (CollectionEntity) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("待确认合集 (${pending.size})") },
        text = {
            if (pending.isEmpty()) {
                Text("当前没有待确认项。")
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(pending, key = { it.id }) { col ->
                        var chosenType by remember(col.id) { mutableStateOf(col.type) }
                        var showTypes by remember { mutableStateOf(false) }
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(col.name, style = MaterialTheme.typography.titleSmall)
                                ClickablePathRow(
                                    path = col.sourcePath,
                                    isDirectory = col.sourceType == CollectionSourceType.FOLDER,
                                    onOpenPath = { onOpenFolder(col) }
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ConfidencePill(col.confidence)
                                    Box {
                                        FilterChip(
                                            selected = true,
                                            onClick = { showTypes = true },
                                            label = { Text("类型: ${chosenType.displayName} ▾") }
                                        )
                                        DropdownMenu(expanded = showTypes, onDismissRequest = { showTypes = false }) {
                                            CollectionType.entries.filter { it != CollectionType.UNKNOWN }.forEach { t ->
                                                DropdownMenuItem(
                                                    text = { Text(t.displayName) },
                                                    onClick = { chosenType = t; showTypes = false }
                                                )
                                            }
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { onConfirm(col, chosenType) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("确认合集")
                                    }
                                    OutlinedButton(
                                        onClick = { onReject(col, false) },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SemanticWarning),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("否定并抑制")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        }
    )
}
