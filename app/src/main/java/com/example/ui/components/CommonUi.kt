package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.core.backend.HashUtils
import com.example.core.backend.IoDispatchers
import com.example.core.model.*
import com.example.ui.ConflictDialogState
import com.example.ui.PreviewModalState
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SemanticSuccess
import com.example.ui.theme.SemanticWarning
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object PathFormatter {
    private const val PRIMARY_PREFIX = "/storage/emulated/0"

    fun displayPath(rawPath: String): String {
        return when {
            rawPath == PRIMARY_PREFIX -> "内部存储"
            rawPath.startsWith("$PRIMARY_PREFIX/") -> "内部存储/" + rawPath.removePrefix("$PRIMARY_PREFIX/")
            rawPath.startsWith("/storage/") -> rawPath.removePrefix("/storage/")
            else -> rawPath
        }
    }

    /**
     * Preserves head ("内部存储") and tail ("parent/filename"), eliding middle segments
     * so mobile screens always show the actual target folder/file name.
     */
    fun middleEllipsis(rawPath: String, maxChars: Int = 38): String {
        val pretty = displayPath(rawPath)
        if (pretty.length <= maxChars) return pretty
        val parts = pretty.split('/').filter { it.isNotEmpty() }
        if (parts.size <= 2) {
            val keepTail = (maxChars - 6).coerceAtLeast(10)
            return pretty.take(5) + "…" + pretty.takeLast(keepTail)
        }
        val head = parts.first()
        val tailTwo = parts.takeLast(2).joinToString("/")
        val candidate = "$head/…/$tailTwo"
        if (candidate.length <= maxChars) return candidate
        val tailOne = parts.last()
        val shortCandidate = "$head/…/$tailOne"
        return if (shortCandidate.length <= maxChars) shortCandidate
        else "$head/…/${tailOne.takeLast((maxChars - head.length - 4).coerceAtLeast(8))}"
    }

    data class BreadcrumbSegment(val label: String, val fullPath: String)

    fun toBreadcrumbs(rawPath: String): List<BreadcrumbSegment> {
        if (rawPath.startsWith(PRIMARY_PREFIX)) {
            val rest = rawPath.removePrefix(PRIMARY_PREFIX).trimStart('/')
            val list = mutableListOf(BreadcrumbSegment("内部存储", PRIMARY_PREFIX))
            if (rest.isNotEmpty()) {
                var acc = PRIMARY_PREFIX
                for (seg in rest.split('/').filter { it.isNotEmpty() }) {
                    acc = "$acc/$seg"
                    list.add(BreadcrumbSegment(seg, acc))
                }
            }
            return list
        }
        val parts = rawPath.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return listOf(BreadcrumbSegment("/", "/"))
        val list = mutableListOf<BreadcrumbSegment>()
        var acc = if (rawPath.startsWith("/")) "" else ""
        for (seg in parts) {
            acc = if (rawPath.startsWith("/")) "$acc/$seg" else if (acc.isEmpty()) seg else "$acc/$seg"
            list.add(BreadcrumbSegment(seg, acc))
        }
        return list
    }

    fun targetFolderForJump(rawPath: String, isDirectory: Boolean): String {
        if (isDirectory) return rawPath
        val f = File(rawPath)
        if (f.exists() && f.isDirectory) return f.absolutePath
        return rawPath.substringBeforeLast('/', rawPath).ifBlank { rawPath }
    }
}

@Composable
fun ScrollableBreadcrumbBar(
    path: String,
    onNavigateToPath: (String) -> Unit,
    onCopyPath: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val segments = remember(path) { PathFormatter.toBreadcrumbs(path) }
    val listState = rememberLazyListState()
    var showFullDialog by remember { mutableStateOf(false) }

    LaunchedEffect(segments.size, path) {
        if (segments.isNotEmpty()) {
            listState.animateScrollToItem(segments.lastIndex)
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
    ) {
        LazyRow(
            state = listState,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(segments, key = { idx, seg -> "${idx}_${seg.fullPath}" }) { idx, seg ->
                val isLast = idx == segments.lastIndex
                Text(
                    text = seg.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isLast) FontWeight.Bold else FontWeight.Normal,
                    color = if (isLast) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onNavigateToPath(seg.fullPath) }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
                if (!isLast) {
                    Icon(
                        Icons.Default.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        IconButton(
            onClick = { showFullDialog = true },
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                Icons.Default.EditLocationAlt,
                contentDescription = "查看、复制或输入跳转路径",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (showFullDialog) {
        val clipboardMgr = LocalClipboardManager.current
        var pathInput by remember(path) { mutableStateOf(path) }
        AlertDialog(
            onDismissRequest = { showFullDialog = false },
            title = { Text("完整路径与跳转") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SelectionContainer {
                            Text(
                                text = path,
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = pathInput,
                        onValueChange = { pathInput = it },
                        label = { Text("编辑路径后可直接跳转") },
                        singleLine = false,
                        maxLines = 4,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        clipboardMgr.setText(AnnotatedString(path))
                        onCopyPath(path)
                        showFullDialog = false
                    }) { Text("复制") }
                    Button(onClick = {
                        val target = pathInput.trim()
                        if (target.isNotEmpty()) onNavigateToPath(target)
                        showFullDialog = false
                    }) { Text("跳转") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showFullDialog = false }) { Text("关闭") }
            }
        )
    }
}

@Composable
fun ClickablePathRow(
    path: String,
    isDirectory: Boolean = false,
    prefixLabel: String? = null,
    onOpenPath: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboardMgr = LocalClipboardManager.current
    var expanded by remember(path) { mutableStateOf(false) }
    val display = remember(path, expanded) {
        if (expanded) path else PathFormatter.middleEllipsis(path, 40)
    }
    val jumpPath = remember(path, isDirectory) { PathFormatter.targetFolderForJump(path, isDirectory) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onOpenPath(jumpPath) }
                    .padding(vertical = 4.dp, horizontal = 2.dp)
            ) {
                Icon(
                    Icons.Default.SubdirectoryArrowRight,
                    contentDescription = "进入目录",
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (prefixLabel != null) "$prefixLabel$display" else display,
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            IconButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.UnfoldMore,
                    contentDescription = if (expanded) "收起路径" else "展开完整路径",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (expanded) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
            ) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SelectionContainer {
                        Text(
                            text = path,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = Int.MAX_VALUE
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = { clipboardMgr.setText(AnnotatedString(path)) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) { Text("复制完整路径") }
                        TextButton(
                            onClick = { onOpenPath(jumpPath) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) { Text("进入所在目录") }
                    }
                }
            }
        }
    }
}

@Composable
fun BorderedToggleIconButton(
    checked: Boolean,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val borderColor = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
    val bgColor = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
    val fgColor = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
        border = BorderStroke(if (checked) 1.5.dp else 1.dp, borderColor),
        modifier = modifier.size(38.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = contentDescription, tint = fgColor, modifier = Modifier.size(19.dp))
        }
    }
}

@Composable
fun CollectionTypeBadge(type: CollectionType, modifier: Modifier = Modifier) {
    val (bg, fg) = when (type) {
        CollectionType.COMIC -> Color(0xFFCCFBF1) to Color(0xFF0F766E)
        CollectionType.ALBUM -> Color(0xFFFEF3C7) to Color(0xFFB45309)
        CollectionType.SERIES -> Color(0xFFE0E7FF) to Color(0xFF3730A3)
        CollectionType.COURSE, CollectionType.PROJECT -> Color(0xFFDCFCE7) to Color(0xFF15803D)
        CollectionType.PHOTO_SET -> Color(0xFFFCE7F3) to Color(0xFFBE185D)
        CollectionType.ARCHIVE -> Color(0xFFF1F5F9) to Color(0xFF334155)
        CollectionType.UNKNOWN -> Color(0xFFF1F5F9) to Color(0xFF64748B)
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
    ) {
        Text(
            text = type.displayName,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun ConfidencePill(confidence: Float, modifier: Modifier = Modifier) {
    val pct = (confidence * 100).toInt()
    val color = when {
        confidence >= 0.80f -> SemanticSuccess
        confidence >= 0.55f -> SemanticWarning
        else -> MaterialTheme.colorScheme.outline
    }
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
    ) {
        Text(
            text = "置信度 $pct%",
            color = color,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun ConflictPolicyDialog(
    state: ConflictDialogState,
    onDismiss: () -> Unit
) {
    var selected by remember { mutableStateOf(ConflictPolicy.KEEP_BOTH) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(state.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(state.message, style = MaterialTheme.typography.bodyMedium)
                ConflictPolicy.entries.forEach { policy ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { selected = policy }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected == policy, onClick = { selected = policy })
                        Spacer(Modifier.width(8.dp))
                        Text(policy.displayName, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { state.onConfirm(selected) },
                modifier = Modifier.testTag("conflict_confirm_button")
            ) {
                Text("确认执行")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
fun FilePreviewModal(
    state: PreviewModalState,
    savedPasswords: List<ArchivePasswordEntry> = emptyList(),
    onDismiss: () -> Unit,
    onOpenExternal: (FileNode) -> Unit,
    onOpenFolder: (String) -> Unit = {},
    onComputeHashes: (FileNode) -> Unit,
    onComputeFolderSize: (FileNode) -> Unit = {},
    onToggleNomedia: (FileRef) -> Unit = {},
    onSaveText: (FileNode, String, String) -> Unit,
    onReloadArchiveCharset: (FileNode, String) -> Unit,
    onExtractArchiveSmart: (FileNode, String, String?, Boolean, Boolean, Boolean, String?) -> Unit,
    onExtractArchiveEntry: (FileNode, ArchiveEntryNode, String, String?) -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 4.dp
        ) {
            when (state) {
                is PreviewModalState.ImagePreview -> ImagePreviewContent(state.node, onDismiss, onOpenExternal)
                is PreviewModalState.TextPreview -> ChunkedTextViewerContent(
                    node = state.node,
                    initialCharset = state.charset,
                    onDismiss = onDismiss,
                    onOpenExternal = onOpenExternal,
                    onSaveText = onSaveText
                )
                is PreviewModalState.ArchivePreview -> ArchivePreviewContent(
                    state = state,
                    savedPasswords = savedPasswords,
                    onDismiss = onDismiss,
                    onReloadCharset = onReloadArchiveCharset,
                    onExtractSmart = onExtractArchiveSmart,
                    onExtractSingle = onExtractArchiveEntry
                )
                is PreviewModalState.DetailsAndHash -> DetailsAndHashContent(
                    state = state,
                    onDismiss = onDismiss,
                    onOpenExternal = onOpenExternal,
                    onOpenFolder = onOpenFolder,
                    onComputeHashes = onComputeHashes,
                    onComputeFolderSize = onComputeFolderSize,
                    onToggleNomedia = onToggleNomedia
                )
            }
        }
    }
}

@Composable
private fun ImagePreviewContent(
    node: FileNode,
    onDismiss: () -> Unit,
    onOpenExternal: (FileNode) -> Unit
) {
    val ctx = LocalContext.current
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                node.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { onOpenExternal(node) }) {
                Icon(Icons.Default.OpenInNew, contentDescription = "使用外部应用打开")
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "关闭预览")
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF0F172A)),
            contentAlignment = Alignment.Center
        ) {
            AsyncImage(
                model = ImageRequest.Builder(ctx)
                    .data(node.ref.uri ?: File(node.ref.path))
                    .size(1600)
                    .crossfade(true)
                    .build(),
                contentDescription = node.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/**
 * Streaming chunked text viewer + lightweight editor (<= 256 KB) per SDD 6.5.
 */
@Composable
private fun ChunkedTextViewerContent(
    node: FileNode,
    initialCharset: String,
    onDismiss: () -> Unit,
    onOpenExternal: (FileNode) -> Unit,
    onSaveText: (FileNode, String, String) -> Unit
) {
    var charsetName by remember { mutableStateOf(initialCharset) }
    var searchQuery by remember { mutableStateOf("") }
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var truncated by remember { mutableStateOf(false) }

    val canEdit = node.ref.backendType == BackendType.LOCAL && node.size <= 256L * 1024L
    var isEditing by remember { mutableStateOf(false) }
    var editBuffer by remember { mutableStateOf("") }

    LaunchedEffect(node.ref.path, charsetName) {
        withContext(IoDispatchers.scan) {
            val loaded = mutableListOf<String>()
            var hitCap = false
            runCatching {
                val cs = runCatching { Charset.forName(charsetName) }.getOrDefault(Charsets.UTF_8)
                BufferedReader(InputStreamReader(FileInputStream(File(node.ref.path)), cs), 16 * 1024).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        loaded.add(line)
                        if (loaded.size >= 1500) {
                            hitCap = true
                            break
                        }
                        line = reader.readLine()
                    }
                }
            }
            lines = loaded
            truncated = hitCap
            if (canEdit && !hitCap) {
                editBuffer = loaded.joinToString("\n")
            }
        }
    }

    val displayedLines = remember(lines, searchQuery) {
        if (searchQuery.isBlank()) lines.mapIndexed { idx, s -> (idx + 1) to s }
        else lines.mapIndexedNotNull { idx, s ->
            if (s.contains(searchQuery, ignoreCase = true)) (idx + 1) to s else null
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(node.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            FilterChip(
                selected = charsetName == "GBK",
                onClick = { charsetName = if (charsetName == "UTF-8") "GBK" else "UTF-8" },
                label = { Text(charsetName) }
            )
            if (canEdit) {
                Spacer(Modifier.width(6.dp))
                FilterChip(
                    selected = isEditing,
                    onClick = {
                        if (!isEditing) editBuffer = lines.joinToString("\n")
                        isEditing = !isEditing
                    },
                    label = { Text(if (isEditing) "只读" else "编辑") }
                )
            }
            IconButton(onClick = { onOpenExternal(node) }) {
                Icon(Icons.Default.OpenInNew, contentDescription = "外部打开")
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "关闭")
            }
        }

        if (isEditing) {
            OutlinedTextField(
                value = editBuffer,
                onValueChange = { editBuffer = it },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { isEditing = false }, modifier = Modifier.weight(1f)) {
                    Text("取消编辑")
                }
                Button(
                    onClick = {
                        onSaveText(node, editBuffer, charsetName)
                        lines = editBuffer.lines()
                        isEditing = false
                    },
                    modifier = Modifier.weight(1f).testTag("save_text_edit_button")
                ) {
                    Text("保存文件")
                }
            }
        } else {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("文内查找...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            )
            if (truncated) {
                Text("流式预览已限制首 1,500 行以保障内存安全（超过 256KB 为只读模式）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(8.dp)
            ) {
                items(displayedLines, key = { it.first }) { (num, text) ->
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(
                            text = num.toString().padStart(4, ' '),
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(44.dp)
                        )
                        Text(
                            text = text,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchivePreviewContent(
    state: PreviewModalState.ArchivePreview,
    savedPasswords: List<ArchivePasswordEntry>,
    onDismiss: () -> Unit,
    onReloadCharset: (FileNode, String) -> Unit,
    onExtractSmart: (FileNode, String, String?, Boolean, Boolean, Boolean, String?) -> Unit,
    onExtractSingle: (FileNode, ArchiveEntryNode, String, String?) -> Unit
) {
    val node = state.node
    val entries = state.entries
    val charset = state.charset
    var password by remember { mutableStateOf("") }
    var showPwPlain by remember { mutableStateOf(false) }
    var rememberNewPw by remember { mutableStateOf(true) }
    var newPwLabel by remember { mutableStateOf("") }
    var autoRegisterCollection by remember { mutableStateOf(true) }
    var trashSourceAfter by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Header
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.FolderZip, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(node.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${entries.size} 项", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.isEncrypted) {
                        Surface(color = SemanticWarning.copy(alpha = 0.16f), shape = RoundedCornerShape(4.dp)) {
                            Text("加密", color = SemanticWarning, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                        }
                    }
                    if (state.isSplitArchive) {
                        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(4.dp)) {
                            Text("分卷", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                        }
                    }
                }
            }
            var charsetMenuOpen by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(
                    onClick = { charsetMenuOpen = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text(charset, fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                }
                DropdownMenu(expanded = charsetMenuOpen, onDismissRequest = { charsetMenuOpen = false }) {
                    listOf("AUTO" to "自动识别", "GB18030" to "GB18030 / GBK", "UTF-8" to "UTF-8", "Shift_JIS" to "Shift_JIS", "Big5" to "Big5", "EUC-KR" to "EUC-KR").forEach { (code, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                charsetMenuOpen = false
                                onReloadCharset(node, code)
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "关闭")
            }
        }

        // Clean Extract Controls Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.isEncrypted) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("解压密码") },
                        singleLine = true,
                        visualTransformation = if (showPwPlain) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPwPlain = !showPwPlain }) {
                                Icon(
                                    if (showPwPlain) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "显示或隐藏密码"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("archive_password_input")
                    )
                    if (savedPasswords.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            item(key = "auto_try") {
                                FilledTonalButton(
                                    onClick = {
                                        onExtractSmart(node, charset, null, autoRegisterCollection, trashSourceAfter, true, null)
                                    },
                                    modifier = Modifier.testTag("auto_try_password_vault_btn")
                                ) {
                                    Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("密码本试密")
                                }
                            }
                            items(savedPasswords.take(8), key = { it.id }) { pw ->
                                OutlinedButton(
                                    onClick = { password = pw.password },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Icon(Icons.Default.VpnKey, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(pw.label, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    if (password.isNotEmpty() && savedPasswords.none { it.password == password }) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(checked = rememberNewPw, onCheckedChange = { rememberNewPw = it })
                            Text("记住密码", style = MaterialTheme.typography.bodySmall)
                            if (rememberNewPw) {
                                Spacer(Modifier.width(8.dp))
                                OutlinedTextField(
                                    value = newPwLabel,
                                    onValueChange = { newPwLabel = it },
                                    placeholder = { Text("备注名") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = autoRegisterCollection,
                        onClick = { autoRegisterCollection = !autoRegisterCollection },
                        border = FilterChipDefaults.filterChipBorder(enabled = true, selected = autoRegisterCollection),
                        leadingIcon = if (autoRegisterCollection) {
                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        label = { Text("建为合集") }
                    )
                    FilterChip(
                        selected = trashSourceAfter,
                        onClick = { trashSourceAfter = !trashSourceAfter },
                        border = FilterChipDefaults.filterChipBorder(enabled = true, selected = trashSourceAfter),
                        leadingIcon = if (trashSourceAfter) {
                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        label = { Text("原包入回收站") }
                    )
                }

                Button(
                    onClick = {
                        val saveLabel = if (password.isNotEmpty() && rememberNewPw && savedPasswords.none { it.password == password }) {
                            newPwLabel.ifBlank { node.name.substringBeforeLast('.') }
                        } else null
                        onExtractSmart(
                            node,
                            charset,
                            password.takeIf { it.isNotEmpty() },
                            autoRegisterCollection,
                            trashSourceAfter,
                            false,
                            saveLabel
                        )
                    },
                    modifier = Modifier.fillMaxWidth().testTag("smart_extract_button")
                ) {
                    Icon(Icons.Default.Unarchive, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("智能解压")
                }
            }
        }

        Text("压缩包内容", style = MaterialTheme.typography.titleSmall)
        LazyColumn(modifier = Modifier.weight(1f)) {
            itemsIndexed(entries.take(300), key = { _, e -> e.path }) { _, entry ->
                ListItem(
                    headlineContent = { Text(entry.path, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(if (entry.isDirectory) "目录" else HashUtils.formatSize(entry.size), style = MaterialTheme.typography.labelSmall)
                    },
                    leadingContent = {
                        Icon(
                            if (entry.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.clickable(enabled = !entry.isDirectory) {
                        onExtractSingle(node, entry, charset, password.takeIf { it.isNotEmpty() })
                    }
                )
            }
        }
    }
}

@Composable
private fun DetailsAndHashContent(
    state: PreviewModalState.DetailsAndHash,
    onDismiss: () -> Unit,
    onOpenExternal: (FileNode) -> Unit,
    onOpenFolder: (String) -> Unit,
    onComputeHashes: (FileNode) -> Unit,
    onComputeFolderSize: (FileNode) -> Unit,
    onToggleNomedia: (FileRef) -> Unit
) {
    val node = state.node
    val isApk = !node.isDirectory && node.name.lowercase().endsWith(".apk")
    val df = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (node.isDirectory) "文件夹详情" else "文件详情与哈希校验",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "关闭") }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(node.name, style = MaterialTheme.typography.titleMedium)
                ClickablePathRow(
                    path = node.ref.path,
                    isDirectory = node.isDirectory,
                    prefixLabel = "路径: ",
                    onOpenPath = { targetPath ->
                        onDismiss()
                        onOpenFolder(targetPath)
                    }
                )
                Text("后端: ${node.ref.backendType.displayName}  ·  隐藏: ${if (node.isHidden) "是" else "否"}", style = MaterialTheme.typography.bodySmall)
                if (node.isDirectory) {
                    val shownSize = state.folderSizeBytes?.let { HashUtils.formatSize(it) } ?: "未计算（点击下方按钮统计）"
                    Text("直接子项: ${node.childCount ?: "未知"} 项  ·  总大小: $shownSize", style = MaterialTheme.typography.bodySmall)
                    val nomediaExists = remember(node.ref.path) {
                        node.ref.backendType == BackendType.LOCAL && File(node.ref.path, ".nomedia").exists()
                    }
                    Text(".nomedia 相册屏蔽: ${if (nomediaExists) "已开启" else "未开启"}", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("大小: ${HashUtils.formatSize(node.size)} (${node.size} B)", style = MaterialTheme.typography.bodySmall)
                    Text("MIME: ${node.mimeType}", style = MaterialTheme.typography.bodySmall)
                }
                Text("修改时间: ${df.format(Date(node.modified))}", style = MaterialTheme.typography.bodySmall)
                Text("创建时间: ${df.format(Date(node.created))}", style = MaterialTheme.typography.bodySmall)
                node.collectionName?.let {
                    Text("所属合集: $it (${node.collectionStatus?.displayName ?: ""})", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (node.isDirectory) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { onComputeFolderSize(node) },
                    enabled = !state.computingHash,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Calculate, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.computingHash) "统计中..." else "计算大小")
                }
                Button(
                    onClick = {
                        onDismiss()
                        onOpenFolder(node.ref.path)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("进入目录")
                }
            }
            if (node.ref.backendType == BackendType.LOCAL) {
                OutlinedButton(
                    onClick = { onToggleNomedia(node.ref) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.HideImage, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("切换 .nomedia（防止图片刷入系统相册）")
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { onComputeHashes(node) },
                    enabled = !state.computingHash,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Fingerprint, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.computingHash) "计算中..." else "计算 MD5/SHA")
                }
                Button(onClick = { onOpenExternal(node) }, modifier = Modifier.weight(1f)) {
                    Icon(if (isApk) Icons.Default.Android else Icons.Default.OpenInNew, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (isApk) "安装应用" else "外部打开")
                }
            }
        }

        state.hashes?.let { (md5, sha1, sha256) ->
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                SelectionContainer {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("MD5: $md5", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                        Text("SHA-1: $sha1", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                        Text("SHA-256: $sha256", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
fun IncomingTransferConsentDialog(
    prompt: com.example.core.transfer.IncomingTransferPrompt,
    onConfirm: (IncomingTransferDecision) -> Unit,
    onReject: () -> Unit
) {
    var selectedIds by remember(prompt.sessionId) {
        mutableStateOf(prompt.offeredFiles.map { it.fileId }.toSet())
    }
    var disposition by remember(prompt.sessionId) {
        mutableStateOf(ReceiveDisposition.PENDING_INTAKE)
    }
    var collectionName by remember(prompt.sessionId) {
        mutableStateOf(prompt.collectionTitle ?: "接收合集_${prompt.sessionId.take(4)}")
    }
    var collectionType by remember(prompt.sessionId) {
        mutableStateOf(CollectionType.PROJECT)
    }
    var trustPeer by remember(prompt.sessionId) { mutableStateOf(false) }

    val selectedBytes = remember(selectedIds, prompt.offeredFiles) {
        prompt.offeredFiles.filter { it.fileId in selectedIds }.sumOf { it.size }
    }
    val allSelected = selectedIds.size == prompt.offeredFiles.size

    AlertDialog(
        onDismissRequest = onReject,
        title = { Text("收到 LocalSend 传输请求") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("发送方: ${prompt.peerAlias}", style = MaterialTheme.typography.titleSmall)
                Text(
                    "设备指纹: ${prompt.peerFingerprint.take(12)} · ${prompt.filesCount} 文件 (${HashUtils.formatSize(prompt.totalBytes)})",
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                prompt.collectionTitle?.let { title ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            "对方建议合集: $title",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                // Selective file acceptance
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "选择接收文件 (${selectedIds.size}/${prompt.offeredFiles.size} · ${HashUtils.formatSize(selectedBytes)})",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        selectedIds = if (allSelected) emptySet() else prompt.offeredFiles.map { it.fileId }.toSet()
                    }) {
                        Text(if (allSelected) "全不选" else "全选")
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 150.dp)
                ) {
                    LazyColumn(modifier = Modifier.padding(4.dp)) {
                        items(prompt.offeredFiles, key = { it.fileId }) { offer ->
                            val checked = offer.fileId in selectedIds
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        selectedIds = if (checked) selectedIds - offer.fileId else selectedIds + offer.fileId
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { c ->
                                        selectedIds = if (c) selectedIds + offer.fileId else selectedIds - offer.fileId
                                    }
                                )
                                Text(
                                    offer.fileName,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    HashUtils.formatSize(offer.size),
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // Flexible Receive Disposition
                Text("接收去向", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(ReceiveDisposition.entries, key = { it.name }) { mode ->
                        FilterChip(
                            selected = disposition == mode,
                            onClick = { disposition = mode },
                            label = { Text(mode.displayName) }
                        )
                    }
                }

                if (disposition == ReceiveDisposition.NEW_COLLECTION) {
                    OutlinedTextField(
                        value = collectionName,
                        onValueChange = { collectionName = it },
                        label = { Text("新建合集名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(CollectionType.entries.filter { it != CollectionType.UNKNOWN }, key = { it.name }) { ct ->
                            FilterChip(
                                selected = collectionType == ct,
                                onClick = { collectionType = ct },
                                label = { Text(ct.displayName) }
                            )
                        }
                    }
                } else {
                    Text(
                        when (disposition) {
                            ReceiveDisposition.PENDING_INTAKE -> "安全放入「待归档」队列，稍后可一键建合集或存普通文件，不会散落。"
                            ReceiveDisposition.DIRECT_FOLDER -> "直接写入系统下载目录 LocalSendDirect 文件夹。"
                            else -> ""
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { trustPeer = !trustPeer }
                ) {
                    Checkbox(checked = trustPeer, onCheckedChange = { trustPeer = it })
                    Text("信任此设备（后续传输自动接收至待归档）", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selectedIds.isNotEmpty(),
                onClick = {
                    onConfirm(
                        IncomingTransferDecision(
                            acceptedFileIds = selectedIds,
                            disposition = disposition,
                            targetCollectionName = collectionName.takeIf { disposition == ReceiveDisposition.NEW_COLLECTION },
                            targetCollectionType = collectionType,
                            trustThisPeer = trustPeer
                        )
                    )
                },
                modifier = Modifier.testTag("confirm_incoming_transfer_button")
            ) {
                Text("接收 (${selectedIds.size})")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onReject,
                modifier = Modifier.testTag("reject_incoming_transfer_button")
            ) {
                Text("拒绝")
            }
        }
    )
}
