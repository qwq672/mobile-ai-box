package com.aibox.ui.nav

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aibox.ui.components.InAppNoticeHost
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.aibox.R
import com.aibox.domain.search.SearchableEntity
import com.aibox.domain.search.SearchDomain
import com.aibox.domain.shortcut.ShortcutTargetType
import com.aibox.ui.chat.ChatScreen
import com.aibox.ui.audio.AsrScreen
import com.aibox.ui.audio.TtsScreen
import com.aibox.ui.debug.DebugChatScreen
import com.aibox.ui.history.HistoryScreen
import com.aibox.ui.help.HelpScreen
import com.aibox.ui.home.HomeScreen
import com.aibox.ui.logviewer.LogScreen
import com.aibox.ui.models.ModelsScreen
import com.aibox.ui.models.NetworkDownloadScreen
import com.aibox.ui.models.CloudModelEditScreen
import com.aibox.ui.optimization.OptimizationSettingsScreen
import com.aibox.ui.roleplay.RoleplayLauncher
import com.aibox.ui.roleplay.RoleplayScreen
import com.aibox.ui.search.SearchScreen
import com.aibox.ui.settings.SettingsScreen
import com.aibox.ui.shortcut.ShortcutEditorScreen
import com.aibox.ui.thermal.ThermalMonitorScreen
import com.aibox.ui.tool.ToolSettingsScreen
import com.aibox.ui.modules.ModulesScreen
import com.aibox.ui.benchmark.BenchmarkScreen
import com.aibox.ui.imagegen.ImageGenScreen
import com.aibox.ui.backup.DataManagementScreen

sealed class Dest(val route: String, val label: Int, val icon: ImageVector) {
    data object Home             : Dest("home",      R.string.nav_home,    com.aibox.ui.components.AIBoxIcons.Home)
    data object Chat             : Dest("chat",     R.string.nav_chat,    com.aibox.ui.components.AIBoxIcons.Chat)
    data object ShortcutEditor   : Dest("shortcut_editor", R.string.nav_shortcut_editor, com.aibox.ui.components.AIBoxIcons.Edit)
    data object Models   : Dest("models",   R.string.nav_models,   com.aibox.ui.components.AIBoxIcons.Chip)
    data object History  : Dest("history",  R.string.nav_history,     com.aibox.ui.components.AIBoxIcons.History)
    data object Settings : Dest("settings", R.string.nav_settings, com.aibox.ui.components.AIBoxIcons.Settings)
    data object Search   : Dest("search",   R.string.nav_search, com.aibox.ui.components.AIBoxIcons.Search)
    data object Thermal  : Dest("thermal",  R.string.nav_thermal, com.aibox.ui.components.AIBoxIcons.Thermometer)
    data object ToolSettings : Dest("tool_settings", R.string.nav_tool_settings, com.aibox.ui.components.AIBoxIcons.Wrench)
    data object Optimization : Dest("optimization", R.string.nav_optimization, com.aibox.ui.components.AIBoxIcons.Sliders)
    data object Asr : Dest("asr", R.string.nav_asr, com.aibox.ui.components.AIBoxIcons.Mic)
    data object Tts : Dest("tts",  R.string.nav_tts, com.aibox.ui.components.AIBoxIcons.Volume)
    data object Modules : Dest("modules", R.string.nav_modules, com.aibox.ui.components.AIBoxIcons.Grid)
    data object Benchmark : Dest("benchmark", R.string.nav_benchmark, com.aibox.ui.components.AIBoxIcons.Chart)
    data object AutoTune : Dest("autotune", R.string.nav_autotune, com.aibox.ui.components.AIBoxIcons.Sliders)
    data object Translate : Dest("translate", R.string.nav_translate, com.aibox.ui.components.AIBoxIcons.Translate)
    data object Workspace : Dest("linux_workspace", R.string.nav_workspace, com.aibox.ui.components.AIBoxIcons.Terminal)
    data object Skills : Dest("skills", R.string.nav_skills, com.aibox.ui.components.AIBoxIcons.Book)
    data object Mcp : Dest("mcp_servers", R.string.nav_mcp, com.aibox.ui.components.AIBoxIcons.Hub)
    data object ImageGen : Dest("image_gen", R.string.nav_image_gen, com.aibox.ui.components.AIBoxIcons.ImageGen)
    data object MediaStudio : Dest("media_studio", R.string.nav_image_gen, com.aibox.ui.components.AIBoxIcons.ImageGen)
    data object ModelLab : Dest("model_lab", R.string.nav_benchmark, com.aibox.ui.components.AIBoxIcons.Chart)
    data object Roleplay : Dest("roleplay", R.string.nav_roleplay, com.aibox.ui.components.AIBoxIcons.Mask)
    data object DebugChat : Dest("debug_chat", R.string.nav_debug_chat, com.aibox.ui.components.AIBoxIcons.Sliders)
    data object Logs : Dest("logs", R.string.nav_logs, com.aibox.ui.components.AIBoxIcons.ListDoc)
    data object Help : Dest("help", R.string.nav_help, com.aibox.ui.components.AIBoxIcons.Info)
    data object CloudModelEdit : Dest("cloud_model_edit/{profileId}", R.string.nav_models, com.aibox.ui.components.AIBoxIcons.Cloud)
    data object InferenceParams : Dest("inference_params", R.string.nav_inference_params, com.aibox.ui.components.AIBoxIcons.Sliders)
    data object ResetSettings : Dest("reset_settings", R.string.nav_reset_settings, com.aibox.ui.components.AIBoxIcons.Restart)
    data object NetworkDownload : Dest("network_download", R.string.nav_network_download, com.aibox.ui.components.AIBoxIcons.CloudDownload)
    data object DataManagement : Dest("data_management", R.string.nav_data_management, com.aibox.ui.components.AIBoxIcons.Sliders)
    data object Frameworks : Dest("frameworks", R.string.nav_models, com.aibox.ui.components.AIBoxIcons.Chip)
    data object OnnxLab : Dest("onnx_lab", R.string.nav_models, com.aibox.ui.components.AIBoxIcons.Chip)
}

/** 抽屉菜单项（不含 History，History 是独立入口） */
private val drawerItems = listOf(Dest.Home, Dest.Chat, Dest.Models, Dest.Settings, Dest.Help)

/**
 * 提供 drawerState 给子屏幕，让它们在 TopAppBar 里放汉堡图标。
 * 用法：val drawerState = LocalDrawerState.current
 *      IconButton(onClick = { scope.launch { drawerState.open() } }) { Icon(Menu) }
 */
val LocalDrawerState = staticCompositionLocalOf<androidx.compose.material3.DrawerState> {
    error("LocalDrawerState not provided")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNav() {
    val container = com.aibox.AIBoxApp.instance.container
    // 持续观察：首次安装为 false 显示引导；设置里「重新体验欢迎页」置回 false 时也立即切回欢迎页。
    val onboardingDone: Boolean? by container.settingsRepository.onboardingDone.collectAsState(initial = null)
    var pendingRoute by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    when (onboardingDone) {
        null -> androidx.compose.foundation.layout.Box(Modifier.fillMaxSize())
        false -> com.aibox.ui.onboarding.WelcomeScreen(
            onDone = { route ->
                pendingRoute = route
                scope.launch {
                    runCatching { container.settingsRepository.setOnboardingDone(true) }
                }
            }
        )
        true -> MainNav(
            initialRoute = pendingRoute,
            onInitialRouteConsumed = { pendingRoute = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainNav(initialRoute: String? = null, onInitialRouteConsumed: () -> Unit = {}) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // 系统文本选择菜单「通过 AIBox 提问 / 翻译」跳回处理
    val extTextReq by com.aibox.ui.textaction.ExternalTextBridge.pending.collectAsState()
    LaunchedEffect(extTextReq) {
        val req = extTextReq ?: return@LaunchedEffect
        com.aibox.ui.textaction.ExternalTextBridge.consume()
        when (req.action) {
            "translate" -> {
                com.aibox.ui.translate.TranslatePresetBridge.setText(req.text)
                nav.navigate(Dest.Translate.route) { launchSingleTop = true }
            }
            else -> {
                com.aibox.ui.roleplay.RoleplayLauncher.setPending(0L, 0L)
                com.aibox.ui.chat.ChatPromptLauncher.setPendingPrompt(req.text)
                nav.navigate(Dest.Chat.route) {
                    popUpTo(Dest.Home.route) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
                nav.currentBackStackEntry?.savedStateHandle?.let {
                    it.set("sessionId", 0L)
                    it.set("sessionTick", System.currentTimeMillis())
                }
            }
        }
    }

    // 欢迎页「去模型页 / 去工具设置」完成后落地到对应页面。
    LaunchedEffect(initialRoute) {
        if (!initialRoute.isNullOrBlank()) {
            onInitialRouteConsumed()
            nav.navigate(initialRoute) { launchSingleTop = true }
        }
    }

    // 本地使用统计：记录各功能入口打开次数（仅聚合计数，用于主页/聊天空态的偏好建议）。
    LaunchedEffect(currentRoute) {
        val feature = when (currentRoute) {
            Dest.Chat.route -> "chat"
            Dest.Roleplay.route -> "roleplay"
            Dest.ImageGen.route -> "imagegen"
            Dest.Asr.route -> "asr"
            Dest.Tts.route -> "tts"
            Dest.Translate.route -> "translate"
            Dest.Benchmark.route -> "benchmark"
            Dest.Modules.route -> "modules"
            Dest.Workspace.route -> "workspace"
            else -> null
        }
        if (feature != null) {
            runCatching {
                com.aibox.AIBoxApp.instance.container.usageStatsRepository.recordFunctionOpen(feature)
            }
        }
    }

    val navigateMainTab: (String) -> Unit = { target ->
        if (target != currentRoute) {
            nav.navigate(target) {
                popUpTo(Dest.Home.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    val activeSessionIdState = remember { mutableStateOf(0L) }
    val reduceMotion = com.aibox.ui.theme.LocalReduceMotion.current
    CompositionLocalProvider(
        LocalDrawerState provides drawerState,
        LocalActiveSessionId provides activeSessionIdState,
        com.aibox.ui.ds.LocalMainTabNavigator provides navigateMainTab,
        com.aibox.ui.ds.LocalCurrentMainRoute provides (currentRoute ?: "")
    ) {
    ModalNavigationDrawer(
        drawerState = drawerState,
        // 限制抽屉宽度，不铺满全屏
        modifier = Modifier,
        drawerContent = {
            AppDrawerSheet(
                currentRoute = currentRoute,
                onDismiss = { scope.launch { drawerState.close() } },
                onNavigateRoute = { route ->
                    if (currentRoute != route) {
                        nav.navigate(route) {
                            popUpTo(Dest.Home.route) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                },
                onOpenSession = { sid ->
                    RoleplayLauncher.setPending(0L, 0L)
                    nav.navigate(Dest.Chat.route) {
                        popUpTo(Dest.Home.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                    nav.currentBackStackEntry?.savedStateHandle?.apply {
                        set("sessionId", sid)
                        set("sessionTick", System.currentTimeMillis())
                    }
                },
                onNewChat = {
                    RoleplayLauncher.setPending(0L, 0L)
                    nav.navigate(Dest.Chat.route) {
                        popUpTo(Dest.Home.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                    nav.currentBackStackEntry?.savedStateHandle?.apply {
                        set("sessionId", 0L)
                        set("sessionTick", System.currentTimeMillis())
                    }
                }
            )
        }
    ) {
        // 抽屉打开时底层界面缩小 3.2%（克制的一丢丢，保持方角纸面边缘，不做大圆角卡片化）
        val drawerScaleProgress by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (drawerState.targetValue == DrawerValue.Open) 1f else 0f,
            animationSpec = tween(
                if (reduceMotion) 0 else com.aibox.ui.theme.MotionSpec.drawerMs,
                easing = com.aibox.ui.theme.MotionSpec.drawerEasing
            ),
            label = "mainDrawerScale"
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = 1f - 0.032f * drawerScaleProgress
                    scaleX = s
                    scaleY = s
                }
        ) {

            NavHost(
                navController = nav,
                startDestination = Dest.Home.route,
                enterTransition = {
                    val ms = if (reduceMotion) 0 else com.aibox.ui.theme.MotionSpec.emphasisMs
                    fadeIn(tween(if (reduceMotion) 120 else ms, easing = com.aibox.ui.theme.MotionSpec.enterEasing)) +
                        slideInHorizontally(tween(ms, easing = com.aibox.ui.theme.MotionSpec.enterEasing)) { it / 9 }
                },
                exitTransition = {
                    val ms = if (reduceMotion) 0 else com.aibox.ui.theme.MotionSpec.mediumMs
                    fadeOut(tween(if (reduceMotion) 120 else ms, easing = com.aibox.ui.theme.MotionSpec.exitEasing)) +
                        slideOutHorizontally(tween(ms, easing = com.aibox.ui.theme.MotionSpec.exitEasing)) { -it / 14 }
                },
                popEnterTransition = {
                    val ms = if (reduceMotion) 0 else com.aibox.ui.theme.MotionSpec.emphasisMs
                    fadeIn(tween(if (reduceMotion) 120 else ms, easing = com.aibox.ui.theme.MotionSpec.enterEasing)) +
                        slideInHorizontally(tween(ms, easing = com.aibox.ui.theme.MotionSpec.enterEasing)) { -it / 9 }
                },
                popExitTransition = {
                    val ms = if (reduceMotion) 0 else com.aibox.ui.theme.MotionSpec.mediumMs
                    fadeOut(tween(if (reduceMotion) 120 else ms, easing = com.aibox.ui.theme.MotionSpec.exitEasing)) +
                        slideOutHorizontally(tween(ms, easing = com.aibox.ui.theme.MotionSpec.exitEasing)) { it / 14 }
                }
            ) {
                // E 主页 Hybrid：Home 为启动路由
                composable(Dest.Home.route) {
                    HomeScreen(
                        onOpenChat = { shortcut ->
                            // 明确进入普通对话：清掉可能残留的角色扮演请求
                            RoleplayLauncher.setPending(0L, 0L)
                            // 通过 SavedStateHandle 传 shortcutId（ChatScreen 加载后应用预填；TODO）
                            nav.navigate(Dest.Chat.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            val sid = shortcut?.id
                            if (sid != null) {
                                nav.currentBackStackEntry?.savedStateHandle?.set("shortcutId", sid)
                            }
                            // 普通对话不沿用上一次的历史会话 id
                            nav.currentBackStackEntry?.savedStateHandle?.let { it.set("sessionId", 0L); it.set("sessionTick", System.currentTimeMillis()) }
                        },
                        onOpenChatWithPrompt = { prompt ->
                            // 主页可点击建议：带入聊天并直接作为第一条消息发出
                            RoleplayLauncher.setPending(0L, 0L)
                            com.aibox.ui.chat.ChatPromptLauncher.setPendingPrompt(prompt)
                            nav.navigate(Dest.Chat.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            nav.currentBackStackEntry?.savedStateHandle?.apply {
                                set("sessionId", 0L)
                                set("sessionTick", System.currentTimeMillis())
                            }
                        },
                        onOpenSession = { sid ->
                            // 主页「接着上次聊」：直接打开指定历史会话
                            RoleplayLauncher.setPending(0L, 0L)
                            nav.navigate(Dest.Chat.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            nav.currentBackStackEntry?.savedStateHandle?.apply {
                                set("sessionId", sid)
                                set("sessionTick", System.currentTimeMillis())
                            }
                        },
                        onOpenRoleplay = {
                            nav.navigate(Dest.Roleplay.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenImageGen = { shortcut ->
                            // 跳到图像生成页(占位页面,等模块装了才有真实功能)
                            nav.navigate(Dest.ImageGen.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenASR = {
                            nav.navigate(Dest.Asr.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenTTS = {
                            nav.navigate(Dest.Tts.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenTranslate = {
                            // 跳到翻译页(占位页面,等 Translate 模块装了才有真实功能)
                            nav.navigate(Dest.Translate.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenBenchmark = {
                            // 跳到基准测试独立页(已落地 BenchmarkScreen + V1→V2 适配器)
                            nav.navigate(Dest.Benchmark.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenModuleManager = {
                            // 跳到独立的模块管理页（扫描所有 AIBox 模块 APK）
                            nav.navigate(Dest.Modules.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenSettings = {
                            nav.navigate(Dest.Settings.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenSearch = {
                            nav.navigate(Dest.Search.route)
                        },
                        onOpenShortcutEditor = { shortcutId ->
                            // 通过 ShortcutEditorLauncher 桥接编辑 id（避免 SavedStateHandle 在嵌套
                            // navigate 场景下的不可靠性；与 pendingDraft 同源）。
                            shortcutId?.let {
                                com.aibox.ui.shortcut.ShortcutEditorLauncher.setPendingEditId(it)
                            }
                            nav.navigate(Dest.ShortcutEditor.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenModelDetail = { model ->
                            // 暂无模型详情页；跳到 Models 页（用户可在该页加载该模型）
                            nav.navigate(Dest.Models.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenModels = {
                            // P4-C：顶部「当前模型」胶囊入口
                            nav.navigate(Dest.Models.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    )
                }
                composable(
                    Dest.Chat.route,
                    // 聊天页用纯渐显，避免横向滑动 + 页面自身渐显叠加造成"闪"
                    enterTransition = { fadeIn(tween(320, easing = FastOutSlowInEasing)) },
                    exitTransition = { fadeOut(tween(200, easing = FastOutSlowInEasing)) },
                    popEnterTransition = { fadeIn(tween(280, easing = FastOutSlowInEasing)) },
                    popExitTransition = { fadeOut(tween(200, easing = FastOutSlowInEasing)) }
                ) { backStackEntry ->
                    val sid by backStackEntry.savedStateHandle
                        .getStateFlow("sessionId", 0L)
                        .collectAsState(initial = backStackEntry.savedStateHandle.get<Long>("sessionId") ?: 0L)
                    val sessionTick by backStackEntry.savedStateHandle
                        .getStateFlow("sessionTick", 0L)
                        .collectAsState(initial = backStackEntry.savedStateHandle.get<Long>("sessionTick") ?: 0L)
                    ChatScreen(
                        sessionId = sid,
                        sessionTick = sessionTick,
                        // VM 内新建会话 / 切回空白会话时同步回 SavedStateHandle，
                        // 避免离开聊天页再回来时被过期的 sessionId 重新加载旧会话或误 reset。
                        onSessionIdChange = { id -> backStackEntry.savedStateHandle["sessionId"] = id },
                        onOpenSearch = { nav.navigate(Dest.Search.route) },
                        onOpenToolSettings = { nav.navigate(Dest.ToolSettings.route) },
                        onOpenModels = { nav.navigate(Dest.Models.route) },
                        onOpenCloudModelEdit = { id -> nav.navigate("cloud_model_edit/$id") },
                        onOpenRoleplay = { nav.navigate(Dest.Roleplay.route) },
                        onOpenTranslate = { nav.navigate(Dest.Translate.route) },
                        onOpenWorkspace = { nav.navigate(Dest.Workspace.route) },
                        onOpenSkills = { nav.navigate(Dest.Skills.route) },
                        onOpenMcp = { nav.navigate(Dest.Mcp.route) },
                        onOpenShortcutEditor = {
                            // E 主页 Hybrid：ChatScreen "保存为快捷方式" 菜单
                            // 草稿已通过 ShortcutEditorLauncher.setPendingDraft 传递，编辑器 init{} 自动消费
                            nav.navigate(Dest.ShortcutEditor.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenSessionById = { openSid ->
                            RoleplayLauncher.setPending(0L, 0L)
                            nav.navigate(Dest.Chat.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            nav.currentBackStackEntry?.savedStateHandle?.apply {
                                set("sessionId", openSid)
                                set("sessionTick", System.currentTimeMillis())
                            }
                        }
                    )
                    // 未来工作：从 HomeScreen 跳转时通过 SavedStateHandle 传 shortcutId，
                    // 让 ChatScreen 加载后应用 shortcut 的预填配置（systemPrompt / temperature 等）。
                    // 当前 onOpenChat 回调已设 shortcutId 到 SavedStateHandle（HomeScreen 内），
                    // 但 ChatViewModel 未消费 → 等后续重构 ChatViewModel 支持运行时切换 systemPrompt 再启用。
                }
                composable(Dest.ShortcutEditor.route) {
                    // shortcutId 通过 ShortcutEditorLauncher.setPendingEditId 传递（HomeScreen 长按入口）；
                    // pendingDraft 通过 ShortcutEditorLauncher.setPendingDraft 传递（ChatScreen 保存为快捷方式入口）。
                    // initialShortcutId 参数固定传 null，由 ViewModel init{} 消费 launcher 中的数据。
                    ShortcutEditorScreen(
                        initialShortcutId = null,
                        initialTargetType = ShortcutTargetType.CHAT,
                        onBack = { nav.popBackStack() }
                    )
                }
                composable(Dest.Models.route) {
                    ModelsScreen(
                        onAddCloudModel = { nav.navigate("provider_add") },
                        onEditCloudModel = { id -> nav.navigate("cloud_model_edit/$id") },
                        onOpenNetworkDownload = { nav.navigate(Dest.NetworkDownload.route) },
                        onOpenLogs = { nav.navigate(Dest.Logs.route) }
                    )
                }
                composable(Dest.NetworkDownload.route) {
                    NetworkDownloadScreen(onBack = { nav.popBackStack() })
                }
                composable(
                    route = Dest.CloudModelEdit.route,
                    arguments = listOf(navArgument("profileId") {
                        type = NavType.LongType
                        defaultValue = 0L
                    })
                ) { entry ->
                    CloudModelEditScreen(
                        profileId = entry.arguments?.getLong("profileId") ?: 0L,
                        onBack = { nav.popBackStack() }
                    )
                }
                composable(Dest.History.route)  {
                    HistoryScreen(
                        onOpenSession = { sid ->
                            // 打开历史会话：清掉残留的角色请求，由 session.mode 决定会话形态
                            RoleplayLauncher.setPending(0L, 0L)
                            // 跳转到 Chat 页，并把 sessionId 传给它
                            nav.navigate(Dest.Chat.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            // 通过 SavedStateHandle 传递 sessionId
                            nav.currentBackStackEntry?.savedStateHandle?.let { it.set("sessionId", sid); it.set("sessionTick", System.currentTimeMillis()) }
                        },
                        onCreateSession = { sid ->
                            RoleplayLauncher.setPending(0L, 0L)
                            nav.navigate(Dest.Chat.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            nav.currentBackStackEntry?.savedStateHandle?.let { it.set("sessionId", sid); it.set("sessionTick", System.currentTimeMillis()) }
                        }
                    )
                }
                composable(Dest.Settings.route) {
                    SettingsScreen(
                        onOpenThermal = { nav.navigate(Dest.Thermal.route) },
                        onOpenToolSettings = { nav.navigate(Dest.ToolSettings.route) },
                        // G-settings-fix：传递推理优化页跳转回调
                        onOpenOptimization = { nav.navigate(Dest.Optimization.route) },
                        onOpenDebugChat = { nav.navigate(Dest.DebugChat.route) },
                        onOpenLogs = { nav.navigate(Dest.Logs.route) },
                        onOpenModels = {
                            nav.navigate(Dest.Models.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                            }
                        },
                        onOpenInferenceParams = { nav.navigate(Dest.InferenceParams.route) },
                        onOpenReset = { nav.navigate(Dest.ResetSettings.route) },
                        onOpenDataManagement = { nav.navigate(Dest.DataManagement.route) },
                        onOpenSearch = { nav.navigate(Dest.Search.route) },
                        onOpenFrameworks = { nav.navigate(Dest.Frameworks.route) },
                        onOpenWorkspace = { nav.navigate(Dest.Workspace.route) }
                    )
                }
                composable(Dest.DataManagement.route) {
                    DataManagementScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.Search.route) {
                    SearchScreen(
                        onBack = { nav.popBackStack() },
                        onNavigate = { entity -> dispatchSearchClick(entity, nav) }
                    )
                }
                composable(Dest.Thermal.route) {
                    ThermalMonitorScreen(
                        onBack = { nav.popBackStack() }
                    )
                }
                composable(
                    route = "tool_settings?scope={scope}",
                    arguments = listOf(navArgument("scope") {
                        type = NavType.StringType
                        defaultValue = "auto"
                    })
                ) { entry ->
                    val sc = when (entry.arguments?.getString("scope")) {
                        "cloud" -> com.aibox.domain.tool.ToolScope.CLOUD
                        "local" -> com.aibox.domain.tool.ToolScope.LOCAL
                        "shared" -> com.aibox.domain.tool.ToolScope.SHARED
                        else -> null
                    }
                    ToolSettingsScreen(
                        onBack = { nav.popBackStack() },
                        initialScope = sc,
                        onOpenImageGen = { nav.navigate(Dest.ImageGen.route) }
                    )
                }
                composable("provider_add") {
                    com.aibox.ui.models.ProviderAddScreen(
                        onBack = { nav.popBackStack() },
                        onSelectPreset = { pid -> nav.navigate("provider_preset_add/$pid") },
                        onCustomAdd = { nav.navigate("cloud_model_edit/0") }
                    )
                }
                composable(
                    route = "provider_preset_add/{presetId}",
                    arguments = listOf(navArgument("presetId") {
                        type = NavType.StringType
                        defaultValue = "custom"
                    })
                ) { entry ->
                    com.aibox.ui.models.PresetProviderEditScreen(
                        presetId = entry.arguments?.getString("presetId").orEmpty(),
                        onBack = { nav.popBackStack() },
                        onSaved = { nav.popBackStack("provider_add", inclusive = true) },
                        onEditExisting = { id -> nav.navigate("cloud_model_edit/$id") },
                        onOpenCloudTools = { nav.navigate("tool_settings?scope=cloud") }
                    )
                }
                // G-settings-fix：推理优化设置页（开关式优化统一归口）
                composable(Dest.Optimization.route) {
                    OptimizationSettingsScreen(
                        onBack = { nav.popBackStack() }
                    )
                }
                composable(Dest.Asr.route) {
                    AsrScreen(
                        onBack = { nav.popBackStack() }
                    )
                }
                composable(Dest.Tts.route) {
                    TtsScreen(
                        onBack = { nav.popBackStack() }
                    )
                }
                composable(Dest.Modules.route) {
                    ModulesScreen(
                        onBack = { nav.popBackStack() }
                    )
                }
                composable(Dest.Benchmark.route) {
                    BenchmarkScreen(
                        onBack = { nav.popBackStack() },
                        onOpenAutoTune = {
                            nav.navigate(Dest.AutoTune.route) { launchSingleTop = true }
                        }
                    )
                }
                composable(Dest.AutoTune.route) {
                    com.aibox.ui.autotune.AutoTuneScreen(
                        onBack = { nav.popBackStack() }
                    )
                }
                composable(Dest.Translate.route) {
                    com.aibox.ui.translate.TranslateScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.Workspace.route) {
                    com.aibox.ui.workspace.LinuxWorkspaceScreen(
                        onBack = { nav.popBackStack() },
                        onOpenModules = { nav.navigate(Dest.Modules.route) }
                    )
                }
                composable(Dest.Skills.route) {
                    com.aibox.ui.skill.SkillScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.Mcp.route) {
                    com.aibox.ui.mcp.McpSettingsScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.ImageGen.route) {
                    // 图像生成页框架（参数表单 / 模块发现 / 队列占位；推理后端待接入）
                    ImageGenScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.MediaStudio.route) {
                    com.aibox.ui.studio.MediaStudioScreen(
                        onBack = { nav.popBackStack() },
                        onOpenModules = { nav.navigate(Dest.Modules.route) }
                    )
                }
                composable(Dest.ModelLab.route) {
                    com.aibox.ui.lab.ModelLabScreen(
                        onBack = { nav.popBackStack() },
                        onOpenAutoTune = { nav.navigate(Dest.AutoTune.route) { launchSingleTop = true } }
                    )
                }
                composable("roleplay_identity") {
                    SettingsScreen(
                        onOpenThermal = { nav.navigate(Dest.Thermal.route) },
                        onOpenToolSettings = { nav.navigate(Dest.ToolSettings.route) },
                        onOpenOptimization = { nav.navigate(Dest.Optimization.route) },
                        onOpenDebugChat = { nav.navigate(Dest.DebugChat.route) },
                        onOpenLogs = { nav.navigate(Dest.Logs.route) },
                        onOpenModels = {
                            nav.navigate(Dest.Models.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                            }
                        },
                        onOpenInferenceParams = { nav.navigate(Dest.InferenceParams.route) },
                        onOpenReset = { nav.navigate(Dest.ResetSettings.route) },
                        onOpenDataManagement = { nav.navigate(Dest.DataManagement.route) },
                        onOpenSearch = { nav.navigate(Dest.Search.route) },
                        onOpenFrameworks = { nav.navigate(Dest.Frameworks.route) },
                        onOpenWorkspace = { nav.navigate(Dest.Workspace.route) },
                        initialSubPage = 4,
                        onExitSubPage = { nav.popBackStack() }
                    )
                }
                composable(Dest.Roleplay.route) {
                    RoleplayScreen(
                        onBack = { nav.popBackStack() },
                        onOpenIdentity = { nav.navigate("roleplay_identity") },
                        onStartChat = { characterId, personaId ->
                            RoleplayLauncher.setPending(characterId, personaId)
                            nav.navigate(Dest.Chat.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            nav.currentBackStackEntry?.savedStateHandle?.let { it.set("sessionId", 0L); it.set("sessionTick", System.currentTimeMillis()) }
                        },
                        onStartGroupChat = { groupId ->
                            RoleplayLauncher.setPendingGroup(groupId)
                            nav.navigate(Dest.Chat.route) {
                                popUpTo(Dest.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            nav.currentBackStackEntry?.savedStateHandle?.let { it.set("sessionId", 0L); it.set("sessionTick", System.currentTimeMillis()) }
                        }
                    )
                }
                composable(Dest.DebugChat.route) {
                    DebugChatScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.Logs.route) {
                    LogScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.Help.route) {
                    HelpScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.InferenceParams.route) {
                    com.aibox.ui.settings.InferenceParamsScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.ResetSettings.route) {
                    com.aibox.ui.settings.ResetSettingsScreen(onBack = { nav.popBackStack() })
                }
                composable(Dest.Frameworks.route) {
                    com.aibox.ui.settings.FrameworksScreen(
                        onBack = { nav.popBackStack() },
                        onOpenOnnxLab = { nav.navigate(Dest.OnnxLab.route) }
                    )
                }
                composable(Dest.OnnxLab.route) {
                    com.aibox.ui.settings.OnnxLabScreen(
                        onBack = { nav.popBackStack() },
                        onOpenFrameworks = { nav.navigate(Dest.Frameworks.route) }
                    )
                }
            }
        
        }
    }
    }

    // 应用内通知（Popup 实现，不参与页面布局测量）
    InAppNoticeHost()
    // 任务条（Popup 悬浮，展示模型加载等任务的进度与取消）
    com.aibox.ui.components.TaskBarHost()
    com.aibox.ui.chat.UiPromptHost()
}

/**
 * 图像生成页占位:目前无 ImageGen 模块时显示。
 * 改进:动态扫描已安装模块,告知用户"已安装 / 尚未安装"两种状态。
 */
@Composable
private fun ImageGenPlaceholderScreen(onBack: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val installedModule = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<com.aibox.domain.module.DiscoveredModule?>(null) }
    val scanning = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

    fun rescan() {
        scope.launch {
            scanning.value = true
            try {
                val modules = com.aibox.domain.module.ModuleDiscoveryService(ctx).discoverAll()
                installedModule.value = modules.firstOrNull { it.type == com.aibox.domain.module.ModuleType.IMAGE_GEN_MODULE }
            } finally {
                scanning.value = false
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) { rescan() }

    androidx.compose.material3.Scaffold(
        topBar = {
            androidx.compose.material3.TopAppBar(
                title = { androidx.compose.material3.Text("图像生成") },
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        androidx.compose.material3.Icon(
                            com.aibox.ui.components.AIBoxIcons.ArrowLeft,
                            contentDescription = "返回"
                        )
                    }
                },
                actions = {
                    androidx.compose.material3.IconButton(onClick = { rescan() }, enabled = !scanning.value) {
                        androidx.compose.material3.Icon(
                            com.aibox.ui.components.AIBoxIcons.Refresh,
                            contentDescription = "重新扫描"
                        )
                    }
                }
            )
        }
    ) { padding ->
        androidx.compose.foundation.layout.Box(
            modifier = androidx.compose.ui.Modifier
                .padding(padding)
                .fillMaxSize(),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            androidx.compose.foundation.layout.Column(
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
            ) {
                androidx.compose.material3.Icon(
                    com.aibox.ui.components.AIBoxIcons.Add,
                    contentDescription = null,
                    modifier = androidx.compose.ui.Modifier.size(48.dp),
                    tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                )
                androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(16.dp))
                val module = installedModule.value
                if (scanning.value) {
                    androidx.compose.material3.Text(
                        "正在扫描已安装模块…",
                        style = androidx.compose.material3.MaterialTheme.typography.titleMedium
                    )
                } else if (module != null) {
                    androidx.compose.material3.Text(
                        "已检测到图像生成模块: ${module.displayName}",
                        style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.primary
                    )
                    androidx.compose.material3.Text(
                        "版本 ${module.version} · ${module.packageName}",
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(8.dp))
                    androidx.compose.material3.Text(
                        "宿主集成开发中,目前仅检测到模块,尚未提供图像生成 UI 入口",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    androidx.compose.material3.Text(
                        "图像生成模块尚未安装",
                        style = androidx.compose.material3.MaterialTheme.typography.titleMedium
                    )
                    androidx.compose.material3.Text(
                        "请到「模块管理」或插件市场安装 ImageGen 模块 APK",
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * 把搜索结果点击分发到对应页面（在 AppNav 内集中处理，避免 SearchScreen 持有 navController 引用）。
 *
 * 分发规则（与各 [SearchableEntity.searchData] 约定对齐）：
 * - CHAT_CONVERSATION / CHAT_MESSAGE：跳到 Chat 页 + SavedStateHandle 设 sessionId
 * - MODEL：跳到 Models 页（用户可在该页加载该模型）
 * - SETTING：按 searchData["screen"] 分发到 Settings / Optimization（G-settings-fix：Optimization 路由已加）
 * - MODULE：跳到 Settings（暂无模块管理页）
 * - TOOL：no-op（B1 接入 ToolRegistry 后扩展）
 * - BENCHMARK：跳到 Settings（暂无 benchmark 路由 → 后续 P2 已有 BenchmarkScreen 但未接路由，待加）
 */
private fun dispatchSearchClick(entity: SearchableEntity, nav: androidx.navigation.NavController) {
    val data = entity.searchData
    when (entity.searchDomain) {
        SearchDomain.CHAT_CONVERSATION,
        SearchDomain.CHAT_MESSAGE -> {
            val sid = (data["sessionId"] as? Number)?.toLong() ?: 0L
            RoleplayLauncher.setPending(0L, 0L)
            nav.navigate(Dest.Chat.route) {
                popUpTo(Dest.Home.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
            nav.currentBackStackEntry?.savedStateHandle?.let { it.set("sessionId", sid); it.set("sessionTick", System.currentTimeMillis()) }
        }
        SearchDomain.MODEL -> {
            nav.navigate(Dest.Models.route) {
                popUpTo(Dest.Home.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
        SearchDomain.SETTING -> {
            // G-settings-fix：Optimization 已有独立路由，按 screen 字段分发
            val screen = data["screen"] as? String
            val target = if (screen == "optimization") Dest.Optimization.route else Dest.Settings.route
            nav.navigate(target) {
                popUpTo(Dest.Home.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
        SearchDomain.MODULE -> {
            // 模块管理页已落地：跳到 ModulesScreen 而不是 Settings
            nav.navigate(Dest.Modules.route) {
                popUpTo(Dest.Home.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
        SearchDomain.TOOL -> {
            // B7 工具设置面板已落地：点击工具搜索结果跳到工具设置页
            nav.navigate(Dest.ToolSettings.route) {
                popUpTo(Dest.Home.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
        SearchDomain.BENCHMARK -> {
            // Benchmark 独立路由已接入：直接跳基准测试页
            nav.navigate(Dest.Benchmark.route) {
                popUpTo(Dest.Home.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }
}
