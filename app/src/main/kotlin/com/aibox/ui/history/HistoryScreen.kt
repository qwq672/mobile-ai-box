package com.aibox.ui.history

import com.aibox.ui.ds.DsTopBar

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aibox.data.db.SessionEntity
import com.aibox.data.repo.SearchResult
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(
    vm: HistoryViewModel = viewModel(),
    onOpenSession: (Long) -> Unit = {},
    onCreateSession: (Long) -> Unit = {}
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val drawerState = com.aibox.ui.nav.LocalDrawerState.current
    val scope = rememberCoroutineScope()
    val snackbarHost = remember { SnackbarHostState() }

    var deleteTarget by remember { mutableStateOf<SessionEntity?>(null) }
    var renameTarget by remember { mutableStateOf<SessionEntity?>(null) }
    var renameText by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            DsTopBar(
                navigationIcon = {
                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                        Icon(com.aibox.ui.components.AIBoxIcons.Menu, contentDescription = "菜单")
                    }
                },
                title = { Text("历史话题", fontFamily = com.aibox.ui.theme.NotoSerifScFamily, fontSize = 20.sp, fontWeight = FontWeight.SemiBold) }
            )
        },
        floatingActionButton = {
            com.aibox.ui.components.AIBoxButton(
                text = "新建话题",
                onClick = {
                    vm.createSession("新话题 - ${System.currentTimeMillis() % 100000}", null) { id ->
                        onCreateSession(id)
                    }
                },
                style = com.aibox.ui.components.AIBoxButtonStyle.PRIMARY,
                leadingIcon = com.aibox.ui.components.AIBoxIcons.Add,
                modifier = Modifier.padding(bottom = 8.dp, end = 4.dp)
            )
        },
        snackbarHost = { SnackbarHost(snackbarHost) }
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
        ) {
            // 搜索框
            com.aibox.ui.components.AIBoxTextField(
                value = ui.searchQuery,
                onValueChange = vm::onSearchQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                placeholder = "搜索话题标题或消息内容",
                leadingIcon = com.aibox.ui.components.AIBoxIcons.Search,
                trailingIcon = {
                    if (ui.searchQuery.isNotEmpty()) {
                        com.aibox.ui.components.AIBoxIconButton(
                            icon = com.aibox.ui.components.AIBoxIcons.Close,
                            onClick = { vm.onSearchQueryChange("") },
                            contentDescription = "清除"
                        )
                    }
                }
            )

            if (ui.searchMode) {
                // 搜索结果模式：显示消息命中
                if (ui.searchResults.isEmpty()) {
                    EmptyState("无匹配结果", "试试搜索其它关键词")
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(ui.searchResults, key = { it.messageId }) { r ->
                            SearchResultRow(r, onClick = { onOpenSession(r.sessionId) })
                        }
                    }
                }
            } else {
                // 话题列表模式
                if (ui.sessions.isEmpty()) {
                    EmptyState("还没有历史话题", "点击右下角「新建话题」开始对话")
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(ui.sessions, key = { it.id }) { s ->
                            SessionCard(
                                session = s,
                                onClick = { onOpenSession(s.id) },
                                onRename = {
                                    renameTarget = s
                                    renameText = s.title
                                },
                                onDelete = { deleteTarget = s },
                                activityState = ui.runBadges[s.id],
                                unread = s.id in ui.unreadIds,
                                onStop = { vm.stopSession(s.id) }
                            )
                        }
                    }
                }
            }
        }
    }

    // 删除确认
    deleteTarget?.let { s ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除话题？") },
            text = { Text("「${s.title}」及其所有消息将被永久删除，共 ${s.messageCount} 条消息。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteSession(s.id)
                    deleteTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            }
        )
    }

    // 重命名对话框
    renameTarget?.let { s ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名话题") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (renameText.isNotBlank()) {
                        vm.renameSession(s.id, renameText.trim())
                    }
                    renameTarget = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun EmptyState(title: String, body: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Outlined.History,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionCard(
    session: SessionEntity,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    activityState: String?,
    unread: Boolean,
    onStop: () -> Unit
) {
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    com.aibox.ui.components.AIBoxCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    com.aibox.ui.chat.cleanSessionTitle(session.title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (activityState != null) {
                        Text(
                            when (activityState) {
                                "running" -> "生成中"
                                "queued" -> "排队中"
                                "confirm" -> "待确认"
                                else -> ""
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else if (unread) {
                        Text("新回复", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        "${session.messageCount} 条消息",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "·",
                        color = MaterialTheme.colorScheme.outline
                    )
                    Text(
                        formatter.format(Date(session.lastUsedAt)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                session.modelPath?.let {
                    Text(
                        it.substringAfterLast('/'),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (activityState != null || unread) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        when (activityState) {
                            "running" -> CircularProgressIndicator(
                                modifier = Modifier.size(13.dp),
                                strokeWidth = 1.4.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            "queued" -> Box(
                                Modifier
                                    .size(10.dp)
                                    .border(1.4.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                            )
                            "confirm" -> Box(
                                Modifier
                                    .size(8.dp)
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
                            )
                            else -> if (unread) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                                )
                            }
                        }
                    }
                }
                if (activityState != null) {
                    IconButton(onClick = onStop) {
                        Icon(
                            Icons.Outlined.Stop,
                            contentDescription = "停止该会话生成",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            com.aibox.ui.components.AIBoxIconButton(
                icon = com.aibox.ui.components.AIBoxIcons.Edit,
                onClick = onRename,
                contentDescription = "重命名",
                boxSize = 32.dp,
                iconSize = 17.dp
            )
            com.aibox.ui.components.AIBoxIconButton(
                icon = com.aibox.ui.components.AIBoxIcons.Trash,
                onClick = onDelete,
                contentDescription = "删除",
                tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
                boxSize = 32.dp,
                iconSize = 17.dp
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchResultRow(result: SearchResult, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = onClick,
                    label = { Text(result.sessionTitle, style = MaterialTheme.typography.labelSmall) },
                    leadingIcon = { Icon(Icons.Outlined.History, contentDescription = null, modifier = Modifier.size(14.dp)) },
                    colors = AssistChipDefaults.assistChipColors()
                )
                Text(
                    if (result.role == "user") "我" else "助手",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                result.content,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
