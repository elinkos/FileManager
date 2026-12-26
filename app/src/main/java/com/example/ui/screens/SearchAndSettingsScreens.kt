package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.backend.HashUtils
import com.example.core.model.ConflictPolicy
import com.example.core.model.OrganizePlanStatus
import com.example.core.model.VerificationLevel
import com.example.ui.MainViewModel
import com.example.ui.components.ClickablePathRow
import com.example.ui.components.CollectionTypeBadge
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SemanticDanger

@Composable
fun SearchScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onOpenCollection: (Long) -> Unit,
    onOpenFolder: (String) -> Unit = {}
) {
    val pendingQuery by vm.pendingSearchQuery.collectAsState()
    var queryText by remember { mutableStateOf(pendingQuery) }
    val results by vm.searchResults.collectAsState()

    LaunchedEffect(pendingQuery) {
        if (pendingQuery.isNotBlank() && pendingQuery != queryText) {
            queryText = pendingQuery
            vm.runSearch(pendingQuery)
        }
    }

    val quickChips = listOf("type:image", "type:video", "type:project", "type:apk", "type:archive", "size:>10MB", "hidden:true")

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                    OutlinedTextField(
                        value = queryText,
                        onValueChange = {
                            queryText = it
                            vm.runSearch(it)
                        },
                        placeholder = { Text("类 Everything 语法: 关键词 / AND / OR / -排除 / *通配 / size:>10MB") },
                        singleLine = true,
                        trailingIcon = {
                            if (queryText.isNotEmpty()) {
                                IconButton(onClick = { queryText = ""; vm.runSearch("") }) {
                                    Icon(Icons.Default.Clear, contentDescription = "清空")
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("search_query_input")
                    )
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(quickChips, key = { it }) { chip ->
                        AssistChip(
                            onClick = {
                                queryText = if (queryText.isBlank()) chip else "$queryText $chip"
                                vm.runSearch(queryText)
                            },
                            label = { Text(chip, fontFamily = MonoFontFamily) }
                        )
                    }
                }
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            if (queryText.isBlank()) {
                item(key = "hint") {
                    Text(
                        "支持 1~2 字及 3+ 字中文匹配；命中的合集成员会自动聚合回所属合集卡片，不会把合集文件拆散。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                item(key = "summary") {
                    Text("共命中 ${results.totalMatches} 条（合集 ${results.collectionHits.size} 组，未归类 ${results.unclassifiedFiles.size} 项）", style = MaterialTheme.typography.labelMedium)
                }
                items(results.collectionHits, key = { "col_${it.collection.id}" }) { hit ->
                    ElevatedCard(
                        onClick = { onOpenCollection(hit.collection.id) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(hit.collection.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                CollectionTypeBadge(hit.collection.type)
                                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(6.dp)) {
                                    Text("命中 ${hit.matchedFiles.size} 个成员", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                            }
                            hit.matchedFiles.take(3).forEach { f ->
                                Text("• ${f.name} (${HashUtils.formatSize(f.size)})", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (results.unclassifiedFiles.isNotEmpty()) {
                    item(key = "loose_hdr") { Text("未归类散落文件", style = MaterialTheme.typography.titleSmall) }
                    items(results.unclassifiedFiles, key = { "file_${it.id}" }) { f ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { vm.openFileIndexNode(f) }
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(f.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Spacer(Modifier.width(8.dp))
                                    Text(HashUtils.formatSize(f.size), fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                }
                                Text(
                                    "${HashUtils.formatSize(f.size)} · ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(f.modified))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                ClickablePathRow(
                                    path = f.path,
                                    isDirectory = f.isDirectory,
                                    onOpenPath = onOpenFolder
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
fun SettingsAndToolsScreen(
    vm: MainViewModel,
    hasAllFilesAccess: Boolean,
    onRequestAllFilesAccess: () -> Unit,
    onRequestSafTree: () -> Unit,
    onImportBackupPicker: () -> Unit,
    onOpenFolder: (String) -> Unit = {},
    onBack: () -> Unit
) {
    val prefs by vm.prefs.collectAsState()
    val trashEntries by vm.trashEntries.collectAsState()
    val memories by vm.correctionMemories.collectAsState()
    val tasks by vm.taskQueue.tasks.collectAsState()
    val plans by vm.organizePlans.collectAsState()
    val archivePasswords by vm.archivePasswords.collectAsState()
    val aiSkills by vm.aiSkills.collectAsState()
    val requestedTab by vm.requestedSettingsTab.collectAsState()

    var subView by remember { mutableIntStateOf(requestedTab) } // 0: 设置, 1: 密码本, 2: 回收站, 3: 任务, 4: 计划, 5: 记忆
    var aliasInput by remember(prefs.deviceAlias) { mutableStateOf(prefs.deviceAlias) }
    var aiBaseUrlInput by remember(prefs.aiBaseUrl) { mutableStateOf(prefs.aiBaseUrl) }
    var aiApiKeyInput by remember(prefs.aiApiKey) { mutableStateOf(prefs.aiApiKey) }
    var aiModelInput by remember(prefs.aiModel) { mutableStateOf(prefs.aiModel) }
    var showAddPasswordDialog by remember { mutableStateOf(false) }

    LaunchedEffect(requestedTab) {
        subView = requestedTab
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                Text("设置与工具", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            }
        }

        ScrollableTabRow(selectedTabIndex = subView, edgePadding = 8.dp) {
            Tab(selected = subView == 0, onClick = { subView = 0 }, text = { Text("设置") })
            Tab(selected = subView == 1, onClick = { subView = 1 }, text = { Text("密码本") })
            Tab(selected = subView == 2, onClick = { subView = 2 }, text = { Text("回收站 ${trashEntries.size}") })
            Tab(selected = subView == 3, onClick = { subView = 3 }, text = { Text("任务 ${tasks.count { it.isRunning }}") })
            Tab(selected = subView == 4, onClick = { subView = 4 }, text = { Text("计划 ${plans.size}") })
            Tab(selected = subView == 5, onClick = { subView = 5 }, text = { Text("记忆 ${memories.size}") })
        }

        when (subView) {
            0 -> LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f)) {
                item(key = "collection_toggle") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("合集功能", style = MaterialTheme.typography.titleMedium)
                                    Text("关闭后仅保留纯文件管理模式", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = prefs.collectionsEnabled,
                                    onCheckedChange = { vm.setCollectionsEnabled(it) },
                                    modifier = Modifier.testTag("settings_collections_switch")
                                )
                            }
                            if (prefs.collectionsEnabled) {
                                HorizontalDivider()
                                Text("合集扫描范围", style = MaterialTheme.typography.labelLarge)
                                val candidates = listOf(
                                    "/storage/emulated/0/Download" to "Download",
                                    "/storage/emulated/0/Documents" to "Documents",
                                    "/storage/emulated/0/Pictures" to "Pictures",
                                    "/storage/emulated/0/Movies" to "Movies",
                                    "/storage/emulated/0/Music" to "Music"
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(candidates, key = { it.first }) { (p, label) ->
                                        val selected = p in prefs.collectionScanRoots
                                        FilterChip(
                                            selected = selected,
                                            onClick = { vm.toggleCollectionScanRoot(p) },
                                            border = FilterChipDefaults.filterChipBorder(enabled = true, selected = selected),
                                            leadingIcon = if (selected) { { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(15.dp)) } } else null,
                                            label = { Text(label) }
                                        )
                                    }
                                }
                                Text(
                                    if (prefs.collectionScanRoots.isEmpty()) "未勾选则扫描全盘" else "已限定 ${prefs.collectionScanRoots.size} 个目录",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                item(key = "perm") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("存储与权限诊断", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (hasAllFilesAccess) "已授予全盘文件管理权限（Local FS 原子移动与全盘扫描已就绪）"
                                else "未授予全盘管理权限：可授予全盘权限，或使用零权限 SAF 目录树授权运行核心功能",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!hasAllFilesAccess) {
                                    Button(onClick = onRequestAllFilesAccess, modifier = Modifier.weight(1f)) {
                                        Text("授予全盘权限")
                                    }
                                }
                                OutlinedButton(onClick = onRequestSafTree, modifier = Modifier.weight(1f)) {
                                    Text("授权 SAF 目录树")
                                }
                            }
                            if (prefs.safTreeUris.isNotEmpty()) {
                                Text("已授权 ${prefs.safTreeUris.size} 个 SAF 持久化目录树", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }

                item(key = "browser_prefs") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("文件浏览与后台监听", style = MaterialTheme.typography.titleMedium)
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("显示隐藏文件（.开头文件与目录）")
                                    Text("包含 .nomedia、.git 等隐藏项", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = prefs.showHiddenFiles,
                                    onCheckedChange = { vm.toggleShowHiddenFiles() },
                                    modifier = Modifier.testTag("settings_hidden_files_switch")
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("目录置顶排序", modifier = Modifier.weight(1f))
                                Switch(checked = prefs.foldersFirst, onCheckedChange = { vm.setFoldersFirst(it) })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("列表显示文件创建日期", modifier = Modifier.weight(1f))
                                Switch(checked = prefs.showFileCreatedDate, onCheckedChange = { vm.setShowCreatedDate(it) })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("WorkManager 后台低耗能增量扫描")
                                    Text("仅在电量充沛时定时增量更新合集", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = prefs.autoBackgroundScan, onCheckedChange = { vm.setAutoBackgroundScan(it) })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("Android 12+ 动态取色 (Material You)", modifier = Modifier.weight(1f))
                                Switch(checked = prefs.dynamicColor, onCheckedChange = { vm.setDynamicColor(it) })
                            }
                        }
                    }
                }

                item(key = "verify_prefs") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("复制/移动安全校验级别", style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                VerificationLevel.entries.forEach { lvl ->
                                    FilterChip(
                                        selected = prefs.verificationLevel == lvl,
                                        onClick = { vm.setVerificationLevel(lvl) },
                                        label = { Text(lvl.displayName) }
                                    )
                                }
                            }
                            HorizontalDivider()
                            Text("合集自动确认置信度阈值: ${(prefs.confirmThreshold * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                            Slider(
                                value = prefs.confirmThreshold,
                                onValueChange = { vm.setThresholds(it, prefs.pendingThreshold) },
                                valueRange = 0.65f..0.95f
                            )
                            Text("待确认最低阈值: ${(prefs.pendingThreshold * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                            Slider(
                                value = prefs.pendingThreshold,
                                onValueChange = { vm.setThresholds(prefs.confirmThreshold, it) },
                                valueRange = 0.35f..0.75f
                            )
                        }
                    }
                }

                item(key = "ai_config") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("AI 助手", style = MaterialTheme.typography.titleMedium)
                                    Text("自定义兼容 OpenAI 的接口", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = prefs.aiEnabled,
                                    onCheckedChange = { vm.setAiEnabled(it) }
                                )
                            }
                            if (prefs.aiEnabled) {
                                OutlinedTextField(
                                    value = aiBaseUrlInput,
                                    onValueChange = { aiBaseUrlInput = it },
                                    label = { Text("接口地址") },
                                    placeholder = { Text("https://api.openai.com/v1") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = aiApiKeyInput,
                                    onValueChange = { aiApiKeyInput = it },
                                    label = { Text("API Key") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = aiModelInput,
                                    onValueChange = { aiModelInput = it },
                                    label = { Text("模型名称") },
                                    placeholder = { Text("gpt-4o-mini / deepseek-chat / qwen2.5") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        onClick = { vm.testAiConnection(aiBaseUrlInput, aiApiKeyInput, aiModelInput) },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("测试连接") }
                                    Button(
                                        onClick = { vm.setAiConfig(aiBaseUrlInput, aiApiKeyInput, aiModelInput) },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("保存配置") }
                                }
                                HorizontalDivider()
                                Text("Skill 列表 (${aiSkills.count { it.enabled }}/${aiSkills.size} 启用)", style = MaterialTheme.typography.labelLarge)
                                aiSkills.forEach { sk ->
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Checkbox(checked = sk.enabled, onCheckedChange = { vm.toggleAiSkill(sk.id) })
                                        Text(sk.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                        if (!sk.isBuiltIn) {
                                            IconButton(onClick = { vm.deleteAiSkill(sk.id) }) {
                                                Icon(Icons.Default.DeleteOutline, contentDescription = "删除 Skill", tint = SemanticDanger)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "localsend_alias") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("LocalSend 设备名称", style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(value = aliasInput, onValueChange = { aliasInput = it }, singleLine = true, modifier = Modifier.weight(1f))
                                Button(onClick = { vm.setDeviceAlias(aliasInput); vm.emitMessage("已更新设备名称") }) { Text("保存") }
                            }
                        }
                    }
                }

                item(key = "backup_cache") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("备份恢复与缓存", style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { vm.exportBackupJson() }, modifier = Modifier.weight(1f)) { Text("导出合集备份") }
                                OutlinedButton(onClick = onImportBackupPicker, modifier = Modifier.weight(1f)) { Text("导入备份恢复") }
                            }
                            OutlinedButton(onClick = { vm.clearThumbnailAndPreviewCache() }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.CleaningServices, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("一键清理缩略图与预览缓存")
                            }
                        }
                    }
                }
            }

            1 -> {
                val clipboardMgr = LocalClipboardManager.current
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("加密压缩包密码本", style = MaterialTheme.typography.titleSmall)
                            Text("使用 AndroidKeyStore AES-GCM 本机加密保存，解压支持一键自动试密", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(8.dp))
                        FilledTonalButton(onClick = { showAddPasswordDialog = true }, modifier = Modifier.testTag("add_vault_password_btn")) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("添加")
                        }
                    }
                    if (archivePasswords.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("密码本为空，可在解压/打包时一键记住密码或点击右上角添加。", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                        }
                    } else {
                        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                            items(archivePasswords, key = { it.id }) { entry ->
                                var revealed by remember { mutableStateOf(false) }
                                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.VpnKey, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(entry.label, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                if (revealed) entry.password else "••••••••",
                                                fontFamily = MonoFontFamily,
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                            Text("已自动/手动匹配 ${entry.usedCount} 次", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        IconButton(onClick = { revealed = !revealed }) {
                                            Icon(if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "显示或隐藏密码")
                                        }
                                        IconButton(onClick = {
                                            clipboardMgr.setText(AnnotatedString(entry.password))
                                            vm.emitMessage("已复制「${entry.label}」密码")
                                        }) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "复制密码")
                                        }
                                        IconButton(onClick = { vm.removeArchivePassword(entry.id) }) {
                                            Icon(Icons.Default.DeleteOutline, contentDescription = "删除密码", tint = SemanticDanger)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            2 -> Column(modifier = Modifier.weight(1f)) {
                if (trashEntries.isNotEmpty()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("保留最近 30 天删除项", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(
                            onClick = { vm.emptyTrash() },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = SemanticDanger)
                        ) { Text("清空回收站") }
                    }
                }
                if (trashEntries.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("回收站为空", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        items(trashEntries, key = { it.id }) { entry ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(entry.displayName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(4.dp)) {
                                            Text(entry.trashType.displayName, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                        }
                                    }
                                    Text("${HashUtils.formatSize(entry.size)}", style = MaterialTheme.typography.labelSmall)
                                    ClickablePathRow(
                                        path = entry.originalPath,
                                        isDirectory = false,
                                        prefixLabel = "原位置: ",
                                        onOpenPath = onOpenFolder
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { vm.restoreTrash(entry, ConflictPolicy.KEEP_BOTH) }, modifier = Modifier.weight(1f)) { Text("恢复") }
                                        OutlinedButton(onClick = { vm.deleteTrashForever(entry) }, colors = ButtonDefaults.outlinedButtonColors(contentColor = SemanticDanger), modifier = Modifier.weight(1f)) { Text("彻底删除") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            3 -> Column(modifier = Modifier.weight(1f)) {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("统一任务队列", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.taskQueue.clearFinished() }) { Text("清除已完成") }
                }
                if (tasks.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无运行中或历史任务", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        items(tasks, key = { it.id }) { task ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(task.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        if (task.isRunning) {
                                            TextButton(onClick = { vm.taskQueue.cancel(task.id) }) { Text("取消") }
                                        }
                                    }
                                    if (task.isRunning) {
                                        if (task.isIndeterminate) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        else LinearProgressIndicator(progress = { task.processed.toFloat() / task.total.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
                                    }
                                    Text(task.detail, style = MaterialTheme.typography.bodySmall, color = if (task.isFailed) SemanticDanger else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            4 -> if (plans.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("暂无整理计划（可在存储查账中选择重复文件或残留项存为计划，支持一键应用与回滚）", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    items(plans, key = { it.id }) { plan ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(plan.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(4.dp)) {
                                        Text(plan.status.displayName, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                    }
                                }
                                Text("包含 ${plan.actionCount} 项原子整理动作", style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (plan.status == OrganizePlanStatus.DRAFT || plan.status == OrganizePlanStatus.FAILED) {
                                        Button(onClick = { vm.applyOrganizePlan(plan.id) }, modifier = Modifier.weight(1f)) { Text("执行应用") }
                                    }
                                    if (plan.status == OrganizePlanStatus.APPLIED) {
                                        OutlinedButton(onClick = { vm.rollbackOrganizePlan(plan.id) }, modifier = Modifier.weight(1f)) { Text("事务回滚") }
                                    }
                                    IconButton(onClick = { vm.deleteOrganizePlan(plan.id) }) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "删除计划")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            5 -> if (memories.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("暂无正/负向纠正记忆（在待确认页面修改类型或否定后自动记录）", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    items(memories, key = { it.id }) { mem ->
                        ListItem(
                            headlineContent = { Text("${mem.action.name}: ${mem.pattern}") },
                            supportingContent = { Text("${mem.patternType.name} ${mem.correctedType?.displayName ?: ""}") },
                            trailingContent = {
                                IconButton(onClick = { vm.deleteCorrectionMemory(mem.id) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "删除记忆")
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showAddPasswordDialog) {
        var label by remember { mutableStateOf("") }
        var pw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddPasswordDialog = false },
            title = { Text("添加解压密码到密码本") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("备注名称（如 漫画组通用密码）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = pw,
                        onValueChange = { pw = it },
                        label = { Text("密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.addArchivePassword(label, pw)
                    showAddPasswordDialog = false
                }) { Text("加密保存") }
            },
            dismissButton = { TextButton(onClick = { showAddPasswordDialog = false }) { Text("取消") } }
        )
    }
}
