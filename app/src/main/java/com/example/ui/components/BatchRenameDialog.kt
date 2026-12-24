package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.core.model.*
import com.example.core.rename.BatchRenamer
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SemanticDanger
import com.example.ui.theme.SemanticSuccess
import java.util.UUID

private val builtInFfPresets: List<Pair<String, List<RenameRule>>> by lazy {
    listOf(
        "001_原名" to listOf(
            RenameRule.SequenceNumber(id = "bi_seq", start = 1, step = 1, padding = 3, atStart = true, separator = "_")
        ),
        "合集_序号" to listOf(
            RenameRule.TemplateVars(id = "bi_col", pattern = "{CollectionName}_{Index}")
        ),
        "拍摄日期_机型" to listOf(
            RenameRule.TemplateVars(id = "bi_exif", pattern = "{EXIF:DateTaken}_{EXIF:Model}_{Index}")
        ),
        "歌手 - 歌名" to listOf(
            RenameRule.TemplateVars(id = "bi_id3", pattern = "{ID3:Artist} - {ID3:Title}")
        ),
        "清理[标签]括号" to listOf(
            RenameRule.FindReplace(id = "bi_clean", find = """\[.*?\]|\(.*?\)""", replace = "", useRegex = true)
        )
    )
}

@Composable
fun BatchRenameDialog(
    nodes: List<FileNode>,
    collectionName: String? = null,
    presets: List<RenamePreset> = emptyList(),
    preloadMeta: (suspend (List<FileNode>) -> Unit)? = null,
    buildPreview: (List<FileNode>, List<RenameRule>, String?, RenameSortBy) -> List<RenamePreviewItem>,
    onSavePreset: (String, List<RenameRule>) -> Unit = { _, _ -> },
    onDeletePreset: (String) -> Unit = {},
    onExecute: (List<RenamePreviewItem>) -> Unit,
    onDismiss: () -> Unit
) {
    var rules by remember {
        mutableStateOf<List<RenameRule>>(
            listOf(
                RenameRule.SequenceNumber(id = "r_seq", start = 1, step = 1, padding = 3, atStart = true, separator = "_")
            )
        )
    }
    var sortBy by remember { mutableStateOf(RenameSortBy.NATURAL_NAME) }
    var showSavePreset by remember { mutableStateOf(false) }
    var metaVersion by remember { mutableIntStateOf(0) }

    LaunchedEffect(nodes) {
        if (preloadMeta != null && nodes.isNotEmpty()) {
            preloadMeta(nodes)
            metaVersion++
        }
    }

    val preview = remember(nodes, rules, collectionName, sortBy, metaVersion) {
        buildPreview(nodes, rules, collectionName, sortBy)
    }
    val hasConflicts = preview.any { it.hasConflict }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.DriveFileRenameOutline, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("批量更名 · 菲菲规则管道 (${nodes.size} 项)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { showSavePreset = true }) { Text("存为预设") }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "关闭") }
                }

                // Sort & Built-in + Saved Presets
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(RenameSortBy.entries, key = { it.name }) { s ->
                        FilterChip(
                            selected = sortBy == s,
                            onClick = { sortBy = s },
                            label = { Text("排序: ${s.displayName}") }
                        )
                    }
                    items(builtInFfPresets, key = { "bi_${it.first}" }) { (name, presetRules) ->
                        AssistChip(
                            onClick = { rules = presetRules },
                            label = { Text("模板: $name") }
                        )
                    }
                    items(presets, key = { "preset_${it.name}" }) { p ->
                        InputChip(
                            selected = false,
                            onClick = {
                                val loaded = BatchRenamer.deserializeRules(p.rulesJson)
                                if (loaded.isNotEmpty()) rules = loaded
                            },
                            label = { Text("预设: ${p.name}") },
                            trailingIcon = {
                                IconButton(
                                    onClick = { onDeletePreset(p.name) },
                                    modifier = Modifier.size(16.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "删除预设", modifier = Modifier.size(12.dp))
                                }
                            }
                        )
                    }
                }

                // Add Rule Chips
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item(key = "add_fr") {
                        AssistChip(
                            onClick = {
                                rules = rules + RenameRule.FindReplace(
                                    id = UUID.randomUUID().toString().take(6),
                                    find = "",
                                    replace = ""
                                )
                            },
                            label = { Text("+ 查找/替换/删段") }
                        )
                    }
                    item(key = "add_affix") {
                        AssistChip(
                            onClick = {
                                rules = rules + RenameRule.InsertAffix(
                                    id = UUID.randomUUID().toString().take(6),
                                    prefix = "",
                                    suffix = ""
                                )
                            },
                            label = { Text("+ 前后缀/指定位置插入") }
                        )
                    }
                    item(key = "add_seq") {
                        AssistChip(
                            onClick = {
                                rules = rules + RenameRule.SequenceNumber(
                                    id = UUID.randomUUID().toString().take(6)
                                )
                            },
                            label = { Text("+ 序号/步长/补零") }
                        )
                    }
                    item(key = "add_tpl") {
                        AssistChip(
                            onClick = {
                                rules = rules + RenameRule.TemplateVars(
                                    id = UUID.randomUUID().toString().take(6),
                                    pattern = "{CollectionName}_{Index}"
                                )
                            },
                            label = { Text("+ EXIF/ID3/合集模板") }
                        )
                    }
                    item(key = "add_case") {
                        AssistChip(
                            onClick = {
                                rules = rules + RenameRule.CaseAndExt(
                                    id = UUID.randomUUID().toString().take(6)
                                )
                            },
                            label = { Text("+ 大小写/扩展名") }
                        )
                    }
                }

                // Ordered Rules Stack
                LazyColumn(
                    modifier = Modifier.heightIn(max = 240.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(rules, key = { _, r -> r.id }) { idx, rule ->
                        RuleEditorCard(
                            rule = rule,
                            canMoveUp = idx > 0,
                            canMoveDown = idx < rules.lastIndex,
                            onUpdate = { updated ->
                                rules = rules.mapIndexed { i, r -> if (i == idx) updated else r }
                            },
                            onMoveUp = {
                                val mut = rules.toMutableList()
                                val item = mut.removeAt(idx)
                                mut.add(idx - 1, item)
                                rules = mut
                            },
                            onMoveDown = {
                                val mut = rules.toMutableList()
                                val item = mut.removeAt(idx)
                                mut.add(idx + 1, item)
                                rules = mut
                            },
                            onDelete = {
                                rules = rules.filterIndexed { i, _ -> i != idx }
                            }
                        )
                    }
                }

                HorizontalDivider()
                Text("实时对比预览（自动拦截重名/非法字符，同步更新合集）", style = MaterialTheme.typography.labelMedium)

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(preview, key = { it.originalPath }) { item ->
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (item.hasConflict) SemanticDanger.copy(alpha = 0.1f)
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                                Text(item.originalName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.SubdirectoryArrowRight, contentDescription = null, modifier = Modifier.size(16.dp), tint = if (item.hasConflict) SemanticDanger else SemanticSuccess)
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        item.targetName,
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        color = if (item.hasConflict) SemanticDanger else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                item.conflictReason?.let {
                                    Text("冲突: $it", style = MaterialTheme.typography.labelSmall, color = SemanticDanger)
                                }
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                    Button(
                        onClick = {
                            onExecute(preview)
                            onDismiss()
                        },
                        enabled = !hasConflicts && preview.any { it.originalName != it.targetName },
                        modifier = Modifier.weight(1f).testTag("apply_batch_rename_button")
                    ) {
                        Text("原子执行更名")
                    }
                }
            }
        }
    }

    if (showSavePreset) {
        var presetName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSavePreset = false },
            title = { Text("保存更名规则预设") },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("预设名称") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    onSavePreset(presetName, rules)
                    showSavePreset = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showSavePreset = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun RuleEditorCard(
    rule: RenameRule,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onUpdate: (RenameRule) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = rule.enabled,
                    onCheckedChange = { c ->
                        onUpdate(
                            when (rule) {
                                is RenameRule.FindReplace -> rule.copy(enabled = c)
                                is RenameRule.InsertAffix -> rule.copy(enabled = c)
                                is RenameRule.SequenceNumber -> rule.copy(enabled = c)
                                is RenameRule.CaseAndExt -> rule.copy(enabled = c)
                                is RenameRule.TemplateVars -> rule.copy(enabled = c)
                            }
                        )
                    }
                )
                Text(
                    when (rule) {
                        is RenameRule.FindReplace -> "查找替换 / 通配正则 / 位置删段"
                        is RenameRule.InsertAffix -> "前后缀 / 指定位置插入"
                        is RenameRule.SequenceNumber -> "序列化编号"
                        is RenameRule.CaseAndExt -> "大小写与扩展名"
                        is RenameRule.TemplateVars -> "变量模板 (EXIF/ID3/合集)"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f)
                )
                if (canMoveUp) IconButton(onClick = onMoveUp) { Icon(Icons.Default.ArrowUpward, contentDescription = "上移") }
                if (canMoveDown) IconButton(onClick = onMoveDown) { Icon(Icons.Default.ArrowDownward, contentDescription = "下移") }
                IconButton(onClick = onDelete) { Icon(Icons.Default.DeleteOutline, contentDescription = "移除规则") }
            }

            when (rule) {
                is RenameRule.FindReplace -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(value = rule.find, onValueChange = { onUpdate(rule.copy(find = it)) }, label = { Text("查找") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = rule.replace, onValueChange = { onUpdate(rule.copy(replace = it)) }, label = { Text("替换为") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = rule.deleteFromStartOffset?.toString() ?: "",
                            onValueChange = { onUpdate(rule.copy(deleteFromStartOffset = it.toIntOrNull())) },
                            label = { Text("删段起点") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = if (rule.deleteCount > 0) rule.deleteCount.toString() else "",
                            onValueChange = { onUpdate(rule.copy(deleteCount = it.toIntOrNull() ?: 0)) },
                            label = { Text("删段长度") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = rule.deleteFromEnd,
                                onClick = { onUpdate(rule.copy(deleteFromEnd = !rule.deleteFromEnd)) },
                                label = { Text(if (rule.deleteFromEnd) "从右往左删" else "从左往右删") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = rule.ignoreCase,
                                onClick = { onUpdate(rule.copy(ignoreCase = !rule.ignoreCase)) },
                                label = { Text("忽略大小写") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = rule.useWildcard,
                                onClick = { onUpdate(rule.copy(useWildcard = !rule.useWildcard, useRegex = false)) },
                                label = { Text("通配符 *?") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = rule.useRegex,
                                onClick = { onUpdate(rule.copy(useRegex = !rule.useRegex, useWildcard = false)) },
                                label = { Text("正则") }
                            )
                        }
                    }
                }
                is RenameRule.InsertAffix -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(value = rule.prefix, onValueChange = { onUpdate(rule.copy(prefix = it)) }, label = { Text("前缀") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = rule.suffix, onValueChange = { onUpdate(rule.copy(suffix = it)) }, label = { Text("后缀") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = rule.insertOffset?.toString() ?: "",
                            onValueChange = { onUpdate(rule.copy(insertOffset = it.toIntOrNull())) },
                            label = { Text("在第N字后插入") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = rule.insertText,
                            onValueChange = { onUpdate(rule.copy(insertText = it)) },
                            label = { Text("插入文本") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is RenameRule.SequenceNumber -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = rule.start.toString(), onValueChange = { onUpdate(rule.copy(start = it.toIntOrNull() ?: 1)) }, label = { Text("起始") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = rule.step.toString(), onValueChange = { onUpdate(rule.copy(step = (it.toIntOrNull() ?: 1).coerceAtLeast(1))) }, label = { Text("步长") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = rule.padding.toString(), onValueChange = { onUpdate(rule.copy(padding = it.toIntOrNull() ?: 3)) }, label = { Text("位数") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = rule.separator, onValueChange = { onUpdate(rule.copy(separator = it)) }, label = { Text("分隔符") }, singleLine = true, modifier = Modifier.weight(1f))
                        FilterChip(selected = rule.atStart, onClick = { onUpdate(rule.copy(atStart = !rule.atStart)) }, label = { Text(if (rule.atStart) "编号前置" else "编号后置") })
                    }
                }
                is RenameRule.TemplateVars -> {
                    OutlinedTextField(
                        value = rule.pattern,
                        onValueChange = { onUpdate(rule.copy(pattern = it)) },
                        label = { Text("模板") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val vars = listOf("{CollectionName}", "{ParentDir}", "{Index}", "{Date}", "{Name}", "{EXIF:DateTaken}", "{EXIF:Model}", "{ID3:Artist}", "{ID3:Album}", "{ID3:Title}", "{ID3:Track}")
                        items(vars, key = { it }) { v ->
                            AssistChip(onClick = { onUpdate(rule.copy(pattern = rule.pattern + v)) }, label = { Text(v, fontFamily = MonoFontFamily) })
                        }
                    }
                }
                is RenameRule.CaseAndExt -> {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        items(CaseMode.entries, key = { it.name }) { m ->
                            FilterChip(selected = rule.caseMode == m, onClick = { onUpdate(rule.copy(caseMode = m)) }, label = { Text(m.label) })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = rule.newExtension ?: "",
                            onValueChange = { onUpdate(rule.copy(newExtension = it.ifBlank { null }, removeExtension = false)) },
                            label = { Text("修改扩展名 (如 jpg)") },
                            singleLine = true,
                            enabled = !rule.removeExtension,
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = rule.removeExtension,
                            onClick = { onUpdate(rule.copy(removeExtension = !rule.removeExtension)) },
                            label = { Text("移除扩展名") }
                        )
                    }
                }
            }
        }
    }
}
