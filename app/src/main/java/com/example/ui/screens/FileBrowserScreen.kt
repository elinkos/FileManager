package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.core.backend.HashUtils
import com.example.core.model.*
import com.example.core.resolver.MetadataSampler
import com.example.ui.MainViewModel
import com.example.ui.components.BatchRenameDialog
import com.example.ui.components.BorderedToggleIconButton
import com.example.ui.components.CollectionTypeBadge
import com.example.ui.components.PathFormatter
import com.example.ui.components.ScrollableBreadcrumbBar
import com.example.ui.theme.MonoFontFamily
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun FileBrowserScreen(
    vm: MainViewModel,
    onPickFileResult: ((FileNode) -> Unit)? = null,
    onOpenSafTreePicker: () -> Unit,
    onOpenBatchRename: (List<FileNode>) -> Unit = {},
    onJumpToAuditDuplicates: () -> Unit = {},
    onJumpToTransfer: () -> Unit = {}
) {
    val tabs by vm.tabs.collectAsState()
    val activeTabIndex by vm.activeTabIndex.collectAsState()
    val dualPane by vm.dualPaneEnabled.collectAsState()
    val activePane by vm.activePane.collectAsState()
    val secondaryRef by vm.secondaryRef.collectAsState()
    val tabEntries by vm.tabEntries.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val clipboard by vm.clipboard.collectAsState()
    val bookmarks by vm.bookmarks.collectAsState()
    val lastRenameBatch by vm.lastRenameBatch.collectAsState()
    val renamePresets by vm.renamePresets.collectAsState()
    val archivePasswords by vm.archivePasswords.collectAsState()

    val pagerState = rememberPagerState(initialPage = activeTabIndex, pageCount = { tabs.size })
    val scope = rememberCoroutineScope()

    LaunchedEffect(activeTabIndex) {
        if (activeTabIndex in tabs.indices && pagerState.currentPage != activeTabIndex) {
            pagerState.animateScrollToPage(activeTabIndex)
        }
    }
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != activeTabIndex && pagerState.currentPage in tabs.indices) {
            vm.selectTab(pagerState.currentPage)
        }
    }

    val currentTab = tabs.getOrNull(activeTabIndex)
    val selectedNodes = remember(currentTab, tabEntries) { vm.selectedNodesInActiveTab() }

    BackHandler(enabled = (currentTab?.selectedKeys?.isNotEmpty() == true) || (currentTab?.canGoUp == true)) {
        if (currentTab?.selectedKeys?.isNotEmpty() == true) {
            vm.clearSelection()
        } else {
            vm.navigateUp(inSecondary = false)
        }
    }

    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showCompressDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameTargetNodes by remember { mutableStateOf<List<FileNode>>(emptyList()) }
    var showMarkCollectionNode by remember { mutableStateOf<FileNode?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Multi-Tab Strip + Primary Toolbar
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(tabs.size, key = { tabs[it].id }) { idx ->
                            val t = tabs[idx]
                            val isSelected = idx == activeTabIndex
                            InputChip(
                                selected = isSelected,
                                onClick = {
                                    vm.selectTab(idx)
                                    scope.launch { pagerState.animateScrollToPage(idx) }
                                },
                                label = {
                                    Text(
                                        t.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(end = if (isSelected && tabs.size > 1) 4.dp else 0.dp)
                                    )
                                },
                                // Only show close (×) on the ACTIVE tab so tapping other tabs NEVER accidentally closes them
                                trailingIcon = if (isSelected && tabs.size > 1) {
                                    {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(26.dp)
                                                .clip(RoundedCornerShape(13.dp))
                                                .clickable { vm.closeTab(idx) }
                                        ) {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "关闭当前标签",
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                } else null
                            )
                        }
                        item(key = "add_tab") {
                            BorderedToggleIconButton(
                                checked = false,
                                onClick = { vm.openNewTab() },
                                icon = Icons.Default.Add,
                                contentDescription = "新建标签页"
                            )
                        }
                    }

                    // Bordered toolbar toggles so clickable & active states are unmistakable
                    BorderedToggleIconButton(
                        checked = selectedNodes.isNotEmpty(),
                        onClick = {
                            val targets = if (selectedNodes.isNotEmpty()) selectedNodes
                            else currentTab?.let { tabEntries[it.id].orEmpty() }.orEmpty()
                            onOpenBatchRename(targets)
                        },
                        icon = Icons.Default.DriveFileRenameOutline,
                        contentDescription = "批量更名",
                        modifier = Modifier.testTag("toolbar_batch_rename_button")
                    )
                    Spacer(Modifier.width(4.dp))
                    BorderedToggleIconButton(
                        checked = prefs.showHiddenFiles,
                        onClick = { vm.toggleShowHiddenFiles() },
                        icon = if (prefs.showHiddenFiles) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        contentDescription = "显示隐藏文件",
                        modifier = Modifier.testTag("toggle_hidden_files_button")
                    )
                    Spacer(Modifier.width(4.dp))
                    BorderedToggleIconButton(
                        checked = dualPane,
                        onClick = { vm.toggleDualPane() },
                        icon = Icons.Default.ViewSidebar,
                        contentDescription = "双栏模式",
                        modifier = Modifier.testTag("toggle_dual_pane_button")
                    )

                    Spacer(Modifier.width(4.dp))
                    Box {
                        BorderedToggleIconButton(
                            checked = showMoreMenu,
                            onClick = { showMoreMenu = true },
                            icon = Icons.Default.MoreVert,
                            contentDescription = "更多"
                        )
                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("批量更名") },
                                leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, contentDescription = null) },
                                onClick = {
                                    showMoreMenu = false
                                    val targets = if (selectedNodes.isNotEmpty()) selectedNodes
                                    else currentTab?.let { tabEntries[it.id].orEmpty() }.orEmpty()
                                    onOpenBatchRename(targets)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("查找相同文件") },
                                leadingIcon = { Icon(Icons.Default.FileCopy, contentDescription = null) },
                                onClick = { showMoreMenu = false; onJumpToAuditDuplicates() }
                            )
                            DropdownMenuItem(
                                text = { Text("新建文件夹") },
                                leadingIcon = { Icon(Icons.Default.CreateNewFolder, contentDescription = null) },
                                onClick = { showMoreMenu = false; showNewFolderDialog = true }
                            )
                            DropdownMenuItem(
                                text = { Text("视图: ${currentTab?.viewMode?.displayName ?: "列表"}") },
                                leadingIcon = { Icon(Icons.Default.GridView, contentDescription = null) },
                                onClick = { showMoreMenu = false; vm.cycleViewMode() }
                            )
                            DropdownMenuItem(
                                text = { Text("排序: ${currentTab?.sortField?.displayName ?: ""}") },
                                leadingIcon = { Icon(Icons.Default.Sort, contentDescription = null) },
                                onClick = { showMoreMenu = false; showSortMenu = true }
                            )
                            DropdownMenuItem(
                                text = { Text("授权外部目录") },
                                leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                                onClick = { showMoreMenu = false; onOpenSafTreePicker() }
                            )
                            currentTab?.currentRef?.let { ref ->
                                DropdownMenuItem(
                                    text = { Text("切换 .nomedia") },
                                    leadingIcon = { Icon(Icons.Default.HideImage, contentDescription = null) },
                                    onClick = { showMoreMenu = false; vm.toggleNomedia(ref) }
                                )
                                DropdownMenuItem(
                                    text = { Text("固定书签") },
                                    leadingIcon = { Icon(Icons.Default.BookmarkAdd, contentDescription = null) },
                                    onClick = { showMoreMenu = false; vm.addBookmark(ref) }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("导出清单 TXT") },
                                leadingIcon = { Icon(Icons.Default.Description, contentDescription = null) },
                                onClick = { showMoreMenu = false; vm.exportDirectoryManifest(asCsv = false) }
                            )
                            DropdownMenuItem(
                                text = { Text("导出清单 CSV") },
                                leadingIcon = { Icon(Icons.Default.TableChart, contentDescription = null) },
                                onClick = { showMoreMenu = false; vm.exportDirectoryManifest(asCsv = true) }
                            )
                            if (lastRenameBatch != null) {
                                DropdownMenuItem(
                                    text = { Text("撤销更名") },
                                    leadingIcon = { Icon(Icons.Default.Undo, contentDescription = null) },
                                    onClick = { showMoreMenu = false; vm.undoLastRename() }
                                )
                            }
                        }
                    }
                }

                // Quick Status & Bookmarks Strip
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (prefs.showHiddenFiles) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                "隐藏文件已显示",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(bookmarks.take(8), key = { it.id }) { bm ->
                            AssistChip(
                                onClick = {
                                    vm.navigateTo(FileRef(bm.backendType, bm.path, bm.uri), inSecondary = dualPane && activePane == 1)
                                },
                                label = { Text(bm.title, maxLines = 1) },
                                leadingIcon = {
                                    Icon(
                                        if (bm.isPinned) Icons.Default.Bookmark else Icons.Default.History,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }

        // Clipboard Bar
        if (!clipboard.isEmpty) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "剪贴板: ${clipboard.items.size} 项 (${if (clipboard.isCut) "移动" else "复制"})",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { vm.pasteClipboard() },
                        modifier = Modifier.testTag("paste_clipboard_button")
                    ) {
                        Text("粘贴到当前栏")
                    }
                    IconButton(onClick = { vm.clearClipboard() }) {
                        Icon(Icons.Default.Close, contentDescription = "清空剪贴板")
                    }
                }
            }
        }

        // Selection Action Bar
        if (selectedNodes.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        Text(
                            "已选 ${selectedNodes.size}",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        )
                    }
                    item { OutlinedButton(onClick = { vm.selectAll() }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp), modifier = Modifier.height(34.dp)) { Text("全选", style = MaterialTheme.typography.labelMedium) } }
                    item { OutlinedButton(onClick = { vm.invertSelection() }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp), modifier = Modifier.height(34.dp)) { Text("反选", style = MaterialTheme.typography.labelMedium) } }
                    item { OutlinedButton(onClick = { vm.copyToClipboard(selectedNodes, false) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp), modifier = Modifier.height(34.dp)) { Text("复制", style = MaterialTheme.typography.labelMedium) } }
                    item { OutlinedButton(onClick = { vm.copyToClipboard(selectedNodes, true) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp), modifier = Modifier.height(34.dp)) { Text("剪切", style = MaterialTheme.typography.labelMedium) } }
                    item {
                        FilledTonalButton(
                            onClick = {
                                onOpenBatchRename(selectedNodes)
                                vm.clearSelection()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            modifier = Modifier.height(34.dp)
                        ) { Text("批量更名", style = MaterialTheme.typography.labelMedium) }
                    }
                    item { OutlinedButton(onClick = { showCompressDialog = true }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp), modifier = Modifier.height(34.dp)) { Text("压缩", style = MaterialTheme.typography.labelMedium) } }
                    item {
                        OutlinedButton(
                            onClick = {
                                vm.stageNodesForLocalSend(selectedNodes)
                                vm.clearSelection()
                                onJumpToTransfer()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            modifier = Modifier.height(34.dp)
                        ) { Text("快传", style = MaterialTheme.typography.labelMedium) }
                    }
                    item { OutlinedButton(onClick = { vm.deleteToTrash(selectedNodes) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp), modifier = Modifier.height(34.dp)) { Text("回收站", style = MaterialTheme.typography.labelMedium) } }
                    item {
                        IconButton(onClick = { vm.clearSelection() }) {
                            Icon(Icons.Default.Close, contentDescription = "取消选择")
                        }
                    }
                }
            }
        }

        // Main Browser Content (Single or Dual-Pane)
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val isWide = maxWidth >= 680.dp
            if (!dualPane) {
                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { pageIdx ->
                    val tab = tabs[pageIdx]
                    val entries = tabEntries[tab.id].orEmpty()
                    PaneContent(
                        tabState = tab,
                        entries = entries,
                        isActivePane = true,
                        showCreatedDate = prefs.showFileCreatedDate,
                        onFocusPane = {},
                        onNavigateUp = { vm.navigateUp(false) },
                        onClickNode = { node ->
                            if (tab.selectedKeys.isNotEmpty()) {
                                vm.toggleSelect(node.ref.path)
                            } else if (onPickFileResult != null && !node.isDirectory) {
                                onPickFileResult(node)
                            } else {
                                vm.openNodePreview(node)
                            }
                        },
                        onLongClickNode = { node ->
                            if (tab.selectedKeys.isNotEmpty()) vm.selectRangeTo(node.ref.path)
                            else vm.toggleSelect(node.ref.path)
                        },
                        onRequestFolderSize = { vm.computeFolderSizeOnDemand(it) },
                        onRequestMarkCollection = { showMarkCollectionNode = it },
                        onRequestNomedia = { vm.toggleNomedia(it.ref) },
                        onRequestDetails = { vm.openNodeDetails(it) },
                        onNavigateToPath = { path -> vm.navigateTo(FileRef(BackendType.LOCAL, path), false) },
                        onCopyPath = { vm.emitMessage("已复制路径") },
                        getScrollPos = { vm.getScrollPosition(tab.id, tab.currentRef.path) },
                        saveScrollPos = { i, o -> vm.saveScrollPosition(tab.id, tab.currentRef.path, i, o) },
                        onLoadThumbnail = vm::loadThumbnail
                    )
                }
            } else {
                val primaryTab = currentTab ?: tabs.first()
                val primaryEntries = tabEntries[primaryTab.id].orEmpty()
                val secondaryEntries = tabEntries["__secondary__"].orEmpty()
                val secondaryTab = BrowserTabState(
                    id = "__secondary__",
                    title = secondaryRef.path.substringAfterLast('/'),
                    currentRef = secondaryRef,
                    viewMode = BrowserViewMode.COMPACT
                )

                if (isWide) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        PaneContent(
                            tabState = primaryTab,
                            entries = primaryEntries,
                            isActivePane = activePane == 0,
                            showCreatedDate = prefs.showFileCreatedDate,
                            onFocusPane = { vm.setActivePane(0) },
                            onNavigateUp = { vm.navigateUp(false) },
                            onClickNode = { node ->
                                vm.setActivePane(0)
                                if (node.isDirectory) vm.navigateTo(node.ref, false) else vm.openNodePreview(node)
                            },
                            onLongClickNode = { vm.setActivePane(0); vm.toggleSelect(it.ref.path) },
                            onRequestFolderSize = { vm.computeFolderSizeOnDemand(it) },
                            onRequestMarkCollection = { showMarkCollectionNode = it },
                            onRequestNomedia = { vm.toggleNomedia(it.ref) },
                            onRequestDetails = { vm.openNodeDetails(it) },
                            onNavigateToPath = { path -> vm.navigateTo(FileRef(BackendType.LOCAL, path), false) },
                            onCopyPath = { vm.emitMessage("已复制路径") },
                            getScrollPos = { vm.getScrollPosition(primaryTab.id, primaryTab.currentRef.path) },
                            saveScrollPos = { i, o -> vm.saveScrollPosition(primaryTab.id, primaryTab.currentRef.path, i, o) },
                            onLoadThumbnail = vm::loadThumbnail,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        VerticalDivider()
                        PaneContent(
                            tabState = secondaryTab,
                            entries = secondaryEntries,
                            isActivePane = activePane == 1,
                            showCreatedDate = false,
                            onFocusPane = { vm.setActivePane(1) },
                            onNavigateUp = { vm.navigateUp(true) },
                            onClickNode = { node ->
                                vm.setActivePane(1)
                                if (node.isDirectory) vm.navigateTo(node.ref, true) else vm.openNodePreview(node)
                            },
                            onLongClickNode = { vm.setActivePane(1) },
                            onRequestFolderSize = {},
                            onRequestMarkCollection = { showMarkCollectionNode = it },
                            onRequestNomedia = { vm.toggleNomedia(it.ref) },
                            onRequestDetails = { vm.openNodeDetails(it) },
                            onNavigateToPath = { path -> vm.navigateTo(FileRef(BackendType.LOCAL, path), true) },
                            onCopyPath = { vm.emitMessage("已复制路径") },
                            getScrollPos = { vm.getScrollPosition("__secondary__", secondaryTab.currentRef.path) },
                            saveScrollPos = { i, o -> vm.saveScrollPosition("__secondary__", secondaryTab.currentRef.path, i, o) },
                            onLoadThumbnail = vm::loadThumbnail,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        PaneContent(
                            tabState = primaryTab,
                            entries = primaryEntries,
                            isActivePane = activePane == 0,
                            showCreatedDate = prefs.showFileCreatedDate,
                            onFocusPane = { vm.setActivePane(0) },
                            onNavigateUp = { vm.navigateUp(false) },
                            onClickNode = { node ->
                                vm.setActivePane(0)
                                if (node.isDirectory) vm.navigateTo(node.ref, false) else vm.openNodePreview(node)
                            },
                            onLongClickNode = { vm.setActivePane(0); vm.toggleSelect(it.ref.path) },
                            onRequestFolderSize = { vm.computeFolderSizeOnDemand(it) },
                            onRequestMarkCollection = { showMarkCollectionNode = it },
                            onRequestNomedia = { vm.toggleNomedia(it.ref) },
                            onRequestDetails = { vm.openNodeDetails(it) },
                            onNavigateToPath = { path -> vm.navigateTo(FileRef(BackendType.LOCAL, path), false) },
                            onCopyPath = { vm.emitMessage("已复制路径") },
                            getScrollPos = { vm.getScrollPosition(primaryTab.id, primaryTab.currentRef.path) },
                            saveScrollPos = { i, o -> vm.saveScrollPosition(primaryTab.id, primaryTab.currentRef.path, i, o) },
                            onLoadThumbnail = vm::loadThumbnail,
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                        HorizontalDivider(thickness = 2.dp)
                        PaneContent(
                            tabState = secondaryTab,
                            entries = secondaryEntries,
                            isActivePane = activePane == 1,
                            showCreatedDate = false,
                            onFocusPane = { vm.setActivePane(1) },
                            onNavigateUp = { vm.navigateUp(true) },
                            onClickNode = { node ->
                                vm.setActivePane(1)
                                if (node.isDirectory) vm.navigateTo(node.ref, true) else vm.openNodePreview(node)
                            },
                            onLongClickNode = { vm.setActivePane(1) },
                            onRequestFolderSize = {},
                            onRequestMarkCollection = { showMarkCollectionNode = it },
                            onRequestNomedia = { vm.toggleNomedia(it.ref) },
                            onRequestDetails = { vm.openNodeDetails(it) },
                            onNavigateToPath = { path -> vm.navigateTo(FileRef(BackendType.LOCAL, path), true) },
                            onCopyPath = { vm.emitMessage("已复制路径") },
                            getScrollPos = { vm.getScrollPosition("__secondary__", secondaryTab.currentRef.path) },
                            saveScrollPos = { i, o -> vm.saveScrollPosition("__secondary__", secondaryTab.currentRef.path, i, o) },
                            onLoadThumbnail = vm::loadThumbnail,
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                    }
                }
            }
        }
    }

    // Dialogs
    if (showNewFolderDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("新建文件夹") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text("输入文件夹名称（支持 .开头隐藏文件夹）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("new_folder_input")
                )
            },
            confirmButton = {
                Button(onClick = { vm.createNewFolder(name); showNewFolderDialog = false }) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("取消") }
            }
        )
    }

    if (showSortMenu && currentTab != null) {
        AlertDialog(
            onDismissRequest = { showSortMenu = false },
            title = { Text("排序与目录规则") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("目录置顶", modifier = Modifier.weight(1f))
                        Switch(checked = prefs.foldersFirst, onCheckedChange = { vm.setFoldersFirst(it) })
                    }
                    HorizontalDivider()
                    SortField.entries.forEach { field ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val asc = if (currentTab.sortField == field) !currentTab.sortAscending else true
                                    vm.updateTabSort(field, asc)
                                    showSortMenu = false
                                }
                                .padding(vertical = 8.dp)
                        ) {
                            RadioButton(selected = currentTab.sortField == field, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Text(field.displayName, modifier = Modifier.weight(1f))
                            if (currentTab.sortField == field) {
                                Text(if (currentTab.sortAscending) "升序 ↑" else "降序 ↓", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSortMenu = false }) { Text("关闭") } }
        )
    }

    if (showCompressDialog) {
        var zipName by remember { mutableStateOf("archive_${System.currentTimeMillis() % 10000}") }
        var format by remember { mutableStateOf(ArchiveFormat.ZIP) }
        var level by remember { mutableStateOf(ZipCompressionLevel.NORMAL) }
        var password by remember { mutableStateOf("") }
        var savePwToVault by remember { mutableStateOf(true) }
        var splitMb by remember { mutableStateOf("") }
        var includeHidden by remember { mutableStateOf(prefs.showHiddenFiles) }

        AlertDialog(
            onDismissRequest = { showCompressDialog = false },
            title = { Text("高级打包压缩") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = zipName,
                        onValueChange = { zipName = it },
                        label = { Text("压缩包文件名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ArchiveFormat.entries, key = { it.name }) { fmt ->
                            FilterChip(
                                selected = format == fmt,
                                onClick = { format = fmt },
                                label = { Text(fmt.displayName) }
                            )
                        }
                    }
                    if (format == ArchiveFormat.ZIP) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(ZipCompressionLevel.entries, key = { it.name }) { lvl ->
                                FilterChip(
                                    selected = level == lvl,
                                    onClick = { level = lvl },
                                    label = { Text(lvl.displayName) }
                                )
                            }
                        }
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("AES-256 加密密码（可选）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (archivePasswords.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(archivePasswords.take(6), key = { it.id }) { pw ->
                                    AssistChip(
                                        onClick = { password = pw.password },
                                        label = { Text("用: ${pw.label}", maxLines = 1) }
                                    )
                                }
                            }
                        }
                        if (password.isNotEmpty() && archivePasswords.none { it.password == password }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = savePwToVault, onCheckedChange = { savePwToVault = it })
                                Text("将新密码存入密码本", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        OutlinedTextField(
                            value = splitMb,
                            onValueChange = { splitMb = it },
                            label = { Text("分卷大小 MB（0 或留空不分卷）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = includeHidden, onCheckedChange = { includeHidden = it })
                        Text("包含 . 开头隐藏文件", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.compressNodes(
                        selectedNodes,
                        ArchivePackOptions(
                            archiveName = zipName,
                            format = format,
                            level = level,
                            password = password.takeIf { it.isNotEmpty() },
                            splitSizeMb = splitMb.toIntOrNull() ?: 0,
                            includeHidden = includeHidden
                        ),
                        savePasswordLabel = if (password.isNotEmpty() && savePwToVault) zipName else null
                    )
                    showCompressDialog = false
                }) { Text("开始打包") }
            },
            dismissButton = { TextButton(onClick = { showCompressDialog = false }) { Text("取消") } }
        )
    }

    if (showRenameDialog && renameTargetNodes.isNotEmpty()) {
        BatchRenameDialog(
            nodes = renameTargetNodes,
            presets = renamePresets,
            preloadMeta = vm::preloadBatchRenameMeta,
            buildPreview = vm::previewBatchRename,
            onSavePreset = vm::saveRenamePreset,
            onDeletePreset = vm::deleteRenamePreset,
            onExecute = vm::executeBatchRename,
            onDismiss = { showRenameDialog = false }
        )
    }

    showMarkCollectionNode?.let { node ->
        AlertDialog(
            onDismissRequest = { showMarkCollectionNode = null },
            title = { Text("将「${node.name}」设为锁定合集") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CollectionType.entries.filter { it != CollectionType.UNKNOWN }.forEach { t ->
                        OutlinedButton(
                            onClick = {
                                vm.markCollectionFromFolder(node, t)
                                showMarkCollectionNode = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(t.displayName)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showMarkCollectionNode = null }) { Text("取消") } }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaneContent(
    tabState: BrowserTabState,
    entries: List<FileNode>,
    isActivePane: Boolean,
    showCreatedDate: Boolean,
    onFocusPane: () -> Unit,
    onNavigateUp: () -> Unit,
    onClickNode: (FileNode) -> Unit,
    onLongClickNode: (FileNode) -> Unit,
    onRequestFolderSize: (FileNode) -> Unit,
    onRequestMarkCollection: (FileNode) -> Unit,
    onRequestNomedia: (FileNode) -> Unit,
    onRequestDetails: (FileNode) -> Unit,
    onNavigateToPath: (String) -> Unit,
    onCopyPath: (String) -> Unit,
    getScrollPos: () -> Pair<Int, Int>,
    saveScrollPos: (Int, Int) -> Unit,
    onLoadThumbnail: suspend (FileNode) -> File?,
    modifier: Modifier = Modifier
) {
    val border = if (isActivePane) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)) else null
    val initialScroll = remember(tabState.id, tabState.currentRef.path) { getScrollPos() }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialScroll.first,
        initialFirstVisibleItemScrollOffset = initialScroll.second
    )
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = initialScroll.first,
        initialFirstVisibleItemScrollOffset = initialScroll.second
    )

    LaunchedEffect(tabState.id, tabState.currentRef.path, tabState.viewMode) {
        val (savedIdx, savedOff) = getScrollPos()
        if (tabState.viewMode == BrowserViewMode.GRID) {
            if (gridState.firstVisibleItemIndex != savedIdx || gridState.firstVisibleItemScrollOffset != savedOff) {
                gridState.scrollToItem(savedIdx.coerceAtLeast(0), savedOff.coerceAtLeast(0))
            }
        } else {
            if (listState.firstVisibleItemIndex != savedIdx || listState.firstVisibleItemScrollOffset != savedOff) {
                listState.scrollToItem(savedIdx.coerceAtLeast(0), savedOff.coerceAtLeast(0))
            }
        }
    }

    LaunchedEffect(tabState.id, tabState.currentRef.path, tabState.viewMode) {
        if (tabState.viewMode == BrowserViewMode.GRID) {
            androidx.compose.runtime.snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
                .collect { (i, o) -> saveScrollPos(i, o) }
        } else {
            androidx.compose.runtime.snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                .collect { (i, o) -> saveScrollPos(i, o) }
        }
    }

    Surface(
        border = border,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
            .fillMaxSize()
            .clickable { onFocusPane() }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Breadcrumb Path Header (works for both Local & SAF with full-path copy/edit dialog)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onNavigateUp, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回上级目录", modifier = Modifier.size(18.dp))
                }
                ScrollableBreadcrumbBar(
                    path = tabState.currentRef.path,
                    onNavigateToPath = onNavigateToPath,
                    onCopyPath = onCopyPath,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "${entries.size} 项",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 6.dp)
                )
            }

            if (entries.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("空目录或无访问权限", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else if (tabState.viewMode == BrowserViewMode.GRID) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(112.dp),
                    contentPadding = PaddingValues(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(entries, key = { it.ref.path }) { node ->
                        GridNodeCard(
                            node = node,
                            isSelected = node.ref.path in tabState.selectedKeys,
                            onLoadThumbnail = onLoadThumbnail,
                            onClick = { onClickNode(node) },
                            onLongClick = { onLongClickNode(node) }
                        )
                    }
                }
            } else {
                LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                    items(entries, key = { it.ref.path }) { node ->
                        ListNodeRow(
                            node = node,
                            compact = tabState.viewMode == BrowserViewMode.COMPACT,
                            isSelected = node.ref.path in tabState.selectedKeys,
                            cachedFolderSize = tabState.calculatedFolderSizes[node.ref.path],
                            showCreatedDate = showCreatedDate,
                            onLoadThumbnail = onLoadThumbnail,
                            onClick = { onClickNode(node) },
                            onLongClick = { onLongClickNode(node) },
                            onRequestFolderSize = { onRequestFolderSize(node) },
                            onRequestMarkCollection = { onRequestMarkCollection(node) },
                            onRequestNomedia = { onRequestNomedia(node) },
                            onRequestDetails = { onRequestDetails(node) }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListNodeRow(
    node: FileNode,
    compact: Boolean,
    isSelected: Boolean,
    cachedFolderSize: Long?,
    showCreatedDate: Boolean,
    onLoadThumbnail: suspend (FileNode) -> File?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onRequestFolderSize: () -> Unit,
    onRequestMarkCollection: () -> Unit,
    onRequestNomedia: () -> Unit,
    onRequestDetails: () -> Unit
) {
    val ctx = LocalContext.current
    val df = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    var menuOpen by remember { mutableStateOf(false) }
    val needsDiskThumb = !node.isDirectory && node.ref.backendType == BackendType.LOCAL &&
        (MetadataSampler.isVideo(node.name) || node.name.lowercase().endsWith(".pdf") ||
            node.name.lowercase().endsWith(".cbz") || node.name.lowercase().endsWith(".zip"))
    var thumbFile by remember(node.ref.path) { mutableStateOf<File?>(null) }
    if (needsDiskThumb) {
        LaunchedEffect(node.ref.path) {
            thumbFile = onLoadThumbnail(node)
        }
    }

    val bgColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
    else MaterialTheme.colorScheme.surface

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .alpha(if (node.isHidden) 0.68f else 1f)
            .padding(horizontal = 12.dp, vertical = if (compact) 6.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(if (compact) 34.dp else 42.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            val previewFile = when {
                !node.isDirectory && MetadataSampler.isImage(node.name) && node.ref.backendType == BackendType.LOCAL -> File(node.ref.path)
                else -> thumbFile
            }
            if (previewFile != null) {
                AsyncImage(
                    model = ImageRequest.Builder(ctx).data(previewFile).size(120).build(),
                    contentDescription = node.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = when {
                        node.isDirectory -> Icons.Default.Folder
                        MetadataSampler.isArchive(node.name) -> Icons.Default.FolderZip
                        MetadataSampler.isAudio(node.name) -> Icons.Default.AudioFile
                        MetadataSampler.isVideo(node.name) -> Icons.Default.VideoFile
                        else -> Icons.AutoMirrored.Filled.InsertDriveFile
                    },
                    contentDescription = null,
                    tint = if (node.isDirectory) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    node.name,
                    style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                    fontWeight = if (node.isDirectory) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (node.isHidden) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(4.dp)) {
                        Text("隐藏", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                    }
                }
                if (node.collectionId != null) {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(4.dp)) {
                        Text(
                            if (node.collectionStatus == CollectionStatus.LOCKED) "锁定合集" else "合集",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            val metaText = buildString {
                if (node.isDirectory) {
                    append(node.childCount?.let { "$it 项" } ?: "目录")
                    if (cachedFolderSize != null) append(" · ${HashUtils.formatSize(cachedFolderSize)}")
                } else {
                    append(HashUtils.formatSize(node.size))
                }
                append(" · ${df.format(Date(node.modified))}")
                if (showCreatedDate) append(" (建 ${df.format(Date(node.created))})")
            }
            Text(
                metaText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Default.MoreHoriz, contentDescription = "${node.name} 更多操作")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                if (node.isDirectory) {
                    DropdownMenuItem(
                        text = { Text("按需计算大小") },
                        onClick = { menuOpen = false; onRequestFolderSize() }
                    )
                    DropdownMenuItem(
                        text = { Text("设为合集（锁定保护）") },
                        onClick = { menuOpen = false; onRequestMarkCollection() }
                    )
                    DropdownMenuItem(
                        text = { Text("切换 .nomedia") },
                        onClick = { menuOpen = false; onRequestNomedia() }
                    )
                }
                DropdownMenuItem(
                    text = { Text(if (node.isDirectory) "文件夹详情" else "详情与哈希校验") },
                    onClick = { menuOpen = false; onRequestDetails() }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridNodeCard(
    node: FileNode,
    isSelected: Boolean,
    onLoadThumbnail: suspend (FileNode) -> File?,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val ctx = LocalContext.current
    val needsDiskThumb = !node.isDirectory && node.ref.backendType == BackendType.LOCAL &&
        (MetadataSampler.isVideo(node.name) || node.name.lowercase().endsWith(".pdf") ||
            node.name.lowercase().endsWith(".cbz") || node.name.lowercase().endsWith(".zip"))
    var thumbFile by remember(node.ref.path) { mutableStateOf<File?>(null) }
    if (needsDiskThumb) {
        LaunchedEffect(node.ref.path) {
            thumbFile = onLoadThumbnail(node)
        }
    }
    Card(
        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .alpha(if (node.isHidden) 0.68f else 1f)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                val previewFile = when {
                    !node.isDirectory && MetadataSampler.isImage(node.name) && node.ref.backendType == BackendType.LOCAL -> File(node.ref.path)
                    else -> thumbFile
                }
                if (previewFile != null) {
                    AsyncImage(
                        model = ImageRequest.Builder(ctx).data(previewFile).size(160).build(),
                        contentDescription = node.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        if (node.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                        contentDescription = null,
                        tint = if (node.isDirectory) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
            Text(node.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
