package com.aibox.ui.settings

import com.aibox.ui.ds.DsTopBar

import android.widget.Toast
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import com.aibox.ui.ds.DsDivider
import com.aibox.ui.ds.DsGroupCard
import com.aibox.ui.ds.DsRadio
import com.aibox.ui.ds.DsRow
import com.aibox.ui.ds.DsSectionLabel
import com.aibox.ui.ds.DsSegmented
import com.aibox.ui.ds.dsProgressiveGlass
import com.aibox.ui.theme.GLASS_OFF
import com.aibox.ui.theme.LocalGlassMode
import com.aibox.ui.theme.glassSource
import com.aibox.ui.theme.rememberAIBoxHazeState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.BorderStroke
import com.aibox.domain.inference.BackendType
import com.aibox.ui.components.SliderWithLabel
import com.aibox.ui.components.SwitchRow
import com.aibox.ui.theme.hairlineBrush
import com.aibox.ui.theme.squircleCardShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import com.aibox.ui.components.unified.cardListItemColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    vm: SettingsViewModel = viewModel(),
    onOpenThermal: () -> Unit = {},
    onOpenToolSettings: () -> Unit = {},
    // G-settings-fix：新增入口跳转到推理优化设置页（开关式优化统一归口处）
    onOpenOptimization: () -> Unit = {},
    // 调试：纯净聊天（不注入任何提示词 / 工具，用于定位幻觉与复读来源）
    onOpenDebugChat: () -> Unit = {},
    // 运行日志查看器
    onOpenLogs: () -> Unit = {},
    // 模型管理（快捷入口）
    onOpenModels: () -> Unit = {},
    // 推理参数与采样（独立子页）
    onOpenInferenceParams: () -> Unit = {},
    // 重置设置（独立子页）
    onOpenReset: () -> Unit = {},
    // 数据导入与导出（独立子页）
    onOpenDataManagement: () -> Unit = {},
    // P4-B：全局搜索入口（复用 SearchScreen，含设置项别名命中）
    onOpenSearch: () -> Unit = {},
    // 推理框架与按需运行库（.so 下载与安装）独立管理页
    onOpenFrameworks: () -> Unit = {},
    onOpenWorkspace: () -> Unit = {},
    initialSubPage: Int = 0,
    onExitSubPage: (() -> Unit)? = null
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val cfg = ui.config
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val snackbarHost = remember { SnackbarHostState() }
    val drawerState = com.aibox.ui.nav.LocalDrawerState.current
    val scope = rememberCoroutineScope()
    // 方向 A：主页是纯入口目录（所有组统一 SectionHeader + Card + QuickEntryRow）；
    // 外观 / 对话 / 开发者选项的详细控件全部收进各自二级页，不再在主页内联展开十几张卡。
    // 0=主页 1=外观 2=对话 3=开发者选项。TopAppBar 与系统返回键随之回到主页。
    var subPage by remember { mutableStateOf(initialSubPage) }
    val listState = rememberLazyListState()
    BackHandler(enabled = subPage != 0) {
        if (subPage == initialSubPage && initialSubPage != 0 && onExitSubPage != null) onExitSubPage() else subPage = 0
    }

    val hazeState = rememberAIBoxHazeState()
    val glassMode = LocalGlassMode.current

    Scaffold(
        topBar = {
            DsTopBar(
                modifier = Modifier.dsProgressiveGlass(hazeState, MaterialTheme.colorScheme.background, glassMode, isTop = true),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
                navigationIcon = {
                    if (subPage == 0) {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(com.aibox.ui.components.AIBoxIcons.Menu, contentDescription = "菜单")
                        }
                    } else {
                        IconButton(onClick = {
                            if (subPage == initialSubPage && initialSubPage != 0 && onExitSubPage != null) onExitSubPage() else subPage = 0
                        }) {
                            Icon(
                                Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "返回设置"
                            )
                        }
                    }
                },
                title = {
                    Text(
                        when (subPage) {
                            1 -> "外观"
                            2 -> "对话"
                            3 -> "开发者选项"
                            4 -> "我的身份"
                            5 -> "总记忆"
                            else -> "设置"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontFamily = com.aibox.ui.theme.LocalReadingFontFamily.current,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    IconButton(onClick = onOpenSearch) {
                        Icon(Icons.Outlined.Search, contentDescription = "搜索设置")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHost) }
    ) { inner ->
        // UI 动效：首次进入与切换一级/二级设置页时轻淡入，并在切页时回到列表顶部
        val pageAlpha = remember { Animatable(1f) }
        var prevSubPage by remember { mutableStateOf(subPage) }
        val reduceMotion = com.aibox.ui.theme.LocalReduceMotion.current
        LaunchedEffect(subPage, reduceMotion) {
            if (prevSubPage != subPage) {
                prevSubPage = subPage
                listState.scrollToItem(0)
                // 只在切二级页时做轻度淡入（0.72 -> 1），首进与减弱动态模式不整屏闪白
                if (!reduceMotion) {
                    pageAlpha.snapTo(0.72f)
                    pageAlpha.animateTo(1f, tween(durationMillis = 180, easing = com.aibox.ui.theme.MotionSpec.enterEasing))
                }
            } else if (reduceMotion) {
                pageAlpha.snapTo(1f)
            }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = pageAlpha.value }
                .glassSource(hazeState, glassMode != GLASS_OFF),
            state = listState,
            contentPadding = PaddingValues(
                start = com.aibox.ui.theme.DesignTokens.spacing20,
                end = com.aibox.ui.theme.DesignTokens.spacing20,
                top = inner.calculateTopPadding() + 8.dp,
                bottom = inner.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            /* ============== 常用（主页唯一入口目录组，全部带图标 + 箭头，一组一卡） ============== */
            if (subPage == 0) {
            item(key = "sec_common") {
                val colorLabel = when (ui.colorMode) {
                    "monet" -> "莫奈"
                    "mono" -> "黑白"
                    "custom" -> "自选"
                    else -> "纸感"
                }
                val themeLabel = when (ui.darkTheme) {
                    "light" -> "浅色"
                    "dark" -> "深色"
                    else -> "跟随系统"
                }
                val thinkLabel = when (ui.thinkingLevel) {
                    "off" -> "思考关"
                    "low" -> "思考·低"
                    "high" -> "思考·高"
                    else -> "思考·中"
                }
                SectionHeader(title = "对话与仪器")
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = com.aibox.ui.theme.DesignTokens.shapeCard,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                ) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        QuickEntryRow(
                            title = "外观",
                            value = "$colorLabel · $themeLabel",
                            icon = com.aibox.ui.components.AIBoxIcons.Sliders,
                            onClick = { subPage = 1 }
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "对话",
                            value = thinkLabel,
                            icon = com.aibox.ui.components.AIBoxIcons.Chat,
                            onClick = { subPage = 2 }
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "我的身份",
                            value = "角色扮演用户形象",
                            icon = com.aibox.ui.components.AIBoxIcons.Mask,
                            onClick = { subPage = 4 }
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "总记忆",
                            value = "通用长期记忆",
                            icon = com.aibox.ui.components.AIBoxIcons.Brain,
                            onClick = { subPage = 5 }
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "推理参数与采样",
                            icon = com.aibox.ui.components.AIBoxIcons.SlidersCircle,
                            onClick = onOpenInferenceParams
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "推理优化与电量",
                            icon = com.aibox.ui.components.AIBoxIcons.Thermometer,
                            onClick = onOpenOptimization
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "推理框架与运行库",
                            icon = com.aibox.ui.components.AIBoxIcons.Chip,
                            onClick = onOpenFrameworks
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "工具与联网",
                            icon = com.aibox.ui.components.AIBoxIcons.Wrench,
                            onClick = onOpenToolSettings
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "模型与云端",
                            icon = com.aibox.ui.components.AIBoxIcons.Hub,
                            onClick = onOpenModels
                        )
                    }
                }
            }
            } // end if (subPage == 0) 常用

            /* ============== 外观（二级页=内联控件） ============== */
            if (subPage == 1) {
                item(key = "sec_appearance") {
                    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        // 01 配色方案：四档互斥单选，替代旧「动态取色 + 中性配色 + 主色」三键互斥短路
                        Column {
                            DsSectionLabel("配色方案", "01")
                            DsGroupCard {
                                val colorOpts = listOf(
                                    Triple("paper", "纸感微彩（默认）" to "暖纸底 + 赤陶信号色，低饱和杂志感", Color(0xFFB84A32)),
                                    Triple("monet", "莫奈·微染" to "只取壁纸色相轻染主色，纸底不染", Color(0xFF6C8A7E)),
                                    Triple("mono", "黑白极简" to "纯灰阶底色与强调色，只留状态点缀", Color(0xFF4A4A4A)),
                                    Triple("custom", "自选主色" to "纸底保持干净，只换你喜欢的强调色", Color(android.graphics.Color.parseColor(ui.accentColor.takeIf { it.startsWith("#") } ?: "#B84A32")))
                                )
                                colorOpts.forEachIndexed { idx, (id, pair, dot) ->
                                    val (title, sub) = pair
                                    DsRow(
                                        title = title,
                                        subtitle = sub,
                                        onClick = { vm.onColorModeChange(id) },
                                        showArrow = false,
                                        trailing = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Box(
                                                    Modifier
                                                        .size(16.dp)
                                                        .clip(CircleShape)
                                                        .background(dot)
                                                )
                                                Spacer(Modifier.size(10.dp))
                                                DsRadio(selected = ui.colorMode == id)
                                            }
                                        }
                                    )
                                    if (idx != colorOpts.lastIndex) DsDivider(indented = false)
                                }
                                if (ui.colorMode == "custom") {
                                    DsDivider(indented = false)
                                    Column(
                                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Text("主色预设", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            listOf("#B84A32", "#B85535", "#4F7A5B", "#3D6DE0", "#B87B24", "#9E3B52").forEach { hex ->
                                                val c = Color(android.graphics.Color.parseColor(hex))
                                                val sel = ui.accentColor.equals(hex, ignoreCase = true)
                                                Box(
                                                    Modifier
                                                        .size(28.dp)
                                                        .clip(CircleShape)
                                                        .background(c)
                                                        .border(
                                                            width = if (sel) 2.dp else 1.dp,
                                                            color = if (sel) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                                            shape = CircleShape
                                                        )
                                                        .clickable { vm.onAccentColorChange(hex) }
                                                )
                                            }
                                        }
                                        var hue by remember(ui.accentColor) {
                                            mutableStateOf(hueOfHex(ui.accentColor).takeIf { it >= 0f } ?: 15f)
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text("色相", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Spacer(Modifier.size(10.dp))
                                            Slider(
                                                value = hue,
                                                onValueChange = { hue = it },
                                                onValueChangeFinished = { vm.onAccentColorChange(hsvToHex(hue)) },
                                                valueRange = 0f..360f,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 02 主题模式与字体样式
                        Column {
                            DsSectionLabel("主题与字体", "02")
                            DsGroupCard {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("主题模式", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                    DsSegmented(
                                        options = listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色"),
                                        selected = ui.darkTheme,
                                        onSelect = { vm.onDarkThemeChange(it) }
                                    )
                                }
                                DsDivider(indented = false)
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("字体样式", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                    DsSegmented(
                                        options = listOf("system" to "系统默认", "serif" to "衬线字体"),
                                        selected = ui.fontStyle,
                                        onSelect = { vm.onFontStyleChange(it) }
                                    )
                                    HelpText("衬线字体内嵌思源宋体简体中文（7500+ 字），作用于刊头标题与阅读正文；按钮标签和参数保持黑体清晰，不受 ROM 缺字体影响。")
                                }
                            }
                        }

                        // 03 形状、玻璃与动效
                        Column {
                            DsSectionLabel("材质与手感", "03")
                            DsGroupCard {
                                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                    SliderWithLabel(
                                        title = "圆角大小",
                                        value = ui.cornerScale,
                                        valueRange = 0.5f..1.6f,
                                        valueText = "%.1fx".format(ui.cornerScale),
                                        onValueChange = vm::onCornerScaleChange
                                    )
                                    HelpText("统一调整气泡、卡片、输入框的圆角；0.5x 更方正，1.6x 更圆润。")
                                }
                                DsDivider(indented = false)
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("磨砂玻璃", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                    DsSegmented(
                                        options = listOf("0" to "关闭", "1" to "标准", "2" to "通透"),
                                        selected = ui.glassMode.toString(),
                                        onSelect = { vm.onGlassModeChange(it.toInt()) }
                                    )
                                    HelpText("顶栏与底部导航坞使用渐进模糊并延伸至状态栏/导航栏；静态卡片不做模糊以省 GPU 与保持正文对比度。")
                                }
                                DsDivider(indented = false)
                                DsDivider(indented = false)
                                HomeBackgroundSettingRow()
                                SwitchRow(
                                    title = "减弱动态效果",
                                    subtitle = "关闭打字机缓冲、呼吸光标与过渡动画，回复逐 token 直出",
                                    checked = ui.reduceMotion,
                                    onCheckedChange = vm::onReduceMotionChange
                                )
                            }
                        }
                    }
                }
            } // end if (subPage == 1) 外观二级页


            /* ============== 对话（二级页=内联控件） ============== */
            if (subPage == 2) {
                item(key = "sec_chat") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = squircleCardShape(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(1.dp, hairlineBrush())
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = cfg.systemPrompt,
                            onValueChange = { vm.update(cfg.copy(systemPrompt = it)) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("系统提示词（System Prompt）") },
                            placeholder = { Text("例：你是一个严谨的助手，用中文简洁回答。留空则不附加。") },
                            minLines = 2,
                            maxLines = 5,
                            shape = MaterialTheme.shapes.small
                        )
                        HorizontalDivider()
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Outlined.Psychology,
                                    contentDescription = null,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(Modifier.size(12.dp))
                                Text(
                                    "思考强度",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Spacer(Modifier.size(4.dp))
                            Text(
                                "仅对支持思考的模型生效：本地需 Qwen3 等带思考模板的模型，云端按供应商下发（DeepSeek thinking / 通义 enable_thinking / OpenAI reasoning_effort）。普通对话模型无论选哪档都不会有变化。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.size(8.dp))
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                val opts = listOf(
                                    "off" to "关闭",
                                    "low" to "低",
                                    "medium" to "中",
                                    "high" to "高"
                                )
                                opts.forEachIndexed { i, (id, label) ->
                                    SegmentedButton(
                                        selected = ui.thinkingLevel == id,
                                        onClick = { vm.onThinkingLevelChange(id) },
                                        shape = SegmentedButtonDefaults.itemShape(i, opts.size)
                                    ) { Text(label) }
                                }
                            }
                            Spacer(Modifier.size(14.dp))
                            // 输出上限 max_tokens：0=自动（按思考档位给官方默认），>0=自定义
                            Text(
                                "输出上限（max_tokens）",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.size(4.dp))
                            Text(
                                "思考链 + 正文共用的额度。自动档：普通思考给 64K、“高”档给 128K；" +
                                    "长思考被截断时可手动调大（上限 384K）。仅对云端模型生效。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.size(8.dp))
                            // 用不带 key 的 state：用户逐字输入时不被 ui 值变化重建打断
                            val maxTokensText = remember {
                                mutableStateOf(if (ui.cloudMaxTokens > 0) ui.cloudMaxTokens.toString() else "")
                            }
                            OutlinedTextField(
                                value = maxTokensText.value,
                                onValueChange = { raw ->
                                    val digits = raw.filter { it.isDigit() }.take(6)
                                    maxTokensText.value = digits
                                    val n = digits.toIntOrNull() ?: 0
                                    // 空串=自动(0)；否则只在 >=1024 时提交，避免中间态被夹成 1024
                                    if (digits.isEmpty()) vm.onCloudMaxTokensChange(0)
                                    else if (n >= 1024) vm.onCloudMaxTokensChange(n.coerceAtMost(393216))
                                },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("留空=自动；或填 1024~393216") },
                                placeholder = { Text("自动（按思考档位）") },
                                singleLine = true,
                                shape = MaterialTheme.shapes.small
                            )
                            Spacer(Modifier.size(6.dp))
                            // 2×2 网格：之前 4 档挤一行在窄屏把 "64K" 竖排成 6/4/K，
                            // 这是肉眼可见的硬伤。改成两行各两档，Text 锁 maxLines=1。
                            val tokenPresets = listOf("自动" to 0, "64K" to 65536, "128K" to 131072, "384K" to 393216)
                            for (row in 0..1) {
                                androidx.compose.foundation.layout.Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)
                                ) {
                                    for (col in 0..1) {
                                        val (label, value) = tokenPresets[row * 2 + col]
                                        OutlinedButton(
                                            onClick = {
                                                maxTokensText.value = if (value > 0) value.toString() else ""
                                                vm.onCloudMaxTokensChange(value)
                                            },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                                if (row == 0) Spacer(Modifier.size(6.dp))
                            }
                        }
                        CardDivider(startIndent = 56.dp)
                        ListItem(
                            headlineContent = { Text("文档流消息样式") },
                            supportingContent = { Text(
                                "开启后助手回复不带气泡，正文直接铺在背景上（类似 ChatGPT / Claude），长回答更好读。" +
                                "关闭则用户与助手都使用气泡。") },
                            trailingContent = { com.aibox.ui.components.AIBoxSwitch(checked = ui.chatDocStyle, onCheckedChange = vm::onChatDocStyleChange) },
                            leadingContent = { Icon(Icons.AutoMirrored.Outlined.FormatAlignLeft, contentDescription = null, modifier = Modifier.size(24.dp)) },
                            colors = cardListItemColors()
                        )
                        CardDivider(startIndent = 56.dp)
                        ListItem(
                            headlineContent = { Text("回车发送") },
                            supportingContent = { Text(
                                "关闭（默认）：回车换行，发送只走输入框右侧按钮；开启：回车直接发送。"
                            ) },
                            trailingContent = { com.aibox.ui.components.AIBoxSwitch(checked = ui.enterToSend, onCheckedChange = vm::onEnterToSendChange) },
                            leadingContent = { Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(24.dp)) },
                            colors = cardListItemColors()
                        )
                        CardDivider(startIndent = 56.dp)
                        ListItem(
                            headlineContent = { Text("AI 自动写会话标题") },
                            supportingContent = { Text(
                                "仅云端模型：新建会话的第一条消息发出后，用模型按内容生成一句短标题。" +
                                "只在新建时生成一次，失败自动用默认标题，绝不会覆盖你手动改过的标题。"
                            ) },
                            trailingContent = { com.aibox.ui.components.AIBoxSwitch(checked = ui.aiAutoTitle, onCheckedChange = vm::onAiAutoTitleChange) },
                            leadingContent = { Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(24.dp)) },
                            colors = cardListItemColors()
                        )
                        CardDivider(startIndent = 56.dp)
                        ListItem(
                            headlineContent = { Text("节日与个性化问候") },
                            supportingContent = { Text(
                                "根据节假日（春节、端午、中秋等）、周末、最近会话与本地使用统计，" +
                                    "调整主页问候/轻建议和聊天空态建议。统计只保存在本机、不上传；关闭后恢复按时段随机。"
                            ) },
                            trailingContent = { com.aibox.ui.components.AIBoxSwitch(checked = ui.greetingPersonalization, onCheckedChange = vm::onGreetingPersonalizationChange) },
                            leadingContent = { Icon(Icons.Outlined.WbSunny, contentDescription = null, modifier = Modifier.size(24.dp)) },
                            colors = cardListItemColors()
                        )
                    }
                }
                }
            } // end if (subPage == 2) 对话二级页

            if (subPage == 4) {
                item(key = "identity_settings") { IdentitySettingsContent() }
            }
            if (subPage == 5) {
                item(key = "global_memory_settings") { GlobalMemorySettingsContent() }
            }

            // ===== 以下均只在主页显示 =====
            if (subPage == 0) {
            /* ============== 数据与权限（数据入口 + 权限行全部收进同一张卡，不再两张卡断层） ============== */
            item(key = "sec_data_security") {
                SectionHeader(title = "数据与权限")
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = com.aibox.ui.theme.DesignTokens.shapeCard,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                ) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        QuickEntryRow(
                            title = "数据导入与导出",
                            icon = Icons.Outlined.SettingsBackupRestore,
                            onClick = onOpenDataManagement
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "Linux 工作区",
                            subtitle = "终端、上传文件与任务产物",
                            icon = com.aibox.ui.components.AIBoxIcons.Terminal,
                            onClick = onOpenWorkspace
                        )
                        CardDivider(startIndent = 48.dp)
                        QuickEntryRow(
                            title = "重置设置",
                            icon = Icons.Outlined.RestartAlt,
                            onClick = onOpenReset
                        )
                        CardDivider(startIndent = 48.dp)
                        PermissionsRows()
                    }
                }
            }

            item(key = "sec_dev_entry") {
                SectionHeader(title = "系统与开发者")
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = com.aibox.ui.theme.DesignTokens.shapeCard,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                ) {
                    QuickEntryRow(
                        title = "开发者选项",
                        icon = com.aibox.ui.components.AIBoxIcons.Wrench,
                        onClick = { subPage = 3 }
                    )
                }
            }
            } // end if (subPage == 0) 主页其余组

            if (subPage == 3) {
            /* ============== 设备状态（A2 ThermalMonitorCard + 综合状态） ============== */
            item(key = "sec_device") {
                SectionHeader(icon = com.aibox.ui.components.AIBoxIcons.Brain, title = "设备状态")
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = squircleCardShape(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(1.dp, hairlineBrush())
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(
                            "状态刷新频率",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.size(6.dp))
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            val opts = listOf(1000 to "1 秒", 2000 to "2 秒", 5000 to "5 秒")
                            opts.forEachIndexed { i, (ms, label) ->
                                SegmentedButton(
                                    selected = ui.thermalIntervalMs == ms,
                                    onClick = { vm.onThermalIntervalChange(ms) },
                                    shape = SegmentedButtonDefaults.itemShape(i, opts.size)
                                ) { Text(label) }
                            }
                        }
                        Spacer(Modifier.size(6.dp))
                        HelpText("频率越高越实时，但读取 /sys 也更耗电。后台时系统会自动降频。")
                    }
                }
                Spacer(Modifier.size(12.dp))
                com.aibox.ui.thermal.ThermalMonitorCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onOpenThermal
                )
            }

            /* ============== 热管理（普通开关项，非危险区） ==============
             * 按用户要求去掉防回退的红边/警告样式：它只是个调度开关，
             * 且"关"才是发热治理推荐态，用 errorContainer 会误导为"出错/危险"。 */
            item {
                SectionHeader(icon = com.aibox.ui.components.AIBoxIcons.Thermometer, title = "热管理与性能")
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = squircleCardShape(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(1.dp, hairlineBrush())
                ) {
                    Column(Modifier.padding(8.dp)) {
                        ListItem(
                            leadingContent = {
                                Icon(
                                    Icons.Outlined.Bolt,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(24.dp)
                                )
                            },
                            headlineContent = {
                                Text(
                                    "防回退（Anti-Rollback）",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            },
                            supportingContent = {
                                Text(
                                    "开：频率不降档，性能优先但更热 · 关：热感知软降频（推荐，利于发热治理）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2
                                )
                            },
                            trailingContent = {
                                com.aibox.ui.components.AIBoxSwitch(
                                    checked = cfg.antiRollback,
                                    onCheckedChange = { vm.update(cfg.copy(antiRollback = it)) }
                                )
                            },
                            colors = cardListItemColors()
                        )
                    }
                }
            }

            /* ============== 实验功能（开发者组·弱化） ============== */
                item {
                    SectionHeader(icon = Icons.Outlined.Casino, title = "实验功能", muted = true)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = squircleCardShape(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(1.dp, hairlineBrush())
                    ) {
                        Column(Modifier.padding(vertical = 6.dp)) {
                        SwitchRow(
                            title = "Beta：aibox:choices 选项卡片",
                            subtitle = "让模型把 2–4 个选项渲染成按钮。离线小模型容易滥用，出现满屏 A/B/C，默认关闭",
                            checked = ui.choicesBeta,
                            onCheckedChange = vm::onChoicesBetaChange
                        )
                        CardDivider()
                        SwitchRow(
                            title = "Beta：直观表达",
                            subtitle = "引导模型用思维导图、步骤/对比卡、可点释义词和进度条，让回答更直观。离线小模型可能滥用，默认关闭",
                            checked = ui.richAnswer,
                            onCheckedChange = vm::onRichAnswerChange
                        )
                        }
                    }
                }

                /* ============== HTML 即时预览（开发者组·弱化） ============== */
                item {
                    SectionHeader(icon = Icons.AutoMirrored.Outlined.FormatAlignLeft, title = "HTML 预览", muted = true)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = squircleCardShape(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(1.dp, hairlineBrush())
                    ) {
                        SwitchRow(
                            title = "html 代码块即时预览",
                            subtitle = "在 ```html 围栏下方直接渲染预览。WebView 已禁用脚本与外链，默认关闭",
                            checked = ui.htmlPreview,
                            onCheckedChange = vm::onHtmlPreviewChange
                        )
                    }
                }

                /* ============== 诊断（开发者组·弱化） ============== */
                item {
                    SectionHeader(icon = Icons.Outlined.MonitorHeart, title = "诊断", muted = true)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = squircleCardShape(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(1.dp, hairlineBrush())
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            DiagnosticRow("SoC", ui.socName.ifBlank { "未知" })
                            DiagnosticRow("大核数", ui.bigCores.toString())
                            DiagnosticRow("原生库", ui.nativeVersion.ifBlank { "未加载" })
                            DiagnosticRow(
                                "后端可用",
                                buildString {
                                    append("Vulkan ")
                                    append(if (ui.vulkanAvailable) "支持" else "不支持")
                                    append(" · NPU ")
                                    append(if (ui.npuAvailable) "支持" else "不支持")
                                    append(" · OpenCL ")
                                    append(if (ui.openclAvailable) "支持" else "不支持")
                                }
                            )
                            HorizontalDivider()
                            DiagnosticRow("当前模型", ui.runtimeModel.ifBlank { "未加载" })
                            DiagnosticRow("生效后端", ui.runtimeBackend.ifBlank { "--" })
                            DiagnosticRow(
                                "KV 请求 → 实际",
                                "${ui.requestedKv} → ${ui.effectiveKv}" +
                                    if (ui.requestedKv != ui.effectiveKv &&
                                        ui.effectiveKv != "unknown"
                                    ) "（已降级）" else ""
                            )
                            DiagnosticRow("FlashAttention", if (ui.effectiveFlashAttn) "开" else "关")
                            DiagnosticRow("实际线程", if (ui.effectiveThreads > 0) ui.effectiveThreads.toString() else "--")
                            DiagnosticRow("上下文", if (ui.runtimeContextMax > 0) ui.runtimeContextMax.toString() else "--")
                            if (ui.requestedKv != ui.effectiveKv && ui.effectiveKv != "unknown") {
                                Text(
                                    "KV 量化请求 ${ui.requestedKv}，实际生效 ${ui.effectiveKv}：KV 量化需要 FlashAttention；" +
                                        "当前模型或后端未启用 FA，K 与 V 整体降级为 f16 以保证能加载。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!ui.npuAvailable) {
                                DiagnosticRow(
                                    "NPU 说明",
                                    "当前安装包未包含 ggml-hexagon 后端（普通 CI 包）。NPU 版需要在装有 Hexagon SDK 的自托管 runner 上构建。"
                                )
                            }
                            if (ui.lastNativeError.isNotBlank()) {
                                Text(
                                    "最近一次原生错误",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    ui.lastNativeError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            OutlinedButton(onClick = { vm.refreshDiagnostics() }) {
                                Text("刷新诊断信息")
                            }
                        }
                    }
                }

                /* ============== 调试（开发者组·弱化） ============== */
                item {
                    SectionHeader(icon = Icons.Outlined.BugReport, title = "调试", muted = true)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = squircleCardShape(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(1.dp, hairlineBrush())
                    ) {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            ListItem(
                                leadingContent = {
                                    Icon(
                                        Icons.Outlined.Info,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                },
                                headlineContent = { Text("纯净聊天") },
                                supportingContent = {
                                    Text(
                                        "不注入 system 提示 / 工具 / choices / 角色设定，" +
                                            "用于对比判断复读与幻觉来源"
                                    )
                                },
                                trailingContent = {
                                    Icon(
                                        androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                modifier = Modifier.clickable { onOpenDebugChat() },
                                colors = cardListItemColors()
                            )
                            CardDivider()
                            ListItem(
                                leadingContent = {
                                    Icon(
                                        Icons.AutoMirrored.Outlined.FormatAlignLeft,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                },
                                headlineContent = { Text("运行日志") },
                                supportingContent = {
                                    Text("实时查看推理 / 工具 / 插件 / 模块日志，可按级别与 tag 过滤、复制")
                                },
                                trailingContent = {
                                    Icon(
                                        androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                modifier = Modifier.clickable { onOpenLogs() },
                                colors = cardListItemColors()
                            )
                        }
                    }
                }

                /* ============== 日志（开发者组·弱化） ============== */
                item {
                    SectionHeader(icon = Icons.Outlined.Edit, title = "日志", muted = true)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = squircleCardShape(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(1.dp, hairlineBrush())
                    ) {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            SwitchRow(
                                title = "启用文件日志",
                                subtitle = "写入外部存储，便于排查问题",
                                checked = ui.loggingEnabled,
                                onCheckedChange = vm::onLoggingEnabledChange
                            )
                            CardDivider()
                            ListItem(
                                leadingContent = {
                                    Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(22.dp))
                                },
                                headlineContent = { Text("日志路径", style = MaterialTheme.typography.bodyMedium) },
                                supportingContent = {
                                    Text(
                                        ui.logFilePath ?: "(未初始化)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                colors = cardListItemColors()
                            )
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        val path = ui.logFilePath
                                        if (path.isNullOrBlank()) {
                                            Toast.makeText(context, "日志路径尚未初始化", Toast.LENGTH_SHORT).show()
                                        } else {
                                            clipboard.setText(AnnotatedString(path))
                                            Toast.makeText(context, "已复制日志路径", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                ) {
                                    Text("复制日志路径")
                                }
                                OutlinedButton(
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        vm.clearLog()
                                        Toast.makeText(context, "已清除日志", Toast.LENGTH_SHORT).show()
                                    },
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error
                                    )
                                ) {
                                    Text("清除日志")
                                }
                            }
                        }
                    }
                }

            }
            if (subPage == 0) {
            item(key = "sec_text_select_menu") {
                SectionHeader(icon = com.aibox.ui.components.AIBoxIcons.Sliders, title = "文本选择菜单")
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = com.aibox.ui.theme.DesignTokens.shapeCard,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                ) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        ListItem(
                            headlineContent = { Text("通过 AIBox 提问", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium) },
                            supportingContent = { Text("选中文字时出现（含系统文本选择菜单与消息「选取文字」工具条）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                            trailingContent = { com.aibox.ui.components.AIBoxSwitch(checked = ui.textSelectAsk, onCheckedChange = vm::onTextSelectAskChange) },
                            colors = cardListItemColors()
                        )
                        CardDivider(startIndent = 20.dp)
                        ListItem(
                            headlineContent = { Text("通过 AIBox 翻译", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium) },
                            supportingContent = { Text("选中文字后一键跳转翻译页并自动翻译；关闭后系统选词菜单不再显示", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                            trailingContent = { com.aibox.ui.components.AIBoxSwitch(checked = ui.textSelectTranslate, onCheckedChange = vm::onTextSelectTranslateChange) },
                            colors = cardListItemColors()
                        )
                    }
                }
            }

            /* ============== 关于（只放干净版本/平台信息；超长编译参数归开发者·诊断页） ============== */
            item(key = "sec_about") {
                SectionHeader(icon = Icons.Outlined.Info, title = "关于")
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = com.aibox.ui.theme.DesignTokens.shapeCard,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                ) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        ListItem(
                            leadingContent = {
                                Icon(
                                    Icons.Outlined.RocketLaunch,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            headlineContent = { Text("AIBox", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium) },
                            supportingContent = {
                                Text(
                                    "Kotlin + Compose + llama.cpp",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            trailingContent = {
                                Text(
                                    com.aibox.BuildConfig.VERSION_NAME,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            },
                            colors = cardListItemColors()
                        )
                        CardDivider(startIndent = 48.dp)
                        ListItem(
                            leadingContent = {
                                Icon(
                                    Icons.Outlined.Memory,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            headlineContent = {
                                Text(
                                    ui.socName.ifBlank { "处理器平台" },
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            },
                            supportingContent = {
                                Text(
                                    "SoC 平台 · 大核 ${ui.bigCores} 核",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            colors = cardListItemColors()
                        )
                        CardDivider(startIndent = 48.dp)
                        ListItem(
                            modifier = Modifier.clickable { vm.replayOnboarding() },
                            leadingContent = {
                                Icon(
                                    com.aibox.ui.components.AIBoxIcons.Sparkle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            headlineContent = {
                                Text(
                                    "重新体验欢迎页",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium
                                )
                            },
                            supportingContent = {
                                Text(
                                    "重新查看新手引导：推荐模型、外观与圆角、云端与工具配置",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            trailingContent = {
                                Icon(
                                    com.aibox.ui.components.AIBoxIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            colors = cardListItemColors()
                        )
                    }
                }
            }

            // 底部版本信息：便于确认装的是哪一版（覆盖安装失败时最先看这里）
            item {
                Text(
                    "AIBox ${com.aibox.BuildConfig.VERSION_NAME} (${com.aibox.BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                )
            }

            // 底部留白
            item { Spacer(Modifier.size(16.dp)) }
            } // end if (subPage == 0) 关于与版本信息
        }
    }
}

/** 设置页顶部快捷入口行。icon 可选：MD3 建议入口行带语义 leading icon，便于扫读。 */
@Composable
private fun QuickEntryRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    icon: ImageVector? = null,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle != null) 58.dp else 52.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current
            ) { onClick() }
            .padding(horizontal = 16.dp, vertical = if (subtitle != null) 12.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.88f)
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontFamily = FontFamily.SansSerif,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
        }
        if (!value.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                value,
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                textAlign = TextAlign.End
            )
        }
        Spacer(Modifier.width(4.dp))
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)
        )
    }
}

/**
 * 卡片内统一样式分割线：默认左右内缩 16dp；带 24dp 前置图标的 ListItem 行传 [startIndent] = 56.dp，
 * 让分割线对齐文字左缘而不穿过图标。
 */
@Composable
private fun CardDivider(startIndent: androidx.compose.ui.unit.Dp = 16.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startIndent, end = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
    )
}

@Composable
private fun HomeBackgroundSettingRow() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val repo = remember { com.aibox.AIBoxApp.instance.container.settingsRepository }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val bgPath by repo.homeBackgroundPath.collectAsStateWithLifecycle(initialValue = "")
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val ok = runCatching {
                    val dir = java.io.File(context.filesDir, "home_wallpapers").apply { mkdirs() }
                    val dest = java.io.File(dir, "wall_${System.currentTimeMillis()}.img")
                    val tmp = java.io.File(dir, "wall_tmp.img")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output, 256 * 1024) }
                    } ?: return@runCatching false
                    if (tmp.length() == 0L) { tmp.delete(); return@runCatching false }
                    tmp.renameTo(dest)
                    val old: String? = repo.homeBackgroundPath.first()
                    repo.setHomeBackgroundPath(dest.absolutePath)
                    if (!old.isNullOrBlank() && old != dest.absolutePath && old.contains("home_wallpapers")) {
                        runCatching { java.io.File(old).delete() }
                    }
                    true
                }.getOrDefault(false)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        if (ok) "主页背景图已更新" else "背景图导入失败，请换一张图片重试",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("主页背景图", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    if (bgPath.isBlank()) "默认：主题自适应纸感纹理与暖光" else "自定义：已启用图片壁纸（带纸色柔纱）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.aibox.ui.components.AIBoxButton(
                text = "选择图片", onClick = { launcher.launch(arrayOf("image/*")) },
                compact = true, style = com.aibox.ui.components.AIBoxButtonStyle.TONAL
            )
            if (bgPath.isNotBlank()) {
                com.aibox.ui.components.AIBoxButton(
                    text = "恢复默认", onClick = {
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            val old = bgPath
                            repo.setHomeBackgroundPath("")
                            if (old.contains("home_wallpapers")) runCatching { java.io.File(old).delete() }
                        }
                    },
                    compact = true, style = com.aibox.ui.components.AIBoxButtonStyle.GHOST
                )
            }
        }
    }
}

/* ---------------- Section Header ---------------- */

@Composable
private fun SectionHeader(icon: ImageVector? = null, title: String, muted: Boolean = false) {
    // 参考成熟浅色设置面板：无图标、无赤陶竖条，浅灰黑体小字标题，拉开分组层级而不抢视线。
    Text(
        text = title,
        fontFamily = com.aibox.ui.theme.NotoSerifScFamily,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (muted) 0.8f else 1f),
        modifier = Modifier.padding(start = 6.dp, top = 2.dp, bottom = 8.dp)
    )
}

@Composable
private fun HelpText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 诊断区的一行：左侧标签 + 右侧值（值可能很长，允许换行）。 */
@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1.6f)
        )
    }
}

/* ---------------- Backend Selector ---------------- */

@Composable
private fun BackendSelector(
    selected: BackendType,
    onSelect: (BackendType) -> Unit,
    ui: SettingsViewModel.UiState
) {
    val opts = BackendType.entries.map { b ->
        val enabled = when (b) {
            BackendType.CPU -> true
            BackendType.VULKAN -> ui.vulkanAvailable
            BackendType.NPU -> ui.npuAvailable
            BackendType.OPENCL -> ui.openclAvailable
            BackendType.QNN -> ui.qnnAvailable
        }
        Triple(b, enabled, b.displayNameZh)
    }
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            "推理后端",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        androidx.compose.foundation.layout.Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            opts.forEach { (b, enabled, label) ->
                FilterChip(
                    selected = selected == b,
                    onClick = { if (enabled) onSelect(b) },
                    enabled = enabled,
                    label = { Text(label + if (!enabled) " · N/A" else "") }
                )
            }
        }
        if (selected == BackendType.QNN) {
            Text(
                "QNN (HTP AOT) 需在「模型」页顶部 QNN 面板准备运行时与已导入的 .bin 模型包",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.SansSerif
            )
        }
    }
}

/* ---------------- KV Quant Selector ---------------- */

@Composable
private fun KvQuantSelector(selected: String, onSelect: (String) -> Unit) {
    val opts = listOf(
        "f16" to "F16",
        "q8_0" to "Q8_0",
        "q4_0" to "Q4_0"
    )
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        opts.forEachIndexed { i, (id, label) ->
            SegmentedButton(
                selected = selected == id,
                onClick = { onSelect(id) },
                shape = SegmentedButtonDefaults.itemShape(i, opts.size)
            ) { Text(label) }
        }
    }
}

/* ---------------- 运行时权限 ---------------- */

/** 从 #RRGGBB 提取色相（0..360）；解析失败返回 -1。 */
private fun hueOfHex(spec: String): Float {
    if (spec.isBlank() || spec.equals("dynamic", true)) return -1f
    return try {
        val c = android.graphics.Color.parseColor(spec)
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(c, hsv)
        hsv[0]
    } catch (_: Exception) { -1f }
}

/** 固定饱和度/明度，按色相生成一个适合做主题种子的 #RRGGBB。 */
private fun hsvToHex(hue: Float): String {
    val c = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.62f, 0.62f))
    return String.format("#%06X", 0xFFFFFF and c)
}

/**
 * 推理框架状态卡片：LiteRT / ONNX / MNN 是否安装、是否已绑定。
 *
 * 只展示“确实装了”的包；没装的框架不占位，避免设置页堆一排红字。
 */
@Composable
private fun FrameworkStatusCard(
    diagnostics: List<com.aibox.infra.plugin.PluginDiagnostic>
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = squircleCardShape(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    border = BorderStroke(1.dp, hairlineBrush())
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (diagnostics.isEmpty()) {
                Text(
                    "未检测到 LiteRT / ONNX / MNN 插件。安装模块 APK 后会自动发现并绑定。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                diagnostics.forEach { d ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                frameworkDisplayName(d.packageName),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                d.packageName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!d.active) {
                                Text(
                                    d.reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        Text(
                            if (d.active) "已启用" else "未启用",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (d.active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

private fun frameworkDisplayName(packageName: String): String = when {
    packageName.contains("litert", ignoreCase = true) -> "LiteRT-LM"
    packageName.contains("onnx", ignoreCase = true) -> "ONNX Runtime"
    packageName.contains("mnn", ignoreCase = true) -> "MNN"
    else -> packageName
}
