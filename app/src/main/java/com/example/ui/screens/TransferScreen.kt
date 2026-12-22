package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.backend.HashUtils
import com.example.core.database.PendingIntakeEntity
import com.example.core.database.TransferMessageEntity
import com.example.core.model.*
import com.example.ui.MainViewModel
import com.example.ui.components.CollectionTypeBadge
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SemanticDanger
import com.example.ui.theme.SemanticSuccess
import com.example.ui.theme.SemanticWarning
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PeerConversationSummary(
    val peer: LocalSendPeer,
    val isOnline: Boolean,
    val lastMessage: TransferMessageEntity?
)

@Composable
fun TransferScreen(
    vm: MainViewModel,
    onOpenCollection: (Long) -> Unit = {},
    onOpenFolder: (String) -> Unit = {}
) {
    val peers by vm.localSendManager.peers.collectAsState()
    val isDiscovering by vm.localSendManager.isDiscovering.collectAsState()
    val multicastHeld by vm.localSendManager.multicastLockHeld.collectAsState()
    val statusMsg by vm.localSendManager.statusMessage.collectAsState()
    val reverseShare by vm.reverseShareState.collectAsState()
    val pendingIntakes by vm.pendingIntakes.collectAsState()
    val transferRecords by vm.transferRecords.collectAsState()
    val activeCollections by vm.activeCollections.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val allMessages by vm.allTransferMessages.collectAsState()
    val activeChatFingerprint by vm.activeChatPeerFingerprint.collectAsState()
    val activeChatMessages by vm.activeChatMessages.collectAsState()
    val stagedNodes by vm.stagedTransferNodes.collectAsState()
    val archivePasswords by vm.archivePasswords.collectAsState()
    val tabs by vm.tabs.collectAsState()
    val activeTabIndex by vm.activeTabIndex.collectAsState()
    val tabEntries by vm.tabEntries.collectAsState()

    val currentBrowserEntries = remember(tabs, activeTabIndex, tabEntries) {
        val tab = tabs.getOrNull(activeTabIndex)
        if (tab != null) tabEntries[tab.id].orEmpty() else emptyList()
    }

    val conversations = remember(peers, allMessages, prefs.trustedPeerFingerprints) {
        val onlineMap = peers.associateBy { it.fingerprint }
        val msgsByPeer = allMessages.groupBy { it.peerFingerprint }
        val allFps = (onlineMap.keys + msgsByPeer.keys).distinct()
        allFps.map { fp ->
            val onlinePeer = onlineMap[fp]
            val latest = msgsByPeer[fp]?.maxByOrNull { it.createdAt }
            val peer = onlinePeer ?: LocalSendPeer(
                fingerprint = fp,
                alias = latest?.peerAlias ?: fp.take(8),
                ip = "离线",
                port = 53317,
                deviceModel = "历史会话",
                isCustomApp = true,
                isTrusted = fp in prefs.trustedPeerFingerprints
            )
            PeerConversationSummary(
                peer = peer,
                isOnline = onlinePeer != null,
                lastMessage = latest
            )
        }.sortedWith(
            compareByDescending<PeerConversationSummary> { it.isOnline }
                .thenByDescending { it.lastMessage?.createdAt ?: 0L }
        )
    }

    val activeConversation = remember(activeChatFingerprint, conversations) {
        conversations.firstOrNull { it.peer.fingerprint == activeChatFingerprint }
    }

    var showManualIpDialog by remember { mutableStateOf(false) }
    var showReversePickerDialog by remember { mutableStateOf(false) }
    var sendCollectionTarget by remember { mutableStateOf<LocalSendPeer?>(null) }
    var sendFilesTarget by remember { mutableStateOf<LocalSendPeer?>(null) }
    var sendPasswordTarget by remember { mutableStateOf<LocalSendPeer?>(null) }
    var intakeToCreateCollection by remember { mutableStateOf<PendingIntakeEntity?>(null) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWideLayout = maxWidth >= 720.dp

        if (isWideLayout) {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.weight(0.44f).fillMaxHeight()) {
                    TransferHubListPane(
                        deviceAlias = prefs.deviceAlias,
                        localFingerprint = vm.localSendManager.localFingerprint,
                        isDiscovering = isDiscovering,
                        multicastHeld = multicastHeld,
                        statusMsg = statusMsg,
                        reverseShare = reverseShare,
                        pendingIntakes = pendingIntakes,
                        conversations = conversations,
                        selectedPeerFingerprint = activeChatFingerprint,
                        stagedNodesCount = stagedNodes.size,
                        transferRecords = transferRecords,
                        onToggleDiscovery = vm::toggleLocalSendDiscovery,
                        onProbeHttp = vm::probeSubnetHttp,
                        onOpenManualIp = { showManualIpDialog = true },
                        onOpenReverseShare = { showReversePickerDialog = true },
                        onStopReverseShare = vm::stopReverseShare,
                        onClearStaged = vm::clearStagedTransferNodes,
                        onSelectPeer = { vm.selectChatPeer(it.fingerprint) },
                        onToggleTrust = vm::togglePeerTrust,
                        onCreateCollectionFromIntake = { intakeToCreateCollection = it },
                        onSaveIntakeAsFiles = vm::resolvePendingIntakeAsFiles,
                        onDiscardIntake = vm::discardPendingIntake
                    )
                }
                VerticalDivider()
                Box(modifier = Modifier.weight(0.56f).fillMaxHeight()) {
                    if (activeConversation != null) {
                        PeerChatThreadView(
                            summary = activeConversation,
                            trustedFingerprints = prefs.trustedPeerFingerprints,
                            messages = activeChatMessages,
                            stagedNodes = stagedNodes,
                            showBackButton = false,
                            onBack = { vm.selectChatPeer(null) },
                            onToggleTrust = { vm.togglePeerTrust(activeConversation.peer.fingerprint) },
                            onSendStaged = { packZip ->
                                vm.sendNodesToPeer(activeConversation.peer, stagedNodes, packZip)
                                vm.clearStagedTransferNodes()
                            },
                            onClearStaged = vm::clearStagedTransferNodes,
                            onSendText = { txt -> vm.sendChatText(activeConversation.peer, txt, ChatMessageKind.TEXT) },
                            onOpenSendCollection = { sendCollectionTarget = activeConversation.peer },
                            onOpenSendFiles = { sendFilesTarget = activeConversation.peer },
                            onOpenSendPassword = { sendPasswordTarget = activeConversation.peer },
                            onSavePasswordFromBubble = { label, pw -> vm.addArchivePassword(label, pw) },
                            onOpenCollection = onOpenCollection,
                            onOpenFolder = onOpenFolder,
                            onNotify = vm::emitMessage
                        )
                    } else {
                        EmptyChatSelectionPlaceholder(stagedCount = stagedNodes.size)
                    }
                }
            }
        } else {
            if (activeConversation != null) {
                BackHandler { vm.selectChatPeer(null) }
                PeerChatThreadView(
                    summary = activeConversation,
                    trustedFingerprints = prefs.trustedPeerFingerprints,
                    messages = activeChatMessages,
                    stagedNodes = stagedNodes,
                    showBackButton = true,
                    onBack = { vm.selectChatPeer(null) },
                    onToggleTrust = { vm.togglePeerTrust(activeConversation.peer.fingerprint) },
                    onSendStaged = { packZip ->
                        vm.sendNodesToPeer(activeConversation.peer, stagedNodes, packZip)
                        vm.clearStagedTransferNodes()
                    },
                    onClearStaged = vm::clearStagedTransferNodes,
                    onSendText = { txt -> vm.sendChatText(activeConversation.peer, txt, ChatMessageKind.TEXT) },
                    onOpenSendCollection = { sendCollectionTarget = activeConversation.peer },
                    onOpenSendFiles = { sendFilesTarget = activeConversation.peer },
                    onOpenSendPassword = { sendPasswordTarget = activeConversation.peer },
                    onSavePasswordFromBubble = { label, pw -> vm.addArchivePassword(label, pw) },
                    onOpenCollection = onOpenCollection,
                    onOpenFolder = onOpenFolder,
                    onNotify = vm::emitMessage
                )
            } else {
                TransferHubListPane(
                    deviceAlias = prefs.deviceAlias,
                    localFingerprint = vm.localSendManager.localFingerprint,
                    isDiscovering = isDiscovering,
                    multicastHeld = multicastHeld,
                    statusMsg = statusMsg,
                    reverseShare = reverseShare,
                    pendingIntakes = pendingIntakes,
                    conversations = conversations,
                    selectedPeerFingerprint = activeChatFingerprint,
                    stagedNodesCount = stagedNodes.size,
                    transferRecords = transferRecords,
                    onToggleDiscovery = vm::toggleLocalSendDiscovery,
                    onProbeHttp = vm::probeSubnetHttp,
                    onOpenManualIp = { showManualIpDialog = true },
                    onOpenReverseShare = { showReversePickerDialog = true },
                    onStopReverseShare = vm::stopReverseShare,
                    onClearStaged = vm::clearStagedTransferNodes,
                    onSelectPeer = { vm.selectChatPeer(it.fingerprint) },
                    onToggleTrust = vm::togglePeerTrust,
                    onCreateCollectionFromIntake = { intakeToCreateCollection = it },
                    onSaveIntakeAsFiles = vm::resolvePendingIntakeAsFiles,
                    onDiscardIntake = vm::discardPendingIntake
                )
            }
        }
    }

    // Dialog: Add manual IP
    if (showManualIpDialog) {
        var ip by remember { mutableStateOf("") }
        var port by remember { mutableStateOf("53317") }
        AlertDialog(
            onDismissRequest = { showManualIpDialog = false },
            title = { Text("手动添加 LocalSend 设备") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = ip, onValueChange = { ip = it }, label = { Text("局域网 IP (如 192.168.1.25)") }, singleLine = true)
                    OutlinedTextField(value = port, onValueChange = { port = it }, label = { Text("端口") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.addManualPeer(ip, port.toIntOrNull() ?: 53317)
                    showManualIpDialog = false
                }) { Text("连接并注册") }
            },
            dismissButton = { TextButton(onClick = { showManualIpDialog = false }) { Text("取消") } }
        )
    }

    // Dialog: Browser Reverse Share collection picker
    if (showReversePickerDialog) {
        AlertDialog(
            onDismissRequest = { showReversePickerDialog = false },
            title = { Text("选择要通过浏览器共享的合集") },
            text = {
                if (activeCollections.isEmpty()) {
                    Text("暂无可用合集，请先扫描识别合集。")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(activeCollections, key = { it.id }) { col ->
                            OutlinedCard(
                                onClick = {
                                    vm.startReverseShareCollection(col)
                                    showReversePickerDialog = false
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(col.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(HashUtils.formatSize(col.totalSize), fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showReversePickerDialog = false }) { Text("取消") } }
        )
    }

    // Dialog: Send Collection inside peer chat
    sendCollectionTarget?.let { peer ->
        var packAsZip by remember { mutableStateOf(!peer.isCustomApp) }
        AlertDialog(
            onDismissRequest = { sendCollectionTarget = null },
            title = { Text("发送合集给 ${peer.alias}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!peer.isCustomApp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = packAsZip, onCheckedChange = { packAsZip = it })
                            Spacer(Modifier.width(8.dp))
                            Text("打包为单个 STORE ZIP 发送（保护合集结构不散落）", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        Text("对端支持合集清单互通，将保持合集结构接收并由对方确认去向。", style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                    if (activeCollections.isEmpty()) {
                        Text("暂无已识别合集，请先扫描或先在「文件」中多选后点击「快传发送」。", style = MaterialTheme.typography.bodySmall)
                    } else {
                        LazyColumn(modifier = Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(activeCollections, key = { it.id }) { col ->
                                OutlinedCard(
                                    onClick = {
                                        vm.sendCollectionToPeer(peer, col, packAsZip)
                                        sendCollectionTarget = null
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(col.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(HashUtils.formatSize(col.totalSize), fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { sendCollectionTarget = null }) { Text("关闭") } }
        )
    }

    // Dialog: Pick files from active browser directory to send in chat
    sendFilesTarget?.let { peer ->
        val localEntries = remember(currentBrowserEntries) {
            currentBrowserEntries.filter { it.ref.backendType == BackendType.LOCAL }
        }
        var pickedPaths by remember { mutableStateOf(setOf<String>()) }
        var packZip by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { sendFilesTarget = null },
            title = { Text("从当前目录选择文件发送") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (localEntries.isEmpty()) {
                        Text("当前浏览器标签页暂无本地文件，可先前往「文件」页多选后点击「快传发送」。", style = MaterialTheme.typography.bodySmall)
                    } else {
                        LazyColumn(modifier = Modifier.heightIn(max = 240.dp)) {
                            items(localEntries, key = { it.ref.path }) { node ->
                                val checked = node.ref.path in pickedPaths
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            pickedPaths = if (checked) pickedPaths - node.ref.path else pickedPaths + node.ref.path
                                        }
                                        .padding(vertical = 2.dp)
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { c ->
                                            pickedPaths = if (c) pickedPaths + node.ref.path else pickedPaths - node.ref.path
                                        }
                                    )
                                    Icon(
                                        if (node.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(node.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = packZip, onCheckedChange = { packZip = it })
                            Text("多文件打包为 ZIP 发送", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = pickedPaths.isNotEmpty(),
                    onClick = {
                        val selected = localEntries.filter { it.ref.path in pickedPaths }
                        vm.sendNodesToPeer(peer, selected, packZip)
                        sendFilesTarget = null
                    }
                ) { Text("发送 (${pickedPaths.size})") }
            },
            dismissButton = {
                TextButton(onClick = { sendFilesTarget = null }) { Text("取消") }
            }
        )
    }

    // Dialog: Send Archive Password Note from Password Book
    sendPasswordTarget?.let { peer ->
        var customPw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { sendPasswordTarget = null },
            title = { Text("发送解压密码便签给 ${peer.alias}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("对方收到密码便签后，可一键复制到剪切板或直接存入密码本。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (archivePasswords.isNotEmpty()) {
                        LazyColumn(modifier = Modifier.heightIn(max = 200.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(archivePasswords, key = { it.id }) { pw ->
                                OutlinedCard(
                                    onClick = {
                                        vm.sendChatText(peer, pw.password, ChatMessageKind.PASSWORD_NOTE)
                                        sendPasswordTarget = null
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.VpnKey, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(pw.label, style = MaterialTheme.typography.titleSmall)
                                            Text("•••••• (已用 ${pw.usedCount} 次)", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                        }
                                        Text("发送", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = customPw,
                        onValueChange = { customPw = it },
                        label = { Text("或临时输入新密码直接发送") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = customPw.isNotBlank(),
                    onClick = {
                        vm.sendChatText(peer, customPw, ChatMessageKind.PASSWORD_NOTE)
                        sendPasswordTarget = null
                    }
                ) { Text("发送临时口令") }
            },
            dismissButton = {
                TextButton(onClick = { sendPasswordTarget = null }) { Text("关闭") }
            }
        )
    }

    // Dialog: Resolve Pending Intake as Collection
    intakeToCreateCollection?.let { intake ->
        var name by remember { mutableStateOf("接收合集_${intake.id}") }
        var type by remember { mutableStateOf(intake.suggestedCollectionType ?: CollectionType.PROJECT) }
        AlertDialog(
            onDismissRequest = { intakeToCreateCollection = null },
            title = { Text("归档为新合集") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("合集名称") }, singleLine = true)
                    LazyColumn(modifier = Modifier.heightIn(max = 180.dp)) {
                        items(CollectionType.entries.filter { it != CollectionType.UNKNOWN }, key = { it.name }) { t ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { type = t }
                            ) {
                                RadioButton(selected = type == t, onClick = { type = t })
                                Text(t.displayName)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.resolvePendingIntakeAsCollection(intake, name, type)
                    intakeToCreateCollection = null
                }) { Text("确认创建") }
            },
            dismissButton = { TextButton(onClick = { intakeToCreateCollection = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun TransferHubListPane(
    deviceAlias: String,
    localFingerprint: String,
    isDiscovering: Boolean,
    multicastHeld: Boolean,
    statusMsg: String,
    reverseShare: com.example.core.transfer.ReverseShareState,
    pendingIntakes: List<PendingIntakeEntity>,
    conversations: List<PeerConversationSummary>,
    selectedPeerFingerprint: String?,
    stagedNodesCount: Int,
    transferRecords: List<com.example.core.database.TransferRecordEntity>,
    onToggleDiscovery: () -> Unit,
    onProbeHttp: () -> Unit,
    onOpenManualIp: () -> Unit,
    onOpenReverseShare: () -> Unit,
    onStopReverseShare: () -> Unit,
    onClearStaged: () -> Unit,
    onSelectPeer: (LocalSendPeer) -> Unit,
    onToggleTrust: (String) -> Unit,
    onCreateCollectionFromIntake: (PendingIntakeEntity) -> Unit,
    onSaveIntakeAsFiles: (PendingIntakeEntity) -> Unit,
    onDiscardIntake: (PendingIntakeEntity) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("局域网会话传输", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            "本机: $deviceAlias · 指纹 ${localFingerprint.take(8)}",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = onToggleDiscovery,
                        modifier = Modifier.testTag("toggle_localsend_button")
                    ) {
                        Icon(if (isDiscovering) Icons.Default.WifiTetheringOff else Icons.Default.WifiTethering, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (isDiscovering) "停止发现" else "开启发现")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = if (multicastHeld) SemanticSuccess.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            if (multicastHeld) "MulticastLock 已持有" else "MulticastLock 未持有",
                            color = if (multicastHeld) SemanticSuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Text(statusMsg, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onProbeHttp, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("HTTP 探测", maxLines = 1)
                    }
                    OutlinedButton(onClick = onOpenManualIp, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.AddLink, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("手动 IP", maxLines = 1)
                    }
                    OutlinedButton(onClick = onOpenReverseShare, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("浏览器分享", maxLines = 1)
                    }
                }
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            if (stagedNodesCount > 0) {
                item(key = "staged_hint") {
                    ElevatedCard(
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Outbox, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "已暂存 $stagedNodesCount 项待发送，请点击下方任意设备进入对话窗口确认发送。",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onClearStaged) { Text("清空") }
                        }
                    }
                }
            }

            if (reverseShare.active) {
                item(key = "reverse_share_card") {
                    ElevatedCard(
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Text("浏览器反向下载已开启 · ${reverseShare.title}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                val mins = reverseShare.remainingSeconds / 60
                                val secs = reverseShare.remainingSeconds % 60
                                Text("%02d:%02d".format(mins, secs), fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelMedium)
                            }
                            Text(reverseShare.url ?: "", fontFamily = MonoFontFamily, style = MaterialTheme.typography.titleMedium)
                            Text("同一 Wi-Fi 下其他设备浏览器打开上方地址即可下载 (${reverseShare.fileCount} 个文件，到期自动关闭)。", style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = onStopReverseShare, modifier = Modifier.fillMaxWidth()) {
                                Text("立即关闭浏览器共享")
                            }
                        }
                    }
                }
            }

            if (pendingIntakes.isNotEmpty()) {
                item(key = "intake_hdr") {
                    Text("待归档接收批次 (${pendingIntakes.size})", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                }
                items(pendingIntakes, key = { "intake_${it.id}" }) { intake ->
                    ElevatedCard(
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(intake.sourceLabel, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                intake.suggestedCollectionType?.let { CollectionTypeBadge(it) }
                            }
                            Text(
                                "${intake.fileCount} 个文件 · ${HashUtils.formatSize(intake.totalBytes)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            intake.suggestedEvidence?.let {
                                Text("系统建议: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(
                                    onClick = { onCreateCollectionFromIntake(intake) },
                                    modifier = Modifier.weight(1f)
                                ) { Text("新建合集") }
                                OutlinedButton(
                                    onClick = { onSaveIntakeAsFiles(intake) },
                                    modifier = Modifier.weight(1f)
                                ) { Text("存为普通文件") }
                                IconButton(onClick = { onDiscardIntake(intake) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "丢弃", tint = SemanticDanger)
                                }
                            }
                        }
                    }
                }
            }

            item(key = "peers_hdr") {
                val onlineCount = conversations.count { it.isOnline }
                Text("设备与会话 ($onlineCount 在线 / ${conversations.size} 总计)", style = MaterialTheme.typography.titleMedium)
            }

            if (conversations.isEmpty()) {
                item(key = "no_peers") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("暂未发现同网段设备", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "开启上方「开启发现」后即可像聊天一样点对点互传文字、密码本口令、文件与合集。若路由器屏蔽多播，请尝试「HTTP 探测」或「手动 IP」。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(conversations, key = { it.peer.fingerprint }) { conv ->
                    val peer = conv.peer
                    val isSelected = selectedPeerFingerprint == peer.fingerprint
                    ElevatedCard(
                        onClick = { onSelectPeer(peer) },
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.surface
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("peer_chat_card_${peer.fingerprint}")
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(contentAlignment = Alignment.BottomEnd) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Devices, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(if (conv.isOnline) SemanticSuccess else MaterialTheme.colorScheme.outlineVariant)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(peer.alias, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Surface(
                                        color = if (peer.isCustomApp) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(4.dp)
                                    ) {
                                        Text(
                                            if (peer.isCustomApp) "互通版" else "标准版",
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                    if (peer.isTrusted) {
                                        Surface(color = SemanticSuccess.copy(alpha = 0.14f), shape = RoundedCornerShape(4.dp)) {
                                            Text("已信任", color = SemanticSuccess, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                        }
                                    }
                                }
                                val previewLine = conv.lastMessage?.let { msg ->
                                    val prefix = if (msg.direction == TransferDirection.SEND) "我: " else ""
                                    val content = when (msg.kind) {
                                        ChatMessageKind.PASSWORD_NOTE -> "[解压密码便签]"
                                        ChatMessageKind.COLLECTION_BATCH -> "[合集] ${msg.textContent}"
                                        ChatMessageKind.FILE_BATCH -> "[文件] ${msg.textContent}"
                                        ChatMessageKind.TEXT -> msg.textContent
                                    }
                                    prefix + content
                                } ?: if (conv.isOnline) "${peer.ip}:${peer.port} · ${peer.deviceModel}" else "离线会话记录"

                                Text(
                                    previewLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { onToggleTrust(peer.fingerprint) }) {
                                Icon(
                                    if (peer.isTrusted) Icons.Default.VerifiedUser else Icons.Default.Shield,
                                    contentDescription = if (peer.isTrusted) "取消信任自动接收" else "信任此设备自动接收",
                                    tint = if (peer.isTrusted) SemanticSuccess else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(Icons.Default.ChevronRight, contentDescription = "进入会话", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            if (transferRecords.isNotEmpty()) {
                item(key = "hist_hdr") { Text("近期传输记录", style = MaterialTheme.typography.titleMedium) }
                items(transferRecords.take(15), key = { "rec_${it.id}" }) { rec ->
                    ListItem(
                        headlineContent = { Text("${if (rec.direction == TransferDirection.SEND) "发送至" else "接收自"} ${rec.peerAlias} (${rec.filesCount} 项)") },
                        supportingContent = { Text("${rec.status.displayName} · ${HashUtils.formatSize(rec.totalBytes)} ${rec.errorMessage ?: ""}") },
                        leadingContent = {
                            Icon(
                                if (rec.direction == TransferDirection.SEND) Icons.Default.Upload else Icons.Default.Download,
                                contentDescription = null
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PeerChatThreadView(
    summary: PeerConversationSummary,
    trustedFingerprints: Set<String>,
    messages: List<TransferMessageEntity>,
    stagedNodes: List<FileNode>,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onToggleTrust: () -> Unit,
    onSendStaged: (Boolean) -> Unit,
    onClearStaged: () -> Unit,
    onSendText: (String) -> Unit,
    onOpenSendCollection: () -> Unit,
    onOpenSendFiles: () -> Unit,
    onOpenSendPassword: () -> Unit,
    onSavePasswordFromBubble: (String, String) -> Unit,
    onOpenCollection: (Long) -> Unit,
    onOpenFolder: (String) -> Unit,
    onNotify: (String) -> Unit
) {
    val peer = summary.peer
    val isTrusted = peer.isTrusted || peer.fingerprint in trustedFingerprints
    var draftText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Chat top bar
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
            ) {
                if (showBackButton) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("chat_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回设备列表")
                    }
                }
                Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(peer.alias, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Surface(
                            color = if (summary.isOnline) SemanticSuccess.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                if (summary.isOnline) "在线" else "离线",
                                color = if (summary.isOnline) SemanticSuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        if (summary.isOnline) "${peer.ip}:${peer.port} · ${peer.deviceModel}" else "指纹 ${peer.fingerprint.take(10)} · 当前不在线",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onToggleTrust) {
                    Icon(
                        if (isTrusted) Icons.Default.VerifiedUser else Icons.Default.Shield,
                        contentDescription = if (isTrusted) "已信任自动接收" else "信任此设备",
                        tint = if (isTrusted) SemanticSuccess else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Staged nodes quick send card
        if (stagedNodes.isNotEmpty()) {
            ElevatedCard(
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "准备发送已选文件 (${stagedNodes.size} 项)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        stagedNodes.take(3).joinToString("、") { it.name } + if (stagedNodes.size > 3) " 等" else "",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = summary.isOnline,
                            onClick = { onSendStaged(true) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("打包 ZIP 发")
                        }
                        OutlinedButton(
                            enabled = summary.isOnline,
                            onClick = { onSendStaged(false) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("逐个发送")
                        }
                        TextButton(onClick = onClearStaged) { Text("清空") }
                    }
                }
            }
        }

        // Messages thread
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (messages.isEmpty()) {
                item(key = "empty_chat") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.Forum, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(36.dp))
                            Text(
                                "与 ${peer.alias} 的会话已就绪",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "可直接发文字、密码本口令，或发送合集/文件（接收方支持勾选部分文件与选择归档去向）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(messages, key = { it.id }) { msg ->
                    ChatMessageBubble(
                        msg = msg,
                        onSavePassword = onSavePasswordFromBubble,
                        onOpenCollection = onOpenCollection,
                        onOpenFolder = onOpenFolder,
                        onNotify = onNotify
                    )
                }
            }
        }

        // Bottom composer
        Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "chip_col") {
                        AssistChip(
                            enabled = summary.isOnline,
                            onClick = onOpenSendCollection,
                            leadingIcon = { Icon(Icons.Default.CollectionsBookmark, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("发送合集") }
                        )
                    }
                    item(key = "chip_files") {
                        AssistChip(
                            enabled = summary.isOnline,
                            onClick = onOpenSendFiles,
                            leadingIcon = { Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("发送文件") }
                        )
                    }
                    item(key = "chip_pw") {
                        AssistChip(
                            enabled = summary.isOnline,
                            onClick = onOpenSendPassword,
                            leadingIcon = { Icon(Icons.Default.VpnKey, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("发密码本口令") }
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        placeholder = {
                            Text(if (summary.isOnline) "输入消息发给 ${peer.alias}..." else "设备离线，请先开启发现或探测")
                        },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_text_input")
                    )
                    FilledIconButton(
                        enabled = summary.isOnline && draftText.isNotBlank(),
                        onClick = {
                            val txt = draftText
                            draftText = ""
                            onSendText(txt)
                        },
                        modifier = Modifier.size(48.dp).testTag("chat_send_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送消息")
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(
    msg: TransferMessageEntity,
    onSavePassword: (String, String) -> Unit,
    onOpenCollection: (Long) -> Unit,
    onOpenFolder: (String) -> Unit,
    onNotify: (String) -> Unit
) {
    val isSend = msg.direction == TransferDirection.SEND
    val clipboard = LocalClipboardManager.current
    val timeStr = remember(msg.createdAt) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(msg.createdAt))
    }
    var revealPw by remember(msg.id) { mutableStateOf(false) }

    val bubbleShape = RoundedCornerShape(
        topStart = 16.dp,
        topEnd = 16.dp,
        bottomStart = if (isSend) 16.dp else 4.dp,
        bottomEnd = if (isSend) 4.dp else 16.dp
    )
    val containerColor = when {
        msg.status == TransferStatus.FAILED || msg.status == TransferStatus.REJECTED ->
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
        isSend -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (isSend) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Surface(
            color = containerColor,
            shape = bubbleShape,
            modifier = Modifier.widthIn(min = 120.dp, max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (msg.kind) {
                    ChatMessageKind.TEXT -> {
                        Text(msg.textContent, style = MaterialTheme.typography.bodyMedium)
                    }
                    ChatMessageKind.PASSWORD_NOTE -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.VpnKey, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            Text("解压密码便签", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            IconButton(onClick = { revealPw = !revealPw }) {
                                Icon(
                                    if (revealPw) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "显隐密码"
                                )
                            }
                        }
                        Text(
                            if (revealPw) msg.textContent else "••••••••••••",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                clipboard.setText(AnnotatedString(msg.textContent))
                                onNotify("已复制口令到剪切板")
                            }) { Text("复制") }
                            if (!isSend) {
                                FilledTonalButton(onClick = {
                                    onSavePassword("来自 ${msg.peerAlias}", msg.textContent)
                                }) { Text("存入密码本") }
                            }
                        }
                    }
                    ChatMessageKind.FILE_BATCH, ChatMessageKind.COLLECTION_BATCH -> {
                        val isCol = msg.kind == ChatMessageKind.COLLECTION_BATCH
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(
                                if (isCol) Icons.Default.CollectionsBookmark else Icons.Default.FolderZip,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                msg.textContent,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                HashUtils.formatSize(msg.totalBytes),
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }

                        val fileNames = remember(msg.filesJson) { parseFileEntriesFromJson(msg.filesJson) }
                        if (fileNames.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                fileNames.take(4).forEach { (name, sz) ->
                                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            "• $name",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(HashUtils.formatSize(sz), fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                if (fileNames.size > 4) {
                                    Text("… 其余 ${fileNames.size - 4} 项", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }

                        if (!isSend && msg.disposition != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    "去向: ${msg.disposition.displayName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }

                        if (!isSend && msg.status == TransferStatus.COMPLETED && (msg.collectionId != null || msg.localDirPath != null)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                msg.collectionId?.let { cid ->
                                    FilledTonalButton(onClick = { onOpenCollection(cid) }) {
                                        Text("查看合集")
                                    }
                                }
                                msg.localDirPath?.let { dir ->
                                    OutlinedButton(onClick = { onOpenFolder(dir) }) {
                                        Text("打开目录")
                                    }
                                }
                            }
                        }
                    }
                }

                // Footer status & timestamp
                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val statusColor = when (msg.status) {
                        TransferStatus.COMPLETED -> SemanticSuccess
                        TransferStatus.FAILED, TransferStatus.REJECTED -> SemanticDanger
                        TransferStatus.PENDING, TransferStatus.ACCEPTED -> SemanticWarning
                        TransferStatus.CANCELED -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        "${msg.status.displayName} · $timeStr",
                        color = statusColor,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyChatSelectionPlaceholder(stagedCount: Int) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.WifiTethering, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text("选择一个局域网设备会话", style = MaterialTheme.typography.titleMedium)
            Text(
                if (stagedCount > 0) "当前有 $stagedCount 项已选文件等待发送，点击左侧设备即可在会话中发给对方。"
                else "支持文字沟通、密码本口令便签、部分文件勾选接收及灵活归档。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun parseFileEntriesFromJson(raw: String): List<Pair<String, Long>> = runCatching {
    val arr = JSONArray(raw)
    (0 until arr.length()).map { idx ->
        val obj = arr.getJSONObject(idx)
        obj.optString("name", "file") to obj.optLong("size", 0L)
    }
}.getOrDefault(emptyList())
