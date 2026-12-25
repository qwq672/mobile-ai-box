package com.aibox.ui.home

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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.aibox.ui.theme.DesignTokens
import com.aibox.ui.theme.Type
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

    val hazeState = rememberAIBoxHazeState()
    val glassMode = LocalGlassMode.current
    val hazeEnabled = glassMode != GLASS_OFF

    Box(Modifier.fillMaxSize()) {
        // 背景与滚动内容分别是模糊源；玻璃顶栏在它们之上，不会模糊到自身
        Box(
            Modifier
                .fillMaxSize()
                .homeBackdrop()
                .glassSource(hazeState, hazeEnabled)
        )
        Scaffold(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            topBar = {
            TopAppBar(
                modifier = Modifier.glassSurface(
                    state = hazeState,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(0.dp),
                    fallbackColor = Colors.surfaceContainerLow,
                    mode = glassMode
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
                    // P4-C：标题区展示当前模型胶囊，点击直达模型管理页（云端/本地并列，不区分降级态）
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
                                maxLines = 1
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSearch) {
                        Icon(Icons.Outlined.Search, contentDescription = "搜索")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = "设置")
                    }
                }
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .glassSource(hazeState, hazeEnabled),
            state = listState,
            // P6：全局左右 20dp 基准，整页对齐到同一条竖线（概念稿 note 15）
            contentPadding = PaddingValues(
                horizontal = DesignTokens.spacing20,
                vertical = DesignTokens.spacing12
            ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing20)
        ) {
            // ============== 0. 背景图上的左对齐问候（无卡片外框） ==============
            item(key = "greeting") {
                GreetingHeader(Modifier.padding(top = DesignTokens.spacing24, bottom = DesignTokens.spacing8))
            }

            // ============== 1. 快捷方式区（实时状态条已并入底部设备状态卡，去重） ==============
            item(key = "section_shortcuts_header") {
                SectionHeader(title = "快捷方式")
            }
            item(key = "shortcuts_row") {
                if (shortcuts.isEmpty()) {
                    EmptyShortcutsHint(onAdd = { onOpenShortcutEditor(null) })
                } else {
                    ShortcutRow(
                        shortcuts = shortcuts,
                        onShortcutClick = { shortcut ->
                            // 点击：标记使用 + 按 targetType 分发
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
                        onLongPress = { shortcut ->
                            // 长按：进入编辑器
                            onOpenShortcutEditor(shortcut.id)
                        }
                    )
                }
            }

            // ============== 3. 功能入口（紧凑 4 列图标网格：概念稿 note 01 减法 / note 03 轻 chip） ==============
            item(key = "section_functions_header") {
                SectionHeader(title = "功能")
            }
            // P6：从"两列带副标题大卡（9 项=5 行，头重脚轻）"改成"4 列线性图标小入口（3 行）"。
            // 功能项一个不删——抽屉只有 5 项，角色/生图/翻译/基准/模块/ASR/TTS 仍依赖这里。
            val functionTiles = buildList {
                add(FunctionTileData("聊天", Icons.Outlined.Chat) { onOpenChat(null) })
                add(FunctionTileData("角色", Icons.Outlined.SmartToy, onOpenRoleplay))
                add(FunctionTileData("生图", Icons.Outlined.Image) { onOpenImageGen(null) })
                add(FunctionTileData("识别", Icons.Outlined.Mic, onOpenASR))
                add(FunctionTileData("合成", Icons.Outlined.VolumeUp, onOpenTTS))
                add(FunctionTileData("翻译", Icons.Outlined.Language, onOpenTranslate))
                add(FunctionTileData("基准", Icons.Outlined.Speed, onOpenBenchmark))
                add(FunctionTileData("模块", Icons.Outlined.Extension, onOpenModuleManager))
                add(FunctionTileData("设置", Icons.Outlined.Settings, onOpenSettings))
            }
            functionTiles.chunked(4).forEachIndexed { idx, group ->
                item(key = "functions_row_$idx") {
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

            // ============== 4. 最近模型 ==============
            item(key = "section_recent_models_header") {
                SectionHeader(title = "最近模型")
            }
            if (recentModels.isEmpty()) {
                item(key = "empty_models") {
                    EmptyModelsHint()
                }
            } else {
                items(items = recentModels, key = { "model_${it.id}" }) { model ->
                    ModelListTile(
                        model = model,
                        onClick = { onOpenModelDetail(model) }
                    )
                }
            }

            // ============== 5. 设备状态 ==============
            item(key = "section_thermal_header") {
                SectionHeader(title = "设备状态")
            }
            item(key = "thermal_card") {
                ThermalMonitorCard()
            }

            // 底部安全间距
            item(key = "bottom_spacer") {
                Spacer(Modifier.height(DesignTokens.spacing24))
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.spacing4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)
    ) {
        // 左侧一小段主题色竖条，让分区标题更像“块”而不是漂浮的文字
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(16.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Colors.primary)
        )
        Text(
            text = title,
            style = Type.titleMedium,
            color = Colors.primary,
            fontWeight = FontWeight.SemiBold
        )
    }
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
        ShortcutTargetType.TRANSLATE -> onOpenTranslate()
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
    Column(
        modifier = modifier
            .clip(tileShape)
            .background(Colors.surfaceContainerLow)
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
            tint = Colors.onSurfaceVariant,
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


