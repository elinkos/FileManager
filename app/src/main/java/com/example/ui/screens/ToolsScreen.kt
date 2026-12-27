package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.MainViewModel

private data class ToolEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val badgeCount: Int = 0,
    val onClick: () -> Unit
)

@Composable
fun ToolsScreen(
    vm: MainViewModel,
    onOpenBatchRename: () -> Unit,
    onOpenAuditTab: (Int) -> Unit,
    onOpenSettingsTab: (Int) -> Unit,
    onOpenAiAssistant: () -> Unit
) {
    val prefs by vm.prefs.collectAsState()
    val trashEntries by vm.trashEntries.collectAsState()
    val tasks by vm.taskQueue.tasks.collectAsState()
    val plans by vm.organizePlans.collectAsState()
    val passwords by vm.archivePasswords.collectAsState()
    val apkCount = vm.apkPackages.collectAsState().value.count { !it.isInstalledApp }

    val entries = buildList {
        add(ToolEntry("rename", "批量更名", "规则与后缀修复", Icons.Default.DriveFileRenameOutline, onClick = onOpenBatchRename))
        add(ToolEntry("dups", "相同文件", "全局或双目录比对", Icons.Default.FileCopy, onClick = { onOpenAuditTab(3) }))
        add(ToolEntry("apk", "安装包", "检查安装与备份", Icons.Default.Android, badgeCount = apkCount, onClick = { onOpenAuditTab(5) }))
        add(ToolEntry("vault", "密码本", "解压密码管理", Icons.Default.VpnKey, badgeCount = passwords.size, onClick = { onOpenSettingsTab(1) }))
        add(ToolEntry("trash", "回收站", "恢复或彻底删除", Icons.Default.DeleteOutline, badgeCount = trashEntries.size, onClick = { onOpenSettingsTab(2) }))
        add(ToolEntry("tasks", "任务队列", "后台进度与取消", Icons.Default.PendingActions, badgeCount = tasks.count { it.isRunning }, onClick = { onOpenSettingsTab(3) }))
        add(ToolEntry("plans", "整理计划", "预览执行与回滚", Icons.Default.PlaylistAddCheck, badgeCount = plans.size, onClick = { onOpenSettingsTab(4) }))
        add(
            ToolEntry(
                "ai",
                "AI 助手",
                if (prefs.aiEnabled) "分类整理与查找" else "默认关闭",
                Icons.Default.AutoAwesome,
                onClick = onOpenAiAssistant
            )
        )
        add(ToolEntry("settings", "设置", "权限、合集与AI", Icons.Default.Tune, onClick = { onOpenSettingsTab(0) }))
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("工具", style = MaterialTheme.typography.headlineMedium)
                    Text("常用文件处理与系统工具", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            items(entries, key = { it.id }) { tool ->
                ElevatedCard(
                    onClick = tool.onClick,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(42.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(tool.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                            if (tool.badgeCount > 0) {
                                Badge { Text("${tool.badgeCount}") }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(tool.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(tool.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
