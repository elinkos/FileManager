package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.example.core.ai.AiSkill
import com.example.ui.MainViewModel
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SemanticDanger

@Composable
fun AiAssistantScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onRunSearchQuery: (String) -> Unit
) {
    val prefs by vm.prefs.collectAsState()
    val skills by vm.aiSkills.collectAsState()
    val response by vm.aiResponse.collectAsState()
    val loading by vm.aiLoading.collectAsState()
    val error by vm.aiError.collectAsState()
    val tabs by vm.tabs.collectAsState()
    val activeTabIndex by vm.activeTabIndex.collectAsState()
    val tabEntries by vm.tabEntries.collectAsState()

    val currentTab = tabs.getOrNull(activeTabIndex)
    val currentEntries = currentTab?.let { tabEntries[it.id].orEmpty() }.orEmpty()

    var selectedSkillId by remember(skills) { mutableStateOf(skills.firstOrNull { it.enabled }?.id ?: "") }
    val selectedSkill = remember(skills, selectedSkillId) {
        skills.firstOrNull { it.id == selectedSkillId } ?: skills.firstOrNull()
    }

    var promptText by remember { mutableStateOf("") }
    var includeCurrentDirMeta by remember { mutableStateOf(true) }
    var showAddSkillDialog by remember { mutableStateOf(false) }

    val clipboardMgr = LocalClipboardManager.current

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("AI 助手", style = MaterialTheme.typography.titleLarge)
                    Text(
                        if (prefs.aiEnabled && prefs.aiBaseUrl.isNotBlank()) prefs.aiModel.ifBlank { "未设模型" }
                        else "未开启",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { showAddSkillDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = "新建 Skill")
                }
                IconButton(onClick = onOpenAiSettings) {
                    Icon(Icons.Default.Tune, contentDescription = "配置接口")
                }
            }
        }

        if (!prefs.aiEnabled || prefs.aiBaseUrl.isBlank()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("AI 助手默认关闭", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "开启后可自定义任意兼容 OpenAI 的接口地址、密钥和模型，仅发送文件名等元数据，不上传文件内容。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = onOpenAiSettings) {
                        Icon(Icons.Default.Tune, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("前往配置")
                    }
                }
            }
        } else {
            // Skills Strip
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(skills.filter { it.enabled }, key = { it.id }) { sk ->
                    val sel = sk.id == selectedSkill?.id
                    FilterChip(
                        selected = sel,
                        onClick = { selectedSkillId = sk.id },
                        border = FilterChipDefaults.filterChipBorder(enabled = true, selected = sel),
                        label = { Text(sk.name) }
                    )
                }
            }

            // Input Card
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = promptText,
                        onValueChange = { promptText = it },
                        placeholder = { Text("输入需求，例如：找出上个月大于50MB的漫画压缩包") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = includeCurrentDirMeta,
                            onClick = { includeCurrentDirMeta = !includeCurrentDirMeta },
                            border = FilterChipDefaults.filterChipBorder(enabled = true, selected = includeCurrentDirMeta),
                            leadingIcon = if (includeCurrentDirMeta) {
                                { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(15.dp)) }
                            } else null,
                            label = { Text("附带当前目录 ${currentEntries.size} 项") }
                        )
                        Spacer(Modifier.weight(1f))
                        Button(
                            enabled = !loading && selectedSkill != null,
                            onClick = {
                                val meta = if (includeCurrentDirMeta && currentEntries.isNotEmpty()) {
                                    buildString {
                                        append("目录: ").append(currentTab?.currentRef?.path ?: "").append("\n")
                                        currentEntries.take(80).forEach { n ->
                                            append(if (n.isDirectory) "[目录] " else "[文件] ")
                                            append(n.name)
                                            if (!n.isDirectory) append(" (").append(n.size).append("B)")
                                            append("\n")
                                        }
                                    }
                                } else null
                                vm.runAiSkill(selectedSkill!!, promptText, meta)
                            }
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (loading) "请求中" else "发送")
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Response Output
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (loading) {
                    item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
                }
                error?.let { err ->
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = SemanticDanger.copy(alpha = 0.1f))) {
                            Text(err, color = SemanticDanger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
                if (response.isNotBlank()) {
                    item {
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(selectedSkill?.name ?: "结果", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                SelectionContainer {
                                    Text(response, style = MaterialTheme.typography.bodyMedium, fontFamily = if (selectedSkill?.id == "skill_search") MonoFontFamily else null)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = {
                                        clipboardMgr.setText(AnnotatedString(response))
                                        vm.emitMessage("已复制结果")
                                    }) { Text("复制") }
                                    if (selectedSkill?.id == "skill_search") {
                                        Button(onClick = { onRunSearchQuery(response.lineSequence().firstOrNull().orEmpty().trim()) }) {
                                            Text("用于搜索")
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

    if (showAddSkillDialog) {
        var name by remember { mutableStateOf("") }
        var prompt by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddSkillDialog = false },
            title = { Text("新建 Skill") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(value = prompt, onValueChange = { prompt = it }, label = { Text("系统指令") }, minLines = 3, maxLines = 6)
                }
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank() && prompt.isNotBlank(),
                    onClick = {
                        vm.addCustomAiSkill(name, prompt)
                        showAddSkillDialog = false
                    }
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showAddSkillDialog = false }) { Text("取消") } }
        )
    }
}
