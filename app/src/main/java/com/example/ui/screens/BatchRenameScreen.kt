package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.backend.HashUtils
import com.example.core.model.*
import com.example.core.rename.BatchRenamer
import com.example.ui.MainViewModel
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SemanticDanger
import com.example.ui.theme.SemanticSuccess
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private val builtInRenamePresets: List<Pair<String, List<RenameRule>>> by lazy {
    listOf(
        "修复真实后缀" to listOf(
            RenameRule.CaseAndExt(id = "bi_magic", detectRealExtension = true)
        ),
        "应用安装包" to listOf(
            RenameRule.TemplateVars(id = "bi_apk", pattern = "{Name}_{Date}"),
            RenameRule.CaseAndExt(id = "bi_apk_ext", detectRealExtension = true, extCaseMode = CaseMode.LOWER)
        ),
        "拍摄时间" to listOf(
            RenameRule.TemplateVars(id = "bi_exif", pattern = "{EXIF:DateTaken}_{Index}")
        ),
        "歌手 - 歌名" to listOf(
            RenameRule.TemplateVars(id = "bi_id3", pattern = "{ID3:Artist} - {ID3:Title}")
        ),
        "序号_原名" to listOf(
            RenameRule.SequenceNumber(id = "bi_seq", start = 1, step = 1, padding = 3, atStart = true, separator = "_")
        ),
        "合集_序号" to listOf(
            RenameRule.TemplateVars(id = "bi_col", pattern = "{CollectionName}_{Index}")
        ),
        "去方括号" to listOf(
            RenameRule.FindReplace(id = "bi_brk", deleteBetweenStart = "[", deleteBetweenEnd = "]", includeDelimiters = true)
        ),
        "规范小写" to listOf(
            RenameRule.CaseAndExt(id = "bi_norm", caseMode = CaseMode.LOWER, widthMode = WidthConvertMode.TO_HALF, collapseSpaces = true, extCaseMode = CaseMode.LOWER)
        )
    )
}

@Composable
fun BatchRenameScreen(
    vm: MainViewModel,
    onBack: () -> Unit
) {
    val sourceNodes by vm.batchRenameNodes.collectAsState()
    val collectionName by vm.batchRenameCollectionName.collectAsState()
    val presets by vm.renamePresets.collectAsState()
    val history by vm.renameHistory.collectAsState()
    val tabs by vm.tabs.collectAsState()
    val activeTabIndex by vm.activeTabIndex.collectAsState()
    val currentBrowserPath = tabs.getOrNull(activeTabIndex)?.currentRef?.path ?: "/storage/emulated/0"

    var workNodes by remember(sourceNodes) { mutableStateOf(sourceNodes) }
    var checkedPaths by remember(sourceNodes) { mutableStateOf(sourceNodes.map { it.ref.path }.toSet()) }

    // Filter & Load controls
    var folderInput by remember(currentBrowserPath) { mutableStateOf(currentBrowserPath) }
    var recursive by remember { mutableStateOf(false) }
    var includeFolders by remember { mutableStateOf(false) }
    var extFilter by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf<FileCategory?>(null) }
    var onlyShowChanged by remember { mutableStateOf(false) }
    var showSourceLoader by remember { mutableStateOf(sourceNodes.isEmpty()) }

    // Rules stack & panel tab
    // 0: 替换/删除, 1: 添加/插入, 2: 编号, 3: 大小写转换, 4: 扩展名, 5: 模板标签, 6: 时间属性
    var ruleTab by remember { mutableIntStateOf(0) }
    var sortBy by remember { mutableStateOf(RenameSortBy.NATURAL_NAME) }
    var rules by remember {
        mutableStateOf<List<RenameRule>>(
            listOf(
                RenameRule.FindReplace(id = "r_fr_init"),
                RenameRule.InsertAffix(id = "r_ins_init"),
                RenameRule.SequenceNumber(id = "r_seq_init", enabled = false),
                RenameRule.CaseAndExt(id = "r_case_init", enabled = false),
                RenameRule.TemplateVars(id = "r_tpl_init", enabled = false, pattern = "{Name}")
            )
        )
    }

    var metaVersion by remember { mutableIntStateOf(0) }
    var showSavePreset by remember { mutableStateOf(false) }
    var customTimestampInput by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())) }

    // Filtered & checked subset of workNodes
    val filteredNodes = remember(workNodes, checkedPaths, extFilter, typeFilter) {
        val manualExts = extFilter.split(',', ' ', ';')
            .map { it.trim().trimStart('.').lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        val catExts = typeFilter?.let { com.example.core.resolver.MetadataSampler.extensionsForCategory(it).toSet() }
        workNodes.filter { n ->
            val ext = n.name.substringAfterLast('.', "").lowercase()
            val okManual = manualExts.isEmpty() || n.isDirectory || ext in manualExts
            val okCat = catExts == null || (!n.isDirectory && ext in catExts)
            n.ref.path in checkedPaths && okManual && okCat
        }
    }

    LaunchedEffect(filteredNodes, rules) {
        val needsMd5 = rules.any { it.enabled && it is RenameRule.TemplateVars && it.pattern.contains("{MD5:") }
        val needsMagicExt = rules.any { it.enabled && it is RenameRule.CaseAndExt && it.detectRealExtension }
        val needsMeta = needsMagicExt || sortBy == RenameSortBy.EXIF_DATE_TAKEN || rules.any {
            it.enabled && it is RenameRule.TemplateVars && (it.pattern.contains("{EXIF:") || it.pattern.contains("{ID3:") || it.pattern.contains("{MD5:"))
        }
        if (needsMeta && filteredNodes.isNotEmpty()) {
            vm.preloadBatchRenameMeta(filteredNodes, needsMd5, needsMagicExt)
            metaVersion++
        }
    }

    val preview = remember(filteredNodes, rules, collectionName, sortBy, metaVersion) {
        vm.previewBatchRename(filteredNodes, rules, collectionName, sortBy)
    }
    val displayedPreview = remember(preview, onlyShowChanged) {
        if (onlyShowChanged) preview.filter { it.originalName != it.targetName } else preview
    }
    val changedCount = preview.count { it.originalName != it.targetName }
    val hasConflicts = preview.any { it.hasConflict }

    fun ensureRuleOfKind(target: String): Int {
        val idx = rules.indexOfFirst {
            when (target) {
                "FindReplace" -> it is RenameRule.FindReplace
                "InsertAffix" -> it is RenameRule.InsertAffix
                "SequenceNumber" -> it is RenameRule.SequenceNumber
                "CaseAndExt" -> it is RenameRule.CaseAndExt
                "TemplateVars" -> it is RenameRule.TemplateVars
                else -> false
            }
        }
        return idx
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Top App Bar
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("批量更名", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "待处理 ${filteredNodes.size} 项 · 将修改 $changedCount 项",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (history.isNotEmpty()) {
                    TextButton(onClick = { vm.undoLastRename() }) {
                        Icon(Icons.Default.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(2.dp))
                        Text("撤销(${history.size})")
                    }
                }
                IconButton(onClick = { showSourceLoader = !showSourceLoader }) {
                    Icon(
                        if (showSourceLoader) Icons.Default.ExpandLess else Icons.Default.FolderOpen,
                        contentDescription = "添加或筛选文件"
                    )
                }
                IconButton(onClick = { vm.exportRenamePreviewLog(preview) }) {
                    Icon(Icons.Default.Description, contentDescription = "导出更名映射")
                }
                IconButton(onClick = { showSavePreset = true }) {
                    Icon(Icons.Default.BookmarkAdd, contentDescription = "保存方案预设")
                }
            }
        }

        // Collapsible File Loader & Filter Panel
        if (showSourceLoader) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = folderInput,
                            onValueChange = { folderInput = it },
                            label = { Text("目录路径") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = {
                            vm.loadFolderIntoBatchRename(
                                path = folderInput,
                                recursive = recursive,
                                includeFolders = includeFolders,
                                extFilter = extFilter
                            )
                        }) { Text("载入") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = extFilter,
                            onValueChange = { extFilter = it },
                            label = { Text("后缀过滤 (如 jpg,png)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(selected = recursive, onClick = { recursive = !recursive }, label = { Text("递归子目录") })
                        FilterChip(selected = includeFolders, onClick = { includeFolders = !includeFolders }, label = { Text("含文件夹") })
                    }
                }
            }
        }

        // One-tap File Type Filter + Built-in & Saved Presets
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(key = "cat_all") {
                FilterChip(
                    selected = typeFilter == null,
                    onClick = { typeFilter = null },
                    border = FilterChipDefaults.filterChipBorder(enabled = true, selected = typeFilter == null),
                    label = { Text("全部") }
                )
            }
            items(FileCategory.entries, key = { "cat_${it.name}" }) { cat ->
                val sel = typeFilter == cat
                FilterChip(
                    selected = sel,
                    onClick = { typeFilter = if (sel) null else cat },
                    border = FilterChipDefaults.filterChipBorder(enabled = true, selected = sel),
                    label = { Text(if (cat == FileCategory.APKS) "应用安装包" else cat.displayName) }
                )
            }
        }

        // Built-in & Saved Presets + Sort Bar
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(RenameSortBy.entries, key = { "sort_${it.name}" }) { s ->
                FilterChip(
                    selected = sortBy == s,
                    onClick = { sortBy = s },
                    border = FilterChipDefaults.filterChipBorder(enabled = true, selected = sortBy == s),
                    label = { Text(s.displayName) }
                )
            }
            items(builtInRenamePresets, key = { "bi_${it.first}" }) { (name, presetRules) ->
                OutlinedButton(
                    onClick = { rules = presetRules },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.height(32.dp)
                ) { Text(name, style = MaterialTheme.typography.labelSmall) }
            }
            items(presets, key = { "user_${it.name}" }) { p ->
                InputChip(
                    selected = false,
                    onClick = {
                        val loaded = BatchRenamer.deserializeRules(p.rulesJson)
                        if (loaded.isNotEmpty()) rules = loaded
                    },
                    label = { Text(p.name) },
                    trailingIcon = {
                        IconButton(onClick = { vm.deleteRenamePreset(p.name) }, modifier = Modifier.size(18.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "删除预设", modifier = Modifier.size(12.dp))
                        }
                    }
                )
            }
        }

        // Preview Table Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
        ) {
            Text("预览", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            OutlinedButton(
                onClick = {
                    checkedPaths = if (checkedPaths.size == workNodes.size) emptySet() else workNodes.map { it.ref.path }.toSet()
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.height(30.dp)
            ) { Text(if (checkedPaths.size == workNodes.size) "全不选" else "全选", style = MaterialTheme.typography.labelSmall) }
            Spacer(Modifier.width(6.dp))
            FilterChip(
                selected = onlyShowChanged,
                onClick = { onlyShowChanged = !onlyShowChanged },
                border = FilterChipDefaults.filterChipBorder(enabled = true, selected = onlyShowChanged),
                label = { Text("仅看变更") }
            )
        }

        // Live Preview List (takes upper half)
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (displayedPreview.isEmpty()) {
                item(key = "empty_preview") {
                    Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            if (workNodes.isEmpty()) "点击右上角文件夹图标载入要更名的文件或文件夹" else "当前规则下没有文件名变化",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            itemsIndexed(displayedPreview, key = { _, item -> item.originalPath }) { idx, item ->
                val changed = item.originalName != item.targetName
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = when {
                            item.hasConflict -> SemanticDanger.copy(alpha = 0.12f)
                            changed -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        }
                    )
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Checkbox(
                            checked = item.originalPath in checkedPaths,
                            onCheckedChange = { c ->
                                checkedPaths = if (c) checkedPaths + item.originalPath else checkedPaths - item.originalPath
                            },
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.originalName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.SubdirectoryArrowRight,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = if (item.hasConflict) SemanticDanger else if (changed) SemanticSuccess else MaterialTheme.colorScheme.outline
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    item.targetName,
                                    fontFamily = MonoFontFamily,
                                    fontWeight = if (changed) FontWeight.Medium else FontWeight.Normal,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (item.hasConflict) SemanticDanger else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            item.conflictReason?.let {
                                Text("冲突: $it", style = MaterialTheme.typography.labelSmall, color = SemanticDanger)
                            }
                        }
                        if (sortBy == RenameSortBy.ORIGINAL) {
                            val wIdx = workNodes.indexOfFirst { it.ref.path == item.originalPath }
                            if (wIdx > 0) {
                                IconButton(
                                    onClick = {
                                        val mut = workNodes.toMutableList()
                                        val moved = mut.removeAt(wIdx)
                                        mut.add(wIdx - 1, moved)
                                        workNodes = mut
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) { Icon(Icons.Default.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(14.dp)) }
                            }
                            if (wIdx in 0 until workNodes.lastIndex) {
                                IconButton(
                                    onClick = {
                                        val mut = workNodes.toMutableList()
                                        val moved = mut.removeAt(wIdx)
                                        mut.add(wIdx + 1, moved)
                                        workNodes = mut
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) { Icon(Icons.Default.ArrowDownward, contentDescription = "下移", modifier = Modifier.size(14.dp)) }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(thickness = 2.dp)

        // Bottom Tabbed Rule Panel (classic multi-tab renamer control dock)
        val panelTabs = listOf("替换", "添加", "编号", "转换", "扩展名", "模板", "时间")
        ScrollableTabRow(selectedTabIndex = ruleTab, edgePadding = 8.dp) {
            panelTabs.forEachIndexed { i, title ->
                Tab(selected = ruleTab == i, onClick = { ruleTab = i }, text = { Text(title) })
            }
        }

        // Active Rule Editor Body
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 175.dp, max = 235.dp)
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "tab_$ruleTab") {
                    when (ruleTab) {
                        0 -> {
                            val idx = ensureRuleOfKind("FindReplace")
                            val r = (if (idx >= 0) rules[idx] else RenameRule.FindReplace("r_fr_init")) as RenameRule.FindReplace
                            fun update(nr: RenameRule.FindReplace) {
                                rules = if (idx >= 0) rules.mapIndexed { i, old -> if (i == idx) nr else old } else rules + nr
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = r.enabled, onCheckedChange = { update(r.copy(enabled = it)) })
                                    Text("启用查找/替换/删除/字符过滤", style = MaterialTheme.typography.labelLarge)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(value = r.find, onValueChange = { update(r.copy(find = it, enabled = true)) }, label = { Text("查找") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.replace, onValueChange = { update(r.copy(replace = it, enabled = true)) }, label = { Text("替换为") }, singleLine = true, modifier = Modifier.weight(1f))
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    item { FilterChip(selected = r.ignoreCase, onClick = { update(r.copy(ignoreCase = !r.ignoreCase, enabled = true)) }, label = { Text("忽略大小写") }) }
                                    item { FilterChip(selected = r.firstOnly, onClick = { update(r.copy(firstOnly = !r.firstOnly, enabled = true)) }, label = { Text("仅首次") }) }
                                    item { FilterChip(selected = r.useWildcard, onClick = { update(r.copy(useWildcard = !r.useWildcard, useRegex = false, enabled = true)) }, label = { Text("通配符 *?") }) }
                                    item { FilterChip(selected = r.useRegex, onClick = { update(r.copy(useRegex = !r.useRegex, useWildcard = false, enabled = true)) }, label = { Text("正则") }) }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(value = r.deleteFromStartOffset?.toString() ?: "", onValueChange = { update(r.copy(deleteFromStartOffset = it.toIntOrNull(), enabled = true)) }, label = { Text("删段起点") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = if (r.deleteCount > 0) r.deleteCount.toString() else "", onValueChange = { update(r.copy(deleteCount = it.toIntOrNull() ?: 0, enabled = true)) }, label = { Text("删长度") }, singleLine = true, modifier = Modifier.weight(1f))
                                    FilterChip(selected = r.deleteFromEnd, onClick = { update(r.copy(deleteFromEnd = !r.deleteFromEnd, enabled = true)) }, label = { Text(if (r.deleteFromEnd) "从右删" else "从左删") })
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(value = r.deleteBetweenStart, onValueChange = { update(r.copy(deleteBetweenStart = it, enabled = true)) }, label = { Text("删区间起(如[)") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.deleteBetweenEnd, onValueChange = { update(r.copy(deleteBetweenEnd = it, enabled = true)) }, label = { Text("止(如])") }, singleLine = true, modifier = Modifier.weight(1f))
                                    FilterChip(selected = r.includeDelimiters, onClick = { update(r.copy(includeDelimiters = !r.includeDelimiters, enabled = true)) }, label = { Text("含界符") })
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    item { FilterChip(selected = r.stripSpaces, onClick = { update(r.copy(stripSpaces = !r.stripSpaces, enabled = true)) }, label = { Text("去空格") }) }
                                    item { FilterChip(selected = r.stripDigits, onClick = { update(r.copy(stripDigits = !r.stripDigits, enabled = true)) }, label = { Text("去数字") }) }
                                    item { FilterChip(selected = r.stripLetters, onClick = { update(r.copy(stripLetters = !r.stripLetters, enabled = true)) }, label = { Text("去字母") }) }
                                }
                                OutlinedTextField(value = r.stripChars, onValueChange = { update(r.copy(stripChars = it, enabled = true)) }, label = { Text("剔除指定字符集合") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            }
                        }
                        1 -> {
                            val idx = ensureRuleOfKind("InsertAffix")
                            val r = (if (idx >= 0) rules[idx] else RenameRule.InsertAffix("r_ins_init")) as RenameRule.InsertAffix
                            fun update(nr: RenameRule.InsertAffix) {
                                rules = if (idx >= 0) rules.mapIndexed { i, old -> if (i == idx) nr else old } else rules + nr
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = r.enabled, onCheckedChange = { update(r.copy(enabled = it)) })
                                    Text("启用添加前后缀与指定位置插入", style = MaterialTheme.typography.labelLarge)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(value = r.prefix, onValueChange = { update(r.copy(prefix = it, enabled = true)) }, label = { Text("前缀") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.suffix, onValueChange = { update(r.copy(suffix = it, enabled = true)) }, label = { Text("后缀") }, singleLine = true, modifier = Modifier.weight(1f))
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(value = r.insertText, onValueChange = { update(r.copy(insertText = it, enabled = true)) }, label = { Text("插入文本") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.insertOffset?.toString() ?: "", onValueChange = { update(r.copy(insertOffset = it.toIntOrNull(), enabled = true)) }, label = { Text("第N字处") }, singleLine = true, modifier = Modifier.weight(0.7f))
                                    FilterChip(selected = r.insertFromEnd, onClick = { update(r.copy(insertFromEnd = !r.insertFromEnd, enabled = true)) }, label = { Text(if (r.insertFromEnd) "从右" else "从左") })
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(value = r.insertBeforeMatch, onValueChange = { update(r.copy(insertBeforeMatch = it, enabled = true)) }, label = { Text("插在词前") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.insertAfterMatch, onValueChange = { update(r.copy(insertAfterMatch = it, enabled = true)) }, label = { Text("插在词后") }, singleLine = true, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                        2 -> {
                            val idx = ensureRuleOfKind("SequenceNumber")
                            val r = (if (idx >= 0) rules[idx] else RenameRule.SequenceNumber("r_seq_init")) as RenameRule.SequenceNumber
                            fun update(nr: RenameRule.SequenceNumber) {
                                rules = if (idx >= 0) rules.mapIndexed { i, old -> if (i == idx) nr else old } else rules + nr
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = r.enabled, onCheckedChange = { update(r.copy(enabled = it)) })
                                    Text("启用序列自动编号", style = MaterialTheme.typography.labelLarge)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(value = r.start.toString(), onValueChange = { update(r.copy(start = it.toIntOrNull() ?: 1, enabled = true)) }, label = { Text("起始") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.step.toString(), onValueChange = { update(r.copy(step = (it.toIntOrNull() ?: 1).coerceAtLeast(1), enabled = true)) }, label = { Text("步长") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.padding.toString(), onValueChange = { update(r.copy(padding = it.toIntOrNull() ?: 3, enabled = true)) }, label = { Text("位数") }, singleLine = true, modifier = Modifier.weight(1f))
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(value = r.numberPrefix, onValueChange = { update(r.copy(numberPrefix = it, enabled = true)) }, label = { Text("编号前") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.numberSuffix, onValueChange = { update(r.copy(numberSuffix = it, enabled = true)) }, label = { Text("编号后") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.separator, onValueChange = { update(r.copy(separator = it, enabled = true)) }, label = { Text("分隔符") }, singleLine = true, modifier = Modifier.weight(1f))
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    item { FilterChip(selected = r.atStart && r.insertOffset == null, onClick = { update(r.copy(atStart = true, insertOffset = null, enabled = true)) }, label = { Text("开头") }) }
                                    item { FilterChip(selected = !r.atStart && r.insertOffset == null, onClick = { update(r.copy(atStart = false, insertOffset = null, enabled = true)) }, label = { Text("结尾") }) }
                                    items(SequenceStyle.entries, key = { it.name }) { st ->
                                        FilterChip(selected = r.style == st, onClick = { update(r.copy(style = st, enabled = true)) }, label = { Text(st.label) })
                                    }
                                }
                            }
                        }
                        3 -> {
                            val idx = ensureRuleOfKind("CaseAndExt")
                            val r = (if (idx >= 0) rules[idx] else RenameRule.CaseAndExt("r_case_init")) as RenameRule.CaseAndExt
                            fun update(nr: RenameRule.CaseAndExt) {
                                rules = if (idx >= 0) rules.mapIndexed { i, old -> if (i == idx) nr else old } else rules + nr
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = r.enabled, onCheckedChange = { update(r.copy(enabled = it)) })
                                    Text("启用大小写、全半角与空格规整", style = MaterialTheme.typography.labelLarge)
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(CaseMode.entries, key = { it.name }) { m ->
                                        FilterChip(selected = r.caseMode == m, onClick = { update(r.copy(caseMode = m, enabled = true)) }, label = { Text(m.label) })
                                    }
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(WidthConvertMode.entries, key = { it.name }) { wm ->
                                        FilterChip(selected = r.widthMode == wm, onClick = { update(r.copy(widthMode = wm, enabled = true)) }, label = { Text(wm.label) })
                                    }
                                    item { FilterChip(selected = r.collapseSpaces, onClick = { update(r.copy(collapseSpaces = !r.collapseSpaces, enabled = true)) }, label = { Text("合并多余空格") }) }
                                }
                                OutlinedTextField(value = r.normalizeSeparatorTo, onValueChange = { update(r.copy(normalizeSeparatorTo = it, enabled = true)) }, label = { Text("统一空格/_/- 为（如 _ 或 -）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            }
                        }
                        4 -> {
                            val idx = ensureRuleOfKind("CaseAndExt")
                            val r = (if (idx >= 0) rules[idx] else RenameRule.CaseAndExt("r_case_init")) as RenameRule.CaseAndExt
                            fun update(nr: RenameRule.CaseAndExt) {
                                rules = if (idx >= 0) rules.mapIndexed { i, old -> if (i == idx) nr else old } else rules + nr
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = r.enabled, onCheckedChange = { update(r.copy(enabled = it)) })
                                    Text("启用扩展名独立处理", style = MaterialTheme.typography.labelLarge)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(value = r.newExtension ?: "", onValueChange = { update(r.copy(newExtension = it.ifBlank { null }, removeExtension = false, enabled = true)) }, label = { Text("统一改为 (如 jpg)") }, singleLine = true, enabled = !r.removeExtension, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.addExtension ?: "", onValueChange = { update(r.copy(addExtension = it.ifBlank { null }, removeExtension = false, enabled = true)) }, label = { Text("追加后缀 (如 bak)") }, singleLine = true, enabled = !r.removeExtension, modifier = Modifier.weight(1f))
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(value = r.extReplaceFind, onValueChange = { update(r.copy(extReplaceFind = it, removeExtension = false, enabled = true)) }, label = { Text("后缀查找") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = r.extReplaceWith, onValueChange = { update(r.copy(extReplaceWith = it, removeExtension = false, enabled = true)) }, label = { Text("替换为") }, singleLine = true, modifier = Modifier.weight(1f))
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    item {
                                        FilterChip(
                                            selected = r.detectRealExtension,
                                            onClick = { update(r.copy(detectRealExtension = !r.detectRealExtension, removeExtension = false, enabled = true)) },
                                            border = FilterChipDefaults.filterChipBorder(enabled = true, selected = r.detectRealExtension),
                                            leadingIcon = if (r.detectRealExtension) { { Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(15.dp)) } } else null,
                                            label = { Text("识别真实后缀") }
                                        )
                                    }
                                    item {
                                        FilterChip(
                                            selected = r.removeExtension,
                                            onClick = { update(r.copy(removeExtension = !r.removeExtension, enabled = true)) },
                                            border = FilterChipDefaults.filterChipBorder(enabled = true, selected = r.removeExtension),
                                            label = { Text("移除后缀") }
                                        )
                                    }
                                    item {
                                        FilterChip(
                                            selected = r.extCaseMode == CaseMode.LOWER,
                                            onClick = { update(r.copy(extCaseMode = if (r.extCaseMode == CaseMode.LOWER) CaseMode.UNCHANGED else CaseMode.LOWER, enabled = true)) },
                                            border = FilterChipDefaults.filterChipBorder(enabled = true, selected = r.extCaseMode == CaseMode.LOWER),
                                            label = { Text("小写") }
                                        )
                                    }
                                    item {
                                        FilterChip(
                                            selected = r.extCaseMode == CaseMode.UPPER,
                                            onClick = { update(r.copy(extCaseMode = if (r.extCaseMode == CaseMode.UPPER) CaseMode.UNCHANGED else CaseMode.UPPER, enabled = true)) },
                                            border = FilterChipDefaults.filterChipBorder(enabled = true, selected = r.extCaseMode == CaseMode.UPPER),
                                            label = { Text("大写") }
                                        )
                                    }
                                }
                            }
                        }
                        5 -> {
                            val idx = ensureRuleOfKind("TemplateVars")
                            val r = (if (idx >= 0) rules[idx] else RenameRule.TemplateVars("r_tpl_init", pattern = "{Name}")) as RenameRule.TemplateVars
                            fun update(nr: RenameRule.TemplateVars) {
                                rules = if (idx >= 0) rules.mapIndexed { i, old -> if (i == idx) nr else old } else rules + nr
                            }
                            val vars = listOf(
                                "{Name}", "{Ext}", "{Index}", "{CollectionName}", "{ParentDir}",
                                "{Date}", "{Time}", "{Size}", "{EXIF:DateTaken}", "{EXIF:Model}",
                                "{EXIF:Width}x{EXIF:Height}", "{ID3:Artist}", "{ID3:Album}", "{ID3:Title}",
                                "{ID3:Track}", "{ID3:Year}", "{MD5:8}"
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = r.enabled, onCheckedChange = { update(r.copy(enabled = it)) })
                                    Text("启用属性与元信息模板（点击下方变量插入）", style = MaterialTheme.typography.labelLarge)
                                }
                                OutlinedTextField(value = r.pattern, onValueChange = { update(r.copy(pattern = it, enabled = true)) }, label = { Text("命名模板") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(vars, key = { it }) { v ->
                                        AssistChip(onClick = { update(r.copy(pattern = r.pattern + v, enabled = true)) }, label = { Text(v, fontFamily = MonoFontFamily) })
                                    }
                                }
                            }
                        }
                        6 -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("批量修改文件修改时间（不影响文件名）", style = MaterialTheme.typography.labelLarge)
                                OutlinedTextField(
                                    value = customTimestampInput,
                                    onValueChange = { customTimestampInput = it },
                                    label = { Text("目标时间 (yyyy-MM-dd HH:mm)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        onClick = { vm.applyBatchTimestamp(filteredNodes, customTimestampInput, syncFromExif = false) },
                                        enabled = filteredNodes.isNotEmpty(),
                                        modifier = Modifier.weight(1f)
                                    ) { Text("设为指定时间") }
                                    Button(
                                        onClick = { vm.applyBatchTimestamp(filteredNodes, null, syncFromExif = true) },
                                        enabled = filteredNodes.isNotEmpty(),
                                        modifier = Modifier.weight(1f)
                                    ) { Text("EXIF 拍摄时间回写") }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Bottom Action Bar
        Surface(tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        rules = listOf(
                            RenameRule.FindReplace(id = "r_fr_${UUID.randomUUID().toString().take(4)}"),
                            RenameRule.InsertAffix(id = "r_ins_${UUID.randomUUID().toString().take(4)}"),
                            RenameRule.SequenceNumber(id = "r_seq_${UUID.randomUUID().toString().take(4)}", enabled = false),
                            RenameRule.CaseAndExt(id = "r_case_${UUID.randomUUID().toString().take(4)}", enabled = false),
                            RenameRule.TemplateVars(id = "r_tpl_${UUID.randomUUID().toString().take(4)}", enabled = false, pattern = "{Name}")
                        )
                    },
                    modifier = Modifier.weight(0.8f)
                ) { Text("重置规则") }
                Button(
                    onClick = { vm.executeBatchRename(preview) },
                    enabled = !hasConflicts && changedCount > 0,
                    modifier = Modifier.weight(1.4f)
                ) {
                    Text(if (hasConflicts) "存在冲突请先修正" else "执行更名 ($changedCount 项)")
                }
            }
        }
    }

    if (showSavePreset) {
        var presetName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSavePreset = false },
            title = { Text("保存更名规则方案") },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("方案名称") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    vm.saveRenamePreset(presetName, rules)
                    showSavePreset = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showSavePreset = false }) { Text("取消") } }
        )
    }
}
