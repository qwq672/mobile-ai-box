package com.aibox.ui.nav

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.AIBoxApp
import com.aibox.data.db.SessionEntity
import com.aibox.ui.chat.cleanSessionTitle
import com.aibox.ui.theme.LocalReadingFontFamily
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

/** 当前聊天页实际打开的会话 id（由 ChatScreen 同步，用于抽屉内高亮当前会话）。 */
val LocalActiveSessionId = staticCompositionLocalOf { mutableStateOf(0L) }

private data class DrawerNavEntry(
    val route: String,
    val label: String,
    val icon: ImageVector
)

/**
 * AIBox 专属侧边抽屉（工具箱 + 对话双定位）：
 * - 保留工作台 / 模型 / 实验室 / 历史话题 4 个跨模块轻行入口；
 * - 中部弹性空间直接放可搜索的最近会话（按今天/昨天/7 天内/更早分组，长按重命名/删除）；
 * - 底部固定设置/帮助圆钮 + 赤陶「新对话」主胶囊。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppDrawerSheet(
    currentRoute: String?,
    onDismiss: () -> Unit,
    onNavigateRoute: (String) -> Unit,
    onOpenSession: (Long) -> Unit,
    onNewChat: () -> Unit
) {
    val screenWidth = LocalConfiguration.current.screenWidthDp
    val drawerWidth = (screenWidth * 0.82f).coerceAtMost(320f).dp

    ModalDrawerSheet(
        modifier = Modifier.width(drawerWidth),
        drawerShape = RoundedCornerShape(topEnd = 26.dp, bottomEnd = 26.dp),
        drawerContainerColor = MaterialTheme.colorScheme.background,
        drawerContentColor = MaterialTheme.colorScheme.onSurface,
        drawerTonalElevation = 0.dp,
        windowInsets = androidx.compose.foundation.layout.WindowInsets(0.dp, 0.dp, 0.dp, 0.dp)
    ) {
        val repo = remember { AIBoxApp.instance.container.chatRepository }
        val scope = rememberCoroutineScope()
        var query by remember { mutableStateOf("") }
        val sessionsFlow = remember(query) { repo.searchSessions(query) }
        val sessions by sessionsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        val activeSessionId = LocalActiveSessionId.current.value
        val isOnChat = currentRoute == Dest.Chat.route

        var menuForId by remember { mutableStateOf<Long?>(null) }
        var renameTarget by remember { mutableStateOf<SessionEntity?>(null) }
        var renameText by remember { mutableStateOf("") }
        var deleteTarget by remember { mutableStateOf<SessionEntity?>(null) }

        val isDarkDrawer = MaterialTheme.colorScheme.surface.luminance() < 0.5f
        val drawerTopColor = MaterialTheme.colorScheme.surfaceContainerLow
        val drawerMidColor = MaterialTheme.colorScheme.background
        val drawerGlowColor = MaterialTheme.colorScheme.primary
        val drawerDotBase = MaterialTheme.colorScheme.onSurfaceVariant
        Column(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    val w = size.width
                    val h = size.height
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(drawerTopColor, drawerMidColor, drawerTopColor)
                        )
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(drawerGlowColor.copy(alpha = if (isDarkDrawer) 0.10f else 0.09f), Color.Transparent),
                            center = androidx.compose.ui.geometry.Offset(w * 0.88f, h * 0.10f),
                            radius = w * 0.95f
                        ),
                        center = androidx.compose.ui.geometry.Offset(w * 0.88f, h * 0.10f),
                        radius = w * 0.95f
                    )
                    val dotColor = drawerDotBase.copy(alpha = if (isDarkDrawer) 0.07f else 0.055f)
                    val stepPx = 24.dp.toPx()
                    var yy = stepPx
                    while (yy < h) {
                        var xx = stepPx * 0.5f
                        while (xx < w) {
                            drawCircle(color = dotColor, radius = 0.85.dp.toPx(), center = androidx.compose.ui.geometry.Offset(xx, yy))
                            xx += stepPx
                        }
                        yy += stepPx
                    }
                }
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(top = 4.dp, bottom = 6.dp)
        ) {
            // 1. 刊头：宋体 AIBox（不附「本地大模型推理」，因同时支持在线模型）
            Column(Modifier.padding(start = 22.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)) {
                Text(
                    "AIBox",
                    fontFamily = com.aibox.ui.theme.NotoSerifScFamily,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    "纸感 · 本地与云端工作台",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    letterSpacing = 0.5.sp,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }

            // 2. 紧凑跨模块导航（对话 + 4 个跨模块入口，替代常驻底部导航栏）
            // 不再单列「对话」：与底部「新对话」功能重复；进入会话后直接由下方会话列表高亮对应会话。
            val navEntries = listOf(
                DrawerNavEntry(Dest.Home.route, "工作台", com.aibox.ui.components.AIBoxIcons.Home),
                DrawerNavEntry(Dest.Models.route, "模型", com.aibox.ui.components.AIBoxIcons.Chip),
                DrawerNavEntry(Dest.MediaStudio.route, "媒体工作室", com.aibox.ui.components.AIBoxIcons.ImageGen),
                DrawerNavEntry(Dest.Translate.route, "翻译", com.aibox.ui.components.AIBoxIcons.Translate),
                DrawerNavEntry(Dest.ModelLab.route, "模型实验室", com.aibox.ui.components.AIBoxIcons.Chart),
                DrawerNavEntry(Dest.History.route, "历史话题", com.aibox.ui.components.AIBoxIcons.History),
                DrawerNavEntry(Dest.Skills.route, "技能（Skills）", com.aibox.ui.components.AIBoxIcons.Book),
                DrawerNavEntry(Dest.Mcp.route, "MCP 服务器", com.aibox.ui.components.AIBoxIcons.Hub)
            )
            Column(Modifier.padding(horizontal = 14.dp)) {
                navEntries.forEach { item ->
                    val selected = currentRoute == item.route
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.11f)
                                else Color.Transparent
                            )
                            .clickable {
                                onDismiss()
                                onNavigateRoute(item.route)
                            }
                            .height(42.dp)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            item.icon,
                            contentDescription = null,
                            modifier = Modifier.size(19.dp),
                            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            item.label,
                            fontSize = 14.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // 3. 内嵌对话搜索（浅纸灰小框，无粗边框）
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 6.dp)
                    .height(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f))
                    .padding(horizontal = 11.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        com.aibox.ui.components.AIBoxIcons.Search,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                "搜索对话…",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // 4. 最近会话分组列表（弹性占满剩余空间）
            val groups = remember(sessions, query) { groupSessions(sessions, query.isNotBlank()) }
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
            ) {
                if (sessions.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            if (query.isBlank()) "还没有对话记录" else "没有找到相关对话",
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            modifier = Modifier.padding(start = 12.dp, top = 14.dp)
                        )
                    }
                }
                groups.forEach { (header, list) ->
                    if (header.isNotBlank()) {
                        item(key = "h_$header") {
                            Text(
                                header,
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                                modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 3.dp)
                            )
                        }
                    }
                    list.forEach { s ->
                        val active = isOnChat && activeSessionId == s.id
                        item(key = "s_${s.id}") {
                            Box(Modifier.fillMaxWidth().animateItem()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.11f)
                                            else Color.Transparent
                                        )
                                        .combinedClickable(
                                            onClick = {
                                                onDismiss()
                                                onOpenSession(s.id)
                                            },
                                            onLongClick = { menuForId = s.id }
                                        )
                                        .height(38.dp)
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = cleanSessionTitle(s.title),
                                        fontFamily = FontFamily.SansSerif,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                        color = if (active) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                DropdownMenu(
                                    expanded = menuForId == s.id,
                                    onDismissRequest = { menuForId = null }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("重命名", fontFamily = FontFamily.SansSerif) },
                                        onClick = {
                                            menuForId = null
                                            renameTarget = s
                                            renameText = cleanSessionTitle(s.title, fallback = "")
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "删除",
                                                fontFamily = FontFamily.SansSerif,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        onClick = {
                                            menuForId = null
                                            deleteTarget = s
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 查看全部历史小入口
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        onDismiss()
                        onNavigateRoute(Dest.History.route)
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "查看全部历史",
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    com.aibox.ui.components.AIBoxIcons.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }

            // 5. 底部固定条：设置/帮助圆钮 + 赤陶「新对话」胶囊
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable {
                            onDismiss()
                            onNavigateRoute(Dest.Settings.route)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        com.aibox.ui.components.AIBoxIcons.Settings,
                        contentDescription = "设置",
                        modifier = Modifier.size(19.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable {
                            onDismiss()
                            onNavigateRoute(Dest.Help.route)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        com.aibox.ui.components.AIBoxIcons.Info,
                        contentDescription = "帮助",
                        modifier = Modifier.size(19.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.weight(1f))
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable {
                            onDismiss()
                            onNewChat()
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        com.aibox.ui.components.AIBoxIcons.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "新对话",
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名对话", fontFamily = FontFamily.SansSerif) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val newTitle = renameText.trim()
                    renameTarget = null
                    if (newTitle.isNotEmpty()) {
                        scope.launch { repo.updateSessionTitle(target.id, newTitle) }
                    }
                }) { Text("保存", fontFamily = FontFamily.SansSerif) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("取消", fontFamily = FontFamily.SansSerif)
                }
            }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除对话？", fontFamily = FontFamily.SansSerif) },
            text = {
                Text(
                    "将删除「${cleanSessionTitle(target.title)}」及其全部消息，此操作不可撤销。",
                    fontFamily = FontFamily.SansSerif
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch { repo.deleteSession(target.id) }
                    if (isOnChat && activeSessionId == target.id) {
                        onDismiss()
                        onNewChat()
                    }
                }) {
                    Text(
                        "删除",
                        fontFamily = FontFamily.SansSerif,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("取消", fontFamily = FontFamily.SansSerif)
                }
            }
        )
    }
}
}

private fun groupSessions(
    sessions: List<SessionEntity>,
    searching: Boolean
): List<Pair<String, List<SessionEntity>>> {
    val sorted = sessions.sortedByDescending { if (it.lastUsedAt > 0) it.lastUsedAt else it.createdAt }
    if (searching) return listOf("" to sorted.take(40))

    val zone = ZoneId.systemDefault()
    val todayStart = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
    val dayMs = 24L * 60L * 60L * 1000L
    val yesterdayStart = todayStart - dayMs
    val weekStart = todayStart - 6 * dayMs

    val today = mutableListOf<SessionEntity>()
    val yesterday = mutableListOf<SessionEntity>()
    val week = mutableListOf<SessionEntity>()
    val earlier = mutableListOf<SessionEntity>()
    sorted.take(60).forEach { s ->
        val ts = if (s.lastUsedAt > 0) s.lastUsedAt else s.createdAt
        when {
            ts >= todayStart -> today.add(s)
            ts >= yesterdayStart -> yesterday.add(s)
            ts >= weekStart -> week.add(s)
            else -> earlier.add(s)
        }
    }
    return buildList {
        if (today.isNotEmpty()) add("今天" to today)
        if (yesterday.isNotEmpty()) add("昨天" to yesterday)
        if (week.isNotEmpty()) add("7 天内" to week)
        if (earlier.isNotEmpty()) add("更早" to earlier)
    }
}
