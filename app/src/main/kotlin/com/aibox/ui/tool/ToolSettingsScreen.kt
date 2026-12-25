package com.aibox.ui.tool
import com.aibox.ui.theme.squircleShape

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aibox.AIBoxApp
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolOptionType
import com.aibox.domain.tool.ToolScope
import com.aibox.ui.components.unified.AIBoxSheet

/**
 * 工具调用设置页（纸感重构版）。
 *
 * - 顶部三态分段：共用 | 云端 | 本地（云端/本地支持独立覆写，也可恢复跟随共用）
 * - 按用途分组（替代开发视角的「基础/高级」），单行：单色细线图标 + 黑体名称 + 状态小字 + Switch
 * - 点击行主体弹出 [AIBoxSheet] 查看详情、修改工具参数选项、权限与自动确认；不再把参数平铺在主页
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolSettingsScreen(
    onBack: () -> Unit,
    initialScope: ToolScope? = null,
    onOpenImageGen: () -> Unit = {},
    vm: ToolSettingsViewModel = viewModel(
        factory = ToolSettingsViewModelFactory(
            toolRegistry = AIBoxApp.instance.container.toolRegistry,
            toolSettingsRepository = AIBoxApp.instance.container.toolSettingsRepository
        )
    )
) {
    val tools by vm.tools.collectAsStateWithLifecycle()
    val scope by vm.scope.collectAsStateWithLifecycle()
    val scopeState by vm.scopeState.collectAsStateWithLifecycle()
    val autoConfirmIds by vm.autoConfirmIds.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf("") }
    var detailToolId by remember { mutableStateOf<String?>(null) }
    var showInfo by remember { mutableStateOf(false) }
    var githubExpanded by remember { mutableStateOf(false) }
    var confirmResetScope by remember { mutableStateOf<ToolScope?>(null) }
    var showMiniAppPreview by remember { mutableStateOf(false) }

    val effectiveIds = scopeState.effective(scope)
    val isOverride = when (scope) {
        ToolScope.SHARED -> true
        ToolScope.CLOUD -> scopeState.cloudOverride != null
        ToolScope.LOCAL -> scopeState.localOverride != null
    }

    // initialScope 为 null（从底部 Tab 默认进入）时，自动跟随当前聊天生效模型的作用域，避免在「共用」里改了开关模型却收不到。
    val autoScope by androidx.compose.runtime.produceState<ToolScope?>(initialValue = null) {
        val isCloud = runCatching { AIBoxApp.instance.container.inferenceEngine.isCloudActive() }.getOrDefault(false)
        value = if (isCloud) ToolScope.CLOUD else ToolScope.LOCAL
    }
    var autoScopeApplied by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(initialScope) {
        if (initialScope != null) vm.setScope(initialScope)
    }
    androidx.compose.runtime.LaunchedEffect(autoScope, initialScope) {
        if (initialScope == null && autoScope != null && !autoScopeApplied) {
            vm.setScope(autoScope!!)
            autoScopeApplied = true
        }
    }
    val groups = remember(tools, query) { groupTools(tools, query) }
    val detailTool = detailToolId?.let { id -> tools.firstOrNull { it.id == id } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Text(
                        "工具",
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. 作用域分段选择器
            item(key = "scope_segment") {
                ScopeSegmented(
                    selected = scope,
                    onSelect = { vm.setScope(it) }
                )
            }

            // 2. 作用域状态与说明行
            item(key = "scope_status") {
                Column {
                    val effectiveCount = tools.count { it.id in effectiveIds }
                    when (scope) {
                        ToolScope.SHARED -> {
                            Text(
                                text = "已启用 $effectiveCount / ${tools.size} 个工具 · 作为未单独定制模型的默认配置",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (scopeState.cloudOverride != null || scopeState.localOverride != null) {
                                val which = buildList {
                                    if (scopeState.cloudOverride != null) add("云端模型")
                                    if (scopeState.localOverride != null) add("本地模型")
                                }.joinToString("、")
                                Spacer(Modifier.heightIn(8.dp))
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = squircleShape(14.dp),
                                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                ) {
                                    Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                        Text(
                                            "注意：$which 当前使用独立工具列表，在「共用」页改动开关不会直接同步给它们。",
                                            fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 17.sp,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Row(Modifier.padding(top = 4.dp)) {
                                            TextButton(onClick = { vm.syncSharedToOverrides() }) {
                                                Text("把共用开关同步过去", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            TextButton(onClick = { vm.resetAllOverrides() }) {
                                                Text("全部恢复跟随共用", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        ToolScope.CLOUD, ToolScope.LOCAL -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (isOverride)
                                    "已单独定制（启用 $effectiveCount / ${tools.size} 项）"
                                else "当前跟随共用设置",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            if (isOverride) {
                                Text(
                                    text = "恢复跟随共用",
                                    fontFamily = FontFamily.SansSerif,
                                    fontSize = 12.5.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable { confirmResetScope = scope }
                                        .padding(vertical = 4.dp, horizontal = 4.dp)
                                )
                            } else {
                                Text(
                                    text = "单独定制",
                                    fontFamily = FontFamily.SansSerif,
                                    fontSize = 12.5.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable { vm.customizeScope(scope) }
                                        .padding(vertical = 4.dp, horizontal = 4.dp)
                                )
                            }
                        }
                    }

                    if (scope == ToolScope.LOCAL) {
                        Spacer(Modifier.heightIn(6.dp))
                        Text(
                            text = "本地模型通过提示词模拟工具调用，建议控制在 5~8 个常用工具内，过多会占用上下文并降低准确率。",
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = if (effectiveIds.size > 10) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 3. 搜索框
            item(key = "search_field") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            "搜索工具名称或功能",
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 13.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    trailingIcon = {
                        IconButton(onClick = { showInfo = true }) {
                            Icon(
                                Icons.Outlined.Info,
                                contentDescription = "关于工具调用",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )
                )
            }

            // 4. 分组开关列表
            if (groups.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = if (query.isBlank()) "暂无已注册的工具" else "没有匹配「$query」的工具",
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp, top = 8.dp)
                    )
                }
            }
            items(groups, key = { "group_${it.key}" }) { group ->
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp, bottom = 8.dp)
                    ) {
                        Text(
                            text = group.title,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "${group.tools.count { it.id in effectiveIds }} / ${group.tools.size}",
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                        )
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            0.5.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
                    ) {
                        Column {
                            if (group.key == "github" && !githubExpanded && query.isBlank()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { githubExpanded = true }
                                        .padding(horizontal = 14.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Outlined.Build,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "GitHub 读写工具",
                                            fontFamily = FontFamily.SansSerif,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            "已启用 ${group.tools.count { it.id in effectiveIds }} 项 · 展开可逐项开关",
                                            fontFamily = FontFamily.SansSerif,
                                            fontSize = 11.5.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(
                                        Icons.Outlined.ChevronRight,
                                        contentDescription = "展开",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            } else {
                                group.tools.forEachIndexed { index, tool ->
                                    if (index > 0) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 46.dp),
                                            thickness = 0.5.dp,
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                                        )
                                    }
                                    val enabled = tool.id in effectiveIds
                                    val autoConfirmed = tool.id in autoConfirmIds
                                    ToolSwitchRow(
                                        tool = tool,
                                        enabled = enabled,
                                        statusText = when {
                                            !enabled -> ""
                                            tool.requiresConfirmation && autoConfirmed -> "自动执行"
                                            tool.requiresConfirmation -> "需确认"
                                            else -> ""
                                        },
                                        onToggle = { vm.toggleTool(tool.id, it, scope) },
                                        onClick = { detailToolId = tool.id }
                                    )
                                }
                                if (group.key == "github" && githubExpanded && query.isBlank()) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 46.dp),
                                        thickness = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { githubExpanded = false }
                                            .padding(vertical = 10.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "收起 GitHub 工具",
                                            fontFamily = FontFamily.SansSerif,
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Icon(
                                            Icons.Outlined.ExpandLess,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "bottom_space") { Spacer(Modifier.size(24.dp)) }
        }
    }

    // 工具详情 Sheet：参数选项、自动确认、权限、说明集中在这里，不再平铺主页
    detailTool?.let { tool ->
        AIBoxSheet(
            onDismiss = { detailToolId = null },
            title = tool.displayName
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = tool.description,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 启用开关
                SheetToggleRow(
                    title = "启用此工具",
                    subtitle = "当前编辑作用域：${scopeLabel(scope)}",
                    checked = tool.id in effectiveIds,
                    onChange = { vm.toggleTool(tool.id, it, scope) }
                )

                if (tool.requiresConfirmation) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                    SheetToggleRow(
                        title = "自动确认（不再弹窗）",
                        subtitle = "开启后模型调用此工具直接执行，无需每次手动确认。请确认你信任该工具。",
                        checked = tool.id in autoConfirmIds,
                        onChange = { vm.toggleAutoConfirm(tool.id, it) }
                    )
                }

                if (tool.options.isNotEmpty()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                    ToolOptionsBlock(tool = tool, vm = vm)
                }

                if (tool.id == "generate_image" || tool.id == "edit_image") {
                    OutlinedButton(
                        onClick = {
                            detailToolId = null
                            onOpenImageGen()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("打开生图工作台（配置默认生图模型）", fontFamily = FontFamily.SansSerif)
                    }
                }

                if (tool.id == "zchat_miniapp") {
                    OutlinedButton(
                        onClick = {
                            detailToolId = null
                            showMiniAppPreview = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("本地 WebView 预览小程序工程", fontFamily = FontFamily.SansSerif)
                    }
                }

                if (tool.id == "gps_location") {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                    LocationPermissionRow()
                }

                val schema = tool.getParameterSchema()
                val params = schema.required + schema.optional
                if (params.isNotEmpty()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "模型可调用的参数",
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Medium,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        params.forEach { p ->
                            Text(
                                "· ${p.name}（${p.type.name.lowercase()}）：${p.description}",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Text(
                    "ID: ${tool.id}  ·  版本 ${tool.version}  ·  ${tool.author}",
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
        }
    }

    if (showMiniAppPreview) {
        ZChatMiniAppPreviewDialog(onDismiss = { showMiniAppPreview = false })
    }

    // 恢复跟随共用：轻确认防误触（会丢弃当前独立配置）
    confirmResetScope?.let { targetScope ->
        AlertDialog(
            onDismissRequest = { confirmResetScope = null },
            title = { Text("恢复跟随共用设置？", fontFamily = FontFamily.SansSerif) },
            text = {
                Text(
                    "「${scopeLabel(targetScope)}」当前的独立开关选择将被清除，之后与「共用」保持一致。",
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.resetOverride(targetScope)
                    confirmResetScope = null
                }) { Text("恢复跟随") }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetScope = null }) { Text("取消") }
            }
        )
    }

    // 顶部 ⓘ 说明弹层：替代原底部三大段文字说明
    if (showInfo) {
        AIBoxSheet(onDismiss = { showInfo = false }, title = "关于工具调用") {
            Column(
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                InfoLine("共用 / 云端 / 本地", "「共用」是默认配置；切到「云端」或「本地」后拨动开关，即自动为该模型类型单独定制，互不影响。点「恢复跟随共用」可重新同步。")
                InfoLine("云端与本地差别", "云端模型走原生 function calling，可同时下发较多工具；本地 GGUF 模型通过文本提示词模拟调用，建议只开常用小工具以保证速度。")
                InfoLine("需确认与自动执行", "涉及改文件、联网之外写入操作的工具默认每次执行前弹窗确认；在工具详情里开启「自动确认」后不再弹窗。执行记录可在「设置 → 调试 → 运行日志」查看。")
            }
        }
    }
}

private fun scopeLabel(s: ToolScope): String = when (s) {
    ToolScope.SHARED -> "全部共用"
    ToolScope.CLOUD -> "云端模型"
    ToolScope.LOCAL -> "本地模型"
}

@Composable
private fun InfoLine(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            title,
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            body,
            fontFamily = FontFamily.SansSerif,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ScopeSegmented(
    selected: ToolScope,
    onSelect: (ToolScope) -> Unit
) {
    val items = listOf(
        ToolScope.SHARED to "共用",
        ToolScope.CLOUD to "云端",
        ToolScope.LOCAL to "本地"
    )
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(3.dp)) {
            items.forEach { (s, label) ->
                val active = s == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(19.dp))
                        .background(if (active) MaterialTheme.colorScheme.background else Color.Transparent)
                        .clickable { onSelect(s) }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 13.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontFamily = FontFamily.SansSerif,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.size(2.dp))
                Text(
                    subtitle,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/* ==================== 工具行与分组 ==================== */

private data class ToolGroup(val key: String, val title: String, val tools: List<Tool>)

private fun groupTools(tools: List<Tool>, rawQuery: String): List<ToolGroup> {
    val q = rawQuery.trim()
    val filtered = tools.filter {
        q.isBlank() || it.displayName.contains(q, ignoreCase = true) ||
            it.description.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true)
    }
    val buckets = linkedMapOf(
        "search" to Pair("搜索与阅读", mutableListOf<Tool>()),
        "image_gen" to Pair("图像创作", mutableListOf<Tool>()),
        "daily" to Pair("日常与计算", mutableListOf<Tool>()),
        "location" to Pair("地图、天气与位置", mutableListOf<Tool>()),
        "files_code" to Pair("文件与终端", mutableListOf<Tool>()),
        "github" to Pair("GitHub 工具", mutableListOf<Tool>()),
        "service" to Pair("第三方服务", mutableListOf<Tool>()),
        "device" to Pair("设备与交互", mutableListOf<Tool>())
    )
    filtered.forEach { t ->
        val key = when {
            t.id in setOf("web_search", "url_reader", "image_search") -> "search"
            t.id in setOf("generate_image", "edit_image") -> "image_gen"
            t.id in setOf("datetime", "calculator") -> "daily"
            t.id == "map_search" || t.id == "gps_location" || t.id.startsWith("amap_") -> "location"
            t.id.startsWith("zchat_") -> "service"
            t.id in setOf("file_read", "file_write", "shell") || t.id.startsWith("workspace") -> "files_code"
            t.id.startsWith("github") -> "github"
            t.id == "email_send" || t.id.startsWith("email") -> "service"
            else -> "device"
        }
        buckets[key]?.second?.add(t)
    }
    return buckets.entries
        .filter { it.value.second.isNotEmpty() }
        .map { (k, pair) -> ToolGroup(k, pair.first, pair.second) }
}

private fun toolIcon(tool: Tool): ImageVector = when (tool.id) {
    "web_search" -> Icons.Outlined.Search
    "url_reader" -> Icons.Outlined.Language
    "image_search" -> Icons.Outlined.Image
    "datetime" -> Icons.Outlined.Schedule
    "calculator" -> Icons.Outlined.Calculate
    "map_search" -> Icons.Outlined.Map
    "generate_image" -> Icons.Outlined.Image
    "edit_image" -> Icons.Outlined.Brush
    "amap_weather" -> Icons.Outlined.WbSunny
    "amap_search_poi" -> Icons.Outlined.Place
    "amap_geocode" -> Icons.Outlined.LocationOn
    "zchat_query" -> Icons.Outlined.Search
    "zchat_send_message" -> Icons.AutoMirrored.Outlined.Send
    "zchat_jubo_publish" -> Icons.Outlined.Article
    "zchat_miniapp" -> Icons.Outlined.Apps
    "file_read", "file_write" -> Icons.Outlined.Description
    "shell" -> Icons.Outlined.Build
    "github", "github_write" -> Icons.Outlined.Build
    "email_send" -> Icons.Outlined.MailOutline
    "gps_location" -> Icons.Outlined.LocationOn
    "phone_control" -> Icons.Outlined.Smartphone
    "device_info_basic", "device_info_advanced" -> Icons.Outlined.Memory
    else -> if (tool.id.contains("phone")) Icons.Outlined.Phone else Icons.Outlined.Memory
}

@Composable
private fun ToolSwitchRow(
    tool: Tool,
    enabled: Boolean,
    statusText: String,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = toolIcon(tool),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = tool.displayName,
                fontFamily = FontFamily.SansSerif,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = tool.description,
                fontFamily = FontFamily.SansSerif,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (statusText.isNotBlank()) {
            Spacer(Modifier.width(6.dp))
            Text(
                text = statusText,
                fontFamily = FontFamily.SansSerif,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(6.dp))
        Switch(checked = enabled, onCheckedChange = onToggle)
    }
}

/* ==================== 选项与权限（详情 Sheet 内复用） ==================== */

@Composable
private fun ToolOptionsBlock(tool: Tool, vm: ToolSettingsViewModel) {
    val values by remember(tool.id) { vm.optionsOf(tool.id) }
        .collectAsStateWithLifecycle(initialValue = emptyMap())

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "工具选项",
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        tool.options.forEach { spec ->
            val value = values[spec.key] ?: spec.defaultValue
            when (spec.type) {
                ToolOptionType.CHOICE -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            spec.title,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            spec.choices.forEach { choice ->
                                val engineBrand = if (tool.id == "web_search" && spec.key == "default_engine") {
                                    when (choice.value) {
                                        "duckduckgo" -> "duckduckgo"
                                        "tavily" -> "tavily"
                                        "exa" -> "exa"
                                        "brave" -> "brave"
                                        "deepseek" -> "deepseek"
                                        else -> null
                                    }
                                } else null
                                FilterChip(
                                    selected = value == choice.value,
                                    onClick = { vm.setOption(tool.id, spec.key, choice.value) },
                                    leadingIcon = if (engineBrand != null) {
                                        {
                                            com.aibox.ui.components.BrandIcon(
                                                brandKey = engineBrand,
                                                size = 16.dp,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    } else null,
                                    label = {
                                        Text(
                                            choice.label,
                                            fontFamily = FontFamily.SansSerif,
                                            fontSize = 12.sp
                                        )
                                    }
                                )
                            }
                        }
                        if (spec.description.isNotBlank()) {
                            Text(
                                spec.description,
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                ToolOptionType.INTEGER -> {
                    val current = value.toIntOrNull()?.coerceIn(spec.min, spec.max) ?: spec.min
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                spec.title,
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "$current",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = current.toFloat(),
                            onValueChange = { vm.setOption(tool.id, spec.key, it.toInt().toString()) },
                            valueRange = spec.min.toFloat()..spec.max.toFloat(),
                            steps = ((spec.max - spec.min) / 500 - 1).coerceAtLeast(0)
                        )
                        if (spec.description.isNotBlank()) {
                            Text(
                                spec.description,
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                ToolOptionType.BOOLEAN -> {
                    SheetToggleRow(
                        title = spec.title,
                        subtitle = spec.description,
                        checked = value.toBooleanStrictOrNull() ?: true,
                        onChange = { vm.setOption(tool.id, spec.key, it.toString()) }
                    )
                }
                ToolOptionType.TEXT -> {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { vm.setOption(tool.id, spec.key, it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(spec.title, fontFamily = FontFamily.SansSerif) },
                        placeholder = { Text(spec.description, fontFamily = FontFamily.SansSerif) },
                        singleLine = true,
                        visualTransformation = if (com.aibox.domain.tool.isSensitiveToolOptionKey(spec.key)) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        shape = MaterialTheme.shapes.small
                    )
                }
            }
        }
    }
}

@Composable
private fun LocationPermissionRow() {
    val context = LocalContext.current
    fun granted(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    var hasPermission by remember { mutableStateOf(granted()) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { hasPermission = granted() }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "定位权限",
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.5.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                if (hasPermission) "已授权。精确位置选项需要「精确」权限。"
                else "未授权，GPS 工具无法工作。仅在你使用定位时才会上报坐标。",
                fontFamily = FontFamily.SansSerif,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(
            onClick = {
                if (!hasPermission) {
                    launcher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }
            },
            enabled = !hasPermission
        ) {
            Text(
                if (hasPermission) "已授权" else "授予",
                fontFamily = FontFamily.SansSerif
            )
        }
    }
}
