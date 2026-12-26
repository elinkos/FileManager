package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.core.backend.HashUtils
import com.example.core.model.BackendType
import com.example.core.model.FileRef
import com.example.ui.MainViewModel
import com.example.ui.components.ConflictPolicyDialog
import com.example.ui.components.FilePreviewModal
import com.example.ui.components.IncomingTransferConsentDialog
import com.example.ui.screens.*
import com.example.ui.theme.FolioVaultTheme
import java.io.File

object Routes {
    const val COLLECTIONS = "collections"
    const val FILES = "files"
    const val AUDIT = "audit"
    const val TOOLS = "tools"
    const val TRANSFER = "transfer"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val BATCH_RENAME = "batch_rename"
    const val AI_ASSISTANT = "ai_assistant"
}

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            val prefs by vm.prefs.collectAsState()
            FolioVaultTheme(dynamicColor = prefs.dynamicColor) {
                FolioVaultRoot(
                    vm = vm,
                    onPickResult = { node ->
                        val uri = if (node.ref.uri != null) {
                            Uri.parse(node.ref.uri)
                        } else {
                            androidx.core.content.FileProvider.getUriForFile(
                                this,
                                "$packageName.fileprovider",
                                File(node.ref.path)
                            )
                        }
                        setResult(
                            Activity.RESULT_OK,
                            Intent().apply {
                                data = uri
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                        )
                        finish()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_GET_CONTENT -> {
                vm.isPickerMode = true
            }
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) vm.handleIncomingSharedUris(listOf(uri))
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) vm.handleIncomingSharedUris(uris)
            }
        }
    }
}

@Composable
private fun FolioVaultRoot(
    vm: MainViewModel,
    onPickResult: (com.example.core.model.FileNode) -> Unit
) {
    val ctx = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: Routes.COLLECTIONS

    val pendingCount by vm.pendingCount.collectAsState()
    val pendingIntakeCount by vm.pendingIntakeCount.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val previewModal by vm.previewModal.collectAsState()
    val selectedCollection by vm.selectedCollection.collectAsState()
    val conflictDialog by vm.conflictDialog.collectAsState()
    val incomingPrompt by vm.incomingTransferPrompt.collectAsState()
    val unfinishedTxs by vm.unfinishedTransactions.collectAsState()
    val archivePasswords by vm.archivePasswords.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    val hasModalOverlay = previewModal != null || selectedCollection != null ||
        conflictDialog != null || incomingPrompt != null || unfinishedTxs.isNotEmpty()
    val currentHasOverlay by rememberUpdatedState(hasModalOverlay)
    LaunchedEffect(Unit) {
        vm.snackbar.collect { msg ->
            // When any AlertDialog/Dialog window is open, Activity Snackbar renders BEHIND it!
            // Route transient feedback to Toast so it always appears on top of the active dialog.
            if (currentHasOverlay) {
                android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
            } else {
                snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
            }
        }
    }

    // SAF OpenDocumentTree Launcher (zero broad permission fallback)
    val safTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            vm.addSafTree(uri)
        }
    }

    // JSON Backup Import Picker
    val backupPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importBackupJson(uri)
    }

    // Runtime permission launcher for legacy storage & notifications / nearby wifi
    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        vm.refreshAllTabs()
    }

    LaunchedEffect(Unit) {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
        } else {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        if (perms.isNotEmpty()) permLauncher.launch(perms.toTypedArray())
    }

    val hasAllFilesAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    val showBottomBar = currentRoute in setOf(Routes.COLLECTIONS, Routes.FILES, Routes.AUDIT, Routes.TOOLS, Routes.TRANSFER)

    LaunchedEffect(prefs.collectionsEnabled, currentRoute) {
        if (!prefs.collectionsEnabled && currentRoute == Routes.COLLECTIONS) {
            navController.navigate(Routes.FILES) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    if (prefs.collectionsEnabled) {
                        NavigationBarItem(
                            selected = currentRoute == Routes.COLLECTIONS,
                            onClick = { navController.navigate(Routes.COLLECTIONS) { launchSingleTop = true } },
                            icon = {
                                BadgedBox(badge = { if (pendingCount > 0) Badge { Text("$pendingCount") } }) {
                                    Icon(
                                        if (currentRoute == Routes.COLLECTIONS) Icons.Filled.CollectionsBookmark else Icons.Outlined.CollectionsBookmark,
                                        contentDescription = "合集"
                                    )
                                }
                            },
                            label = { Text("合集") },
                            modifier = Modifier.testTag("nav_collections")
                        )
                    }
                    NavigationBarItem(
                        selected = currentRoute == Routes.FILES,
                        onClick = { navController.navigate(Routes.FILES) { launchSingleTop = true } },
                        icon = {
                            Icon(
                                if (currentRoute == Routes.FILES) Icons.Filled.Folder else Icons.Outlined.Folder,
                                contentDescription = "文件"
                            )
                        },
                        label = { Text("文件") },
                        modifier = Modifier.testTag("nav_files")
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.AUDIT,
                        onClick = { navController.navigate(Routes.AUDIT) { launchSingleTop = true } },
                        icon = {
                            Icon(
                                if (currentRoute == Routes.AUDIT) Icons.Filled.PieChart else Icons.Outlined.PieChart,
                                contentDescription = "空间"
                            )
                        },
                        label = { Text("空间") },
                        modifier = Modifier.testTag("nav_audit")
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.TOOLS,
                        onClick = { navController.navigate(Routes.TOOLS) { launchSingleTop = true } },
                        icon = {
                            Icon(
                                if (currentRoute == Routes.TOOLS) Icons.Filled.Build else Icons.Outlined.Build,
                                contentDescription = "工具"
                            )
                        },
                        label = { Text("工具") },
                        modifier = Modifier.testTag("nav_tools")
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.TRANSFER,
                        onClick = { navController.navigate(Routes.TRANSFER) { launchSingleTop = true } },
                        icon = {
                            BadgedBox(badge = { if (pendingIntakeCount > 0) Badge { Text("$pendingIntakeCount") } }) {
                                Icon(
                                    if (currentRoute == Routes.TRANSFER) Icons.Filled.WifiTethering else Icons.Outlined.WifiTethering,
                                    contentDescription = "传输"
                                )
                            }
                        },
                        label = { Text("传输") },
                        modifier = Modifier.testTag("nav_transfer")
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            NavHost(
                navController = navController,
                startDestination = if (vm.isPickerMode || !prefs.collectionsEnabled) Routes.FILES else Routes.COLLECTIONS
            ) {
                composable(Routes.COLLECTIONS) {
                    CollectionsScreen(
                        vm = vm,
                        onOpenSearch = { navController.navigate(Routes.SEARCH) },
                        onOpenSettings = {
                            vm.requestSettingsTab(0)
                            navController.navigate(Routes.SETTINGS)
                        },
                        onOpenTasks = {
                            vm.requestSettingsTab(3)
                            navController.navigate(Routes.SETTINGS)
                        },
                        onOpenBatchRename = { nodes, colName ->
                            vm.prepareBatchRename(nodes, colName)
                            navController.navigate(Routes.BATCH_RENAME)
                        },
                        onJumpToFolder = { ref ->
                            vm.navigateTo(ref, inSecondary = false)
                            navController.navigate(Routes.FILES) { launchSingleTop = true }
                        },
                        onJumpToTransfer = {
                            navController.navigate(Routes.TRANSFER) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.FILES) {
                    FileBrowserScreen(
                        vm = vm,
                        onPickFileResult = if (vm.isPickerMode) onPickResult else null,
                        onOpenSafTreePicker = { safTreeLauncher.launch(null) },
                        onOpenBatchRename = { nodes ->
                            vm.prepareBatchRename(nodes, null)
                            navController.navigate(Routes.BATCH_RENAME)
                        },
                        onJumpToAuditDuplicates = {
                            vm.requestAuditTab(3)
                            navController.navigate(Routes.AUDIT) { launchSingleTop = true }
                        },
                        onJumpToTransfer = {
                            navController.navigate(Routes.TRANSFER) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.TOOLS) {
                    ToolsScreen(
                        vm = vm,
                        onOpenBatchRename = {
                            vm.prepareBatchRename(emptyList(), null)
                            navController.navigate(Routes.BATCH_RENAME)
                        },
                        onOpenAuditTab = { tabIdx ->
                            vm.requestAuditTab(tabIdx)
                            navController.navigate(Routes.AUDIT) { launchSingleTop = true }
                        },
                        onOpenSettingsTab = { tabIdx ->
                            vm.requestSettingsTab(tabIdx)
                            navController.navigate(Routes.SETTINGS)
                        },
                        onOpenAiAssistant = {
                            navController.navigate(Routes.AI_ASSISTANT)
                        }
                    )
                }
                composable(Routes.AI_ASSISTANT) {
                    AiAssistantScreen(
                        vm = vm,
                        onBack = { navController.popBackStack() },
                        onOpenAiSettings = {
                            vm.requestSettingsTab(0)
                            navController.navigate(Routes.SETTINGS)
                        },
                        onRunSearchQuery = { q ->
                            vm.setPendingSearchQuery(q)
                            navController.navigate(Routes.SEARCH)
                        }
                    )
                }
                composable(Routes.AUDIT) {
                    AuditScreen(
                        vm = vm,
                        onJumpToFolder = { path ->
                            vm.navigateTo(FileRef(BackendType.LOCAL, path), inSecondary = false)
                            navController.navigate(Routes.FILES) { launchSingleTop = true }
                        },
                        onJumpToProjectCollections = {
                            navController.navigate(Routes.COLLECTIONS) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.BATCH_RENAME) {
                    BatchRenameScreen(
                        vm = vm,
                        onBack = { navController.popBackStack() }
                    )
                }
                composable(Routes.TRANSFER) {
                    TransferScreen(
                        vm = vm,
                        onOpenCollection = { cid ->
                            vm.selectCollection(cid)
                            navController.navigate(Routes.COLLECTIONS) {
                                popUpTo(Routes.COLLECTIONS) { inclusive = true }
                            }
                        },
                        onOpenFolder = { path ->
                            vm.navigateTo(FileRef(BackendType.LOCAL, path), inSecondary = false)
                            navController.navigate(Routes.FILES) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.SEARCH) {
                    SearchScreen(
                        vm = vm,
                        onBack = { navController.popBackStack() },
                        onOpenCollection = { cid ->
                            vm.selectCollection(cid)
                            navController.navigate(Routes.COLLECTIONS) {
                                popUpTo(Routes.COLLECTIONS) { inclusive = true }
                            }
                        },
                        onOpenFolder = { path ->
                            vm.navigateTo(FileRef(BackendType.LOCAL, path), inSecondary = false)
                            navController.navigate(Routes.FILES) { launchSingleTop = true }
                        }
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsAndToolsScreen(
                        vm = vm,
                        hasAllFilesAccess = hasAllFilesAccess,
                        onRequestAllFilesAccess = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:${ctx.packageName}")
                                        )
                                    )
                                }.onFailure {
                                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                }
                            } else {
                                permLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.READ_EXTERNAL_STORAGE,
                                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                                    )
                                )
                            }
                        },
                        onRequestSafTree = { safTreeLauncher.launch(null) },
                        onImportBackupPicker = { backupPickerLauncher.launch(arrayOf("application/json", "*/*")) },
                        onOpenFolder = { path ->
                            vm.navigateTo(FileRef(BackendType.LOCAL, path), inSecondary = false)
                            navController.navigate(Routes.FILES) { launchSingleTop = true }
                        },
                        onBack = { navController.popBackStack() }
                    )
                }
            }
        }
    }

    // Global Modals
    previewModal?.let { modal ->
        FilePreviewModal(
            state = modal,
            savedPasswords = archivePasswords,
            onDismiss = vm::closePreview,
            onOpenExternal = { node -> vm.openExternal(node, ctx) },
            onOpenFolder = { path ->
                vm.navigateTo(FileRef(BackendType.LOCAL, path), inSecondary = false)
                navController.navigate(Routes.FILES) { launchSingleTop = true }
            },
            onComputeHashes = vm::computeNodeHashes,
            onComputeFolderSize = vm::computeFolderSizeForModal,
            onToggleNomedia = vm::toggleNomedia,
            onSaveText = vm::saveSmallTextFile,
            onReloadArchiveCharset = vm::reloadArchiveCharset,
            onExtractArchiveSmart = vm::extractArchiveSmart,
            onExtractArchiveEntry = vm::extractSingleArchiveEntry
        )
    }

    if (unfinishedTxs.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("发现未完成的文件传输事务") },
            text = {
                Text("检测到上次运行残留 ${unfinishedTxs.size} 条未提交传输 (${unfinishedTxs.first().title})，建议立即清理临时 .part 分片并回滚事务。")
            },
            confirmButton = {
                Button(onClick = { vm.recoverUnfinishedTransactions() }) { Text("清理并回滚") }
            }
        )
    }

    conflictDialog?.let { dlg ->
        ConflictPolicyDialog(
            state = dlg,
            onDismiss = {
                vm.dismissConflictDialog()
                vm.emitMessage("已取消操作")
            }
        )
    }

    incomingPrompt?.let { prompt ->
        IncomingTransferConsentDialog(
            prompt = prompt,
            onConfirm = { decision -> vm.respondIncomingTransfer(decision) },
            onReject = { vm.respondIncomingTransfer(null) }
        )
    }
}
