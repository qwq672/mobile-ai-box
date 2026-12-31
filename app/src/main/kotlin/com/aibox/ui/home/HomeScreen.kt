package com.aibox.ui.home

import com.aibox.ui.ds.DsTopBar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aibox.AIBoxApp
import com.aibox.data.model.ModelInfo
import com.aibox.domain.shortcut.Shortcut
import com.aibox.domain.shortcut.ShortcutTargetType
import com.aibox.ui.components.unified.UnifiedCard
import com.aibox.ui.components.unified.UnifiedCardTone
import com.aibox.ui.shortcut.ShortcutRow
import com.aibox.ui.thermal.ThermalMonitorCard
import com.aibox.ui.theme.Colors
import com.aibox.ui.ds.DsGroupCard
import com.aibox.ui.ds.DsSignalDot
import com.aibox.ui.ds.SignalKind
import com.aibox.ui.ds.dsProgressiveGlass
import com.aibox.ui.theme.DesignTokens
import com.aibox.ui.theme.FeatureTarget
import com.aibox.ui.theme.TipAction
import com.aibox.ui.theme.Type
import com.aibox.ui.theme.rememberGreetingPlan
import com.aibox.ui.theme.GLASS_OFF
import com.aibox.ui.theme.LocalGlassMode
import com.aibox.ui.theme.edgeHighlight
import com.aibox.ui.theme.glassSource
import com.aibox.ui.theme.glassSurface
import com.aibox.ui.theme.hairlineBrush
import com.aibox.ui.theme.rememberAIBoxHazeState
import com.aibox.ui.theme.squircleTileShape
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 主页 Screen（E 主页 Hybrid 设计）。
 *
 * 布局：TopAppBar（汉堡 + "AIBox" + 搜索 + 设置）+ LazyColumn 三大区块 + 末尾 ThermalMonitorCard。
 *
 * 区块顺序：
 * 1. **快捷方式**：[ShortcutRow] 横滑卡片列表 + "添加"卡片。
 * 2. **功能**：8 个 [FunctionTile] 两列网格（聊天 / 生图 / ASR / TTS / 翻译 / 基准 / 模块 / 设置）。
 * 3. **最近模型**：最多 5 个 [ModelListTile]。
 * 4. **散热监控**：复用 [ThermalMonitorCard]（来自 A2）。
 *
 * 性能：整页用 [LazyColumn]；内部嵌套滚动（[ShortcutRow] 的 LazyRow + 功能区两列）。
 *
 * 导航回调：
 * - [onOpenChat]：进入聊天页；shortcut 非空时预填配置（暂未集成，预留参数）。
 * - [onOpenImageGen]：进入图像生成页（占位）。
 * - [onOpenASR] / [onOpenTTS] / [onOpenTranslate] / [onOpenBenchmark]：占位回调。
 * - [onOpenModuleManager]：进入模块管理（当前跳到 Settings + 后续）。
 * - [onOpenSettings]：进入设置。
 * - [onOpenSearch]：进入统一搜索。
 * - [onOpenShortcutEditor]：进入快捷方式编辑器；参数为 null 表示新建，非 null 表示编辑指定 id。
 * - [onOpenModelDetail]：进入模型详情（当前跳到 Models 页加载该模型）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenChat: (Shortcut?) -> Unit,
    onOpenRoleplay: () -> Unit,
    onOpenImageGen: (Shortcut?) -> Unit,
    onOpenASR: () -> Unit,
    onOpenTTS: () -> Unit,
    onOpenTranslate: () -> Unit,
    onOpenBenchmark: () -> Unit,
    onOpenModuleManager: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenShortcutEditor: (String?) -> Unit,
    onOpenModelDetail: (ModelInfo) -> Unit,
    // P4-C：顶部「当前模型」胶囊入口，点击直达模型管理页
    onOpenModels: () -> Unit = {},
    // 主页可点击轻建议：带 prompt 进聊天 / 直接打开历史会话
    onOpenChatWithPrompt: (String) -> Unit = {},
    onOpenSession: (Long) -> Unit = {},
    vm: HomeViewModel = viewModel(
        factory = HomeViewModelFactory(
            shortcutRepository = AIBoxApp.instance.container.shortcutRepository,
            modelRepository = AIBoxApp.instance.container.modelRepository,
            benchmarkStorage = AIBoxApp.instance.container.benchmarkSystem.storage,
            pluginManager = AIBoxApp.instance.container.pluginManager
        )
    )
) {
    val shortcuts by vm.shortcuts.collectAsStateWithLifecycle()
    val recentModels by vm.recentModels.collectAsStateWithLifecycle()

    val drawerState = com.aibox.ui.nav.LocalDrawerState.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val listState = rememberLazyListState()

    // P4-C：当前激活模型名。云端启用时优先显示云端模型名，否则取最近加载的本地模型名。
    val container = AIBoxApp.instance.container
    val currentModelLabel by produceState(initialValue = "选择模型") {
        val cloud = runCatching { container.settingsRepository.cloudConfig.first() }.getOrNull()
        val label = when {
            cloud?.enabled == true && cloud.model.isNotBlank() -> cloud.model
            else -> {
                val id = runCatching { container.settingsRepository.lastModelId.first() }.getOrDefault(-1L)
                val local = if (id > 0) runCatching { container.modelRepository.getById(id) }.getOrNull() else null
                local?.name ?: "选择模型"
            }
        }
        value = label
    }

    // 动态问候与可点击轻建议：节日 / 周末 / 最近会话 / 本地使用情况
    val greetingPlan = rememberGreetingPlan(hasModel = currentModelLabel != "选择模型")

    val hazeState = rememberAIBoxHazeState()
    val glassMode = LocalGlassMode.current
    val hazeEnabled = glassMode != GLASS_OFF

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            DsTopBar(
                modifier = Modifier.dsProgressiveGlass(
                    state = hazeState,
                    fallbackColor = MaterialTheme.colorScheme.background,
                    mode = glassMode,
                    isTop = true
                ),
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    scrolledContainerColor = androidx.compose.ui.graphics.Color.Transparent
                ),
                navigationIcon = {
                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                        Icon(Icons.Outlined.Menu, contentDescription = "菜单")
                    }
                },
                title = {
                    Row(
                        modifier = Modifier.clickable(onClick = onOpenModels),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                "AIBox",
                                style = Type.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                currentModelLabel,
                                style = Type.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSearch) {
                        Icon(Icons.Outlined.Search, contentDescription = "搜索")
                    }
                }
            )
        }
    ) { inner ->
        // 单一模糊源修复（Haze 1.1.1 的 HazeState 只有一个共享 contentLayer）：
        // 壁纸 + LazyColumn 放在同一个 glassSource 容器里只录制一次；顶栏在 Scaffold topBar 槽位，
        // 不挂 glassSource、不会被录进模糊源。LazyColumn 用 contentPadding 而非 Modifier.padding(inner)，
        // 初始位置不变，上滑时问候与卡片会真正滑入顶栏玻璃下方被柔和模糊。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .glassSource(hazeState, hazeEnabled)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .homeBackdrop()
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = listState,
                // 全局左右 20dp 基准：分区标题、快捷卡片、功能宫格左缘严格对齐
                contentPadding = PaddingValues(
                    start = DesignTokens.spacing20,
                    end = DesignTokens.spacing20,
                    top = inner.calculateTopPadding() + DesignTokens.spacing12,
                    bottom = inner.calculateBottomPadding() + DesignTokens.spacing24
                ),
                // 分区间距 24dp 统一，标题与卡片的 8~12dp 间距收进各区块内部，杜绝标题与卡片脱节
                verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing24)
            ) {
                item(key = "greeting") {
                    GreetingHeader(
                        plan = greetingPlan,
                        onTipClick = { tip ->
                            when (val action = tip.action) {
                                is TipAction.ChatPrompt -> onOpenChatWithPrompt(action.prompt)
                                is TipAction.RecentSession -> onOpenSession(action.sessionId)
                                is TipAction.Feature -> when (action.target) {
                                    FeatureTarget.ROLEPLAY -> onOpenRoleplay()
                                    FeatureTarget.IMAGE_GEN -> onOpenImageGen(null)
                                    FeatureTarget.ASR -> onOpenASR()
                                    FeatureTarget.TTS -> onOpenTTS()
                                    FeatureTarget.TRANSLATE -> onOpenTranslate()
                                    FeatureTarget.BENCHMARK -> onOpenBenchmark()
                                    FeatureTarget.MODULES -> onOpenModuleManager()
                                    FeatureTarget.MODELS -> onOpenModels()
                                }
                            }
                        },
                        modifier = Modifier.padding(top = DesignTokens.spacing12, bottom = DesignTokens.spacing4)
                    )
                }

                item(key = "engine_plate") {
                    EnginePlateCard(
                        modelLabel = currentModelLabel,
                        fallbackModel = recentModels.firstOrNull(),
                        onClick = onOpenModels
                    )
                }

                item(key = "section_shortcuts") {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)) {
                        SectionHeader(title = "快捷方式")
                        if (shortcuts.isEmpty()) {
                            EmptyShortcutsHint(onAdd = { onOpenShortcutEditor(null) })
                        } else {
                            ShortcutRow(
                                shortcuts = shortcuts,
                                onShortcutClick = { shortcut ->
                                    vm.touchShortcutUsage(shortcut.id)
                                    dispatchShortcutClick(
                                        shortcut = shortcut,
                                        onOpenChat = onOpenChat,
                                        onOpenImageGen = onOpenImageGen,
                                        onOpenASR = onOpenASR,
                                        onOpenTTS = onOpenTTS,
                                        onOpenTranslate = onOpenTranslate,
                                        onOpenBenchmark = onOpenBenchmark,
                                        onOpenModuleManager = onOpenModuleManager
                                    )
                                },
                                onAddShortcutClick = { onOpenShortcutEditor(null) },
                                onLongPress = { shortcut -> onOpenShortcutEditor(shortcut.id) }
                            )
                        }
                    }
                }

                val functionTiles = buildList {
                    add(FunctionTileData("聊天", Icons.Outlined.Chat) { onOpenChat(null) })
                    add(FunctionTileData("角色", Icons.Outlined.SmartToy, onOpenRoleplay))
                    add(FunctionTileData("生图", Icons.Outlined.Image) { onOpenImageGen(null) })
                    add(FunctionTileData("识别", Icons.Outlined.Mic, onOpenASR))
                    add(FunctionTileData("合成", Icons.Outlined.VolumeUp, onOpenTTS))
                    add(FunctionTileData("翻译", Icons.Outlined.Language, onOpenTranslate))
                    add(FunctionTileData("基准", Icons.Outlined.Speed, onOpenBenchmark))
                    add(FunctionTileData("模块", Icons.Outlined.Extension, onOpenModuleManager))
                }
                item(key = "section_functions") {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)) {
                        SectionHeader(title = "功能")
                        functionTiles.chunked(4).forEach { group ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)
                            ) {
                                group.forEach { tile ->
                                    FunctionChip(
                                        title = tile.title,
                                        icon = tile.icon,
                                        onClick = tile.onClick,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                repeat(4 - group.size) { Spacer(modifier = Modifier.weight(1f)) }
                            }
                        }
                    }
                }

                item(key = "section_recent_models") {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)) {
                        SectionHeader(title = "最近模型")
                        if (recentModels.isEmpty()) {
                            EmptyModelsHint()
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)) {
                                recentModels.take(5).forEach { model ->
                                    ModelListTile(
                                        model = model,
                                        onClick = { onOpenModelDetail(model) }
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "section_thermal") {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)) {
                        SectionHeader(title = "设备状态")
                        ThermalMonitorCard()
                    }
                }
            }
        }
    }
}

/* ============================================================
 * 分区标题（与 UnifiedSection 视觉一致，但用 fillMaxWidth 让它在 LazyColumn 中独立成 item）
 * ============================================================ */

@Composable
private fun SectionHeader(title: String) {
    // 与 DsFormSection 分组标签统一：去掉赤陶竖条与粗字，改浅灰黑体小字
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp)
    )
}

/* ============================================================
 * 空状态提示
 * ============================================================ */

@Composable
private fun EmptyShortcutsHint(onAdd: () -> Unit) {
    UnifiedCard(
        modifier = Modifier.fillMaxWidth(),
        tone = UnifiedCardTone.SURFACE_LOW,
        onClick = onAdd
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)
        ) {
            Text("✨", style = Type.headingMedium)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "还没有快捷方式",
                    style = Type.titleSmall,
                    color = Colors.onSurface,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "把常用配置存为快捷方式，一键进入预设场景",
                    style = Type.bodySmall,
                    color = Colors.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun EmptyModelsHint() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.spacing8),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "暂无已下载模型",
                style = Type.bodyMedium,
                color = Colors.onSurfaceVariant
            )
            Text(
                "前往「设置 → 模型」下载或导入",
                style = Type.labelSmall,
                color = Colors.onSurfaceVariant
            )
        }
    }
}

/* ============================================================
 * 快捷方式点击分发：按 targetType 路由到对应功能页
 * ============================================================ */

private fun dispatchShortcutClick(
    shortcut: Shortcut,
    onOpenChat: (Shortcut?) -> Unit,
    onOpenImageGen: (Shortcut?) -> Unit,
    onOpenASR: () -> Unit,
    onOpenTTS: () -> Unit,
    onOpenTranslate: () -> Unit,
    onOpenBenchmark: () -> Unit,
    onOpenModuleManager: () -> Unit
) {
    when (shortcut.targetType) {
        ShortcutTargetType.CHAT -> onOpenChat(shortcut)
        ShortcutTargetType.IMAGE_GEN -> onOpenImageGen(shortcut)
        ShortcutTargetType.ASR -> onOpenASR()
        ShortcutTargetType.TTS -> onOpenTTS()
        ShortcutTargetType.TRANSLATE -> {
            com.aibox.ui.translate.TranslatePresetBridge.set(shortcut.presetConfig.sourceLanguage, shortcut.presetConfig.targetLanguage)
            onOpenTranslate()
        }
        ShortcutTargetType.BENCHMARK -> onOpenBenchmark()
        ShortcutTargetType.PLUGIN_PAGE -> {
            // 模块管理页入口（2026-11-25：从"添加到主页"创建的快捷方式点此进入）
            onOpenModuleManager()
        }
    }
}

/**
 * 功能区 tile 数据（用于在 LazyColumn 中分组成两列行）。
 */
private data class FunctionTileData(
    val title: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val onClick: () -> Unit
)

/**
 * P6 功能入口 chip：概念稿 note 03 的"带图标轻 chip"。
 * 线性图标 + 无底（不用 primaryContainer 实心方块），标题一行；整体比旧的两列大卡轻一档，
 * 4 列并排、3 行收纳 9 个入口，首页不再头重脚轻。图标全线性、同粗细（note 05）。
 */
@Composable
private fun FunctionChip(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tileShape = squircleTileShape()
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    // 浅色主题用纯白卡片面（surfaceContainerLowest）与暖色壁纸拉开明度差；深色用低阶容器色保持柔和层次
    val chipBackground = if (isDark) Colors.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainerLowest
    Column(
        modifier = modifier
            .clip(tileShape)
            .background(chipBackground)
            .border(1.dp, hairlineBrush(), tileShape)
            .edgeHighlight(tileShape, alpha = 0.06f)
            .clickable(onClick = onClick)
            .padding(vertical = DesignTokens.spacing12, horizontal = DesignTokens.spacing4),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Colors.onSurface,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = title,
            style = Type.labelMedium,
            color = Colors.onSurface,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}




/** 引擎铭牌：真实模型名 / 量化 / 后端 + 实时解码速度（无假数据）。 */
@Composable
private fun EnginePlateCard(
    modelLabel: String,
    fallbackModel: ModelInfo?,
    onClick: () -> Unit
) {
    val container = AIBoxApp.instance.container
    val stats by container.inferenceEngine.stats.collectAsStateWithLifecycle()
    // 严格按名称匹配：云端模型（如 deepseek-flash）不应借用本地模型的量化/参数量读数
    val matched = fallbackModel?.takeIf { it.name == modelLabel }
    val running = stats.tokensPerSecond > 0.05f
    DsGroupCard(modifier = Modifier.clickable(onClick = onClick)) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                DsSignalDot(kind = if (running) SignalKind.Busy else SignalKind.Ready)
                Spacer(Modifier.width(8.dp))
                Text(
                    "ENGINE · ${stats.backend.displayNameZh}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    matched?.quant?.uppercase() ?: "MODEL",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                modelLabel,
                style = MaterialTheme.typography.titleLarge,
                color = Colors.onSurface,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            Row(Modifier.fillMaxWidth()) {
                val cols = listOf(
                    "参数" to (matched?.params ?: "—"),
                    // 量化列只放短格式（W8A16），完整 QNN-W8A16 已经在右上徽章；
                    // 否则连字符折行会把 "6" 掉到第二行，看起来像 "QNN-W8A1 待机"。
                    "量化" to (matched?.quant?.uppercase()?.removePrefix("QNN-") ?: "—"),
                    "解码" to (if (running) "%.1f t/s".format(stats.tokensPerSecond) else "待机")
                )
                cols.forEach { (k, v) ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(k, style = MaterialTheme.typography.labelSmall, color = Colors.onSurfaceVariant)
                        Text(
                            v,
                            style = MaterialTheme.typography.titleSmall,
                            color = Colors.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
