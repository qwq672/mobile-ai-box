package com.aibox.ui.chat

import com.aibox.ui.ds.DsTopBar

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aibox.AIBoxApp
import com.aibox.data.model.ChatMessage
import com.aibox.data.model.ChatAttachment
import com.aibox.data.model.MsgPart
import com.aibox.domain.tool.NetworkMode
import com.aibox.ui.shortcut.ShortcutEditorLauncher
import com.aibox.ui.components.unified.AIBoxSheet
import com.aibox.ui.theme.DesignTokens
import com.aibox.ui.theme.LocalCornerScale
import com.aibox.ui.theme.GLASS_OFF
import com.aibox.ui.theme.LocalGlassMode
import com.aibox.ui.theme.ambientWarmGlow
import com.aibox.ui.theme.contentInset
import com.aibox.ui.theme.GreetingPlan
import com.aibox.ui.theme.rememberGreetingPlan
import com.aibox.ui.theme.edgeHighlight
import com.aibox.ui.theme.SquircleShape
import com.aibox.ui.theme.glassSource
import com.aibox.ui.ds.dsProgressiveGlass
import com.aibox.ui.theme.glassSurface
import com.aibox.ui.theme.hairlineBrush
import com.aibox.ui.theme.rememberAIBoxHazeState
import com.aibox.ui.theme.squircleBubbleShape
import com.aibox.ui.theme.squircleExponentFor
import com.aibox.ui.theme.Type
import com.aibox.ui.theme.squircleShape
import com.aibox.ui.tool.ToolConfirmDialog
import com.aibox.util.skinFeel
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 聊天主界面。
 *
 * 布局选择（参考 ChatGPT / Claude / Gemini / DeepSeek）：
 * - 顶栏：会话标题 + 当前模型/后端副标题，右侧只留温度胶囊与菜单
 * - 消息区：无头像。默认「文档流」——用户右侧气泡、助手正文直接铺在背景上；
 *   Settings → 对话 → 文档流消息样式 可切回双方气泡
 * - 输入区：悬浮胶囊 composer（圆角 28dp + 描边），左侧 + 号、右侧 麦克风 + 发送/停止圆形按钮
 * - 运行状态（t/s、ctx、后端）只在生成时以胶囊形式浮在输入框上方
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    vm: ChatViewModel = viewModel(),
    sessionId: Long = 0L,
    sessionTick: Long = 0L,
    onSessionIdChange: (Long) -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenShortcutEditor: () -> Unit ={},
    onOpenToolSettings: () -> Unit = {},
    onOpenModels: () -> Unit = {},
    onOpenCloudModelEdit: (Long) -> Unit = {},
    onOpenRoleplay: () -> Unit = {},
    onOpenWorkspace: () -> Unit = {},
    onOpenTranslate: () -> Unit = {},
    onOpenSkills: () -> Unit = {},
    onOpenMcp: () -> Unit = {},
    onOpenSessionById: (Long) -> Unit = {}
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    // 空会话问候与建议：节日 / 周末 / 最近使用情况（与主页共用 GreetingEngine）
    val greetingPlan = rememberGreetingPlan(hasModel = ui.hasModel)
    val runBadges by AIBoxApp.instance.container.chatRunCoordinator.badges.collectAsStateWithLifecycle()
    val promptBroker = AIBoxApp.instance.container.uiPromptBroker
    androidx.compose.runtime.DisposableEffect(Unit) {
        promptBroker.setForeground(true, vm.ui.value.sessionId)
        onDispose { promptBroker.setForeground(false, -1L) }
    }
    LaunchedEffect(ui.sessionId) {
        promptBroker.setForeground(true, ui.sessionId)
    }
    val enabledTools by vm.enabledToolIds.collectAsStateWithLifecycle()
    val networkMode = com.aibox.domain.tool.NetworkMode.fromEnabled(enabledTools)
    val networkUiInfo by vm.networkUiInfo.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    // 进入会话默认停在最新消息：切换会话时置位，等消息加载出来后一次性瞬时跳到底。
    var pendingJumpToBottom by remember { mutableStateOf(true) }
    val keyboard = LocalSoftwareKeyboardController.current
    val snackbarHost = remember { SnackbarHostState() }

    // 当 sessionId 或导航 tick 变化时切换会话（支持抽屉内直接切到另一条历史会话或新对话）
    LaunchedEffect(sessionId, sessionTick) {
        pendingJumpToBottom = true
        val reqGroup = com.aibox.ui.roleplay.RoleplayLauncher.consumeGroup()
        val req = com.aibox.ui.roleplay.RoleplayLauncher.consume()
        when {
            reqGroup != null && reqGroup > 0L -> vm.startGroupChat(reqGroup)
            req == null -> {
                when {
                    sessionId != 0L -> if (vm.ui.value.sessionId != sessionId) vm.loadSession(sessionId)
                    // 仅当当前确实还停在某个会话/有消息时才 reset；
                    // 已经是空白新对话时跳过，避免 sessionId 同步为 0 后重复 reset 打断正在进行的动作。
                    vm.ui.value.sessionId != 0L || vm.ui.value.messages.isNotEmpty() -> vm.resetToChat()
                    else -> Unit
                }
                // 主页可点击建议带入的 prompt：切到空白新对话后直接发出
                if (sessionId == 0L) {
                    val pendingPrompt = ChatPromptLauncher.consume()
                    if (!pendingPrompt.isNullOrBlank()) vm.send(pendingPrompt)
                }
            }
            req.first > 0L -> vm.startRoleplay(req.first, req.second)
            sessionId != 0L -> vm.loadSession(sessionId)
            else -> vm.resetToChat()
        }
    }
    // 同步当前打开的会话 id 给共享抽屉高亮与导航 SavedStateHandle
    val activeSessionIdState = com.aibox.ui.nav.LocalActiveSessionId.current
    LaunchedEffect(ui.sessionId) {
        // 必须读 vm 的最新值：同一帧里前面的 LaunchedEffect 可能刚 loadSession 改过 sessionId，
        // 用组合期捕获的旧 ui.sessionId 会把过期值写回 SavedStateHandle，导致来回切会话错乱。
        val current = vm.ui.value.sessionId
        activeSessionIdState.value = current
        onSessionIdChange(current)
    }
    val context = LocalContext.current
    val drawerState = com.aibox.ui.nav.LocalDrawerState.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // 始终滚到「底部占位项」，而不是 messages.size（那里其实是流式项的开头，
    // 这正是之前流式时只能看到回复开头、划不到最底的原因）。
    // 过滤掉空助手消息（旧数据里可能有 content="" 且无 parts 的记录），否则会渲染空气泡。
    val visibleMessages = remember(ui.messages) {
        // 只展示当前用户消息版本对应的助手回复分支（旧版本分支保留但不渲染）
        vm.visibleMessages(ui.messages).filter { m ->
            m.role != "assistant" || m.content.isNotBlank() || m.parts.isNotEmpty()
        }
    }
    // 页内查找状态：在当前会话消息里定位关键字，命中项高亮并可逐条跳转
    var findOpen by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var findCursor by remember { mutableStateOf(0) }

    // 页内查找：命中项在 visibleMessages 中的下标（忽略大小写，正文 + 思考 + 工具输出都算）
    val findMatches = remember(visibleMessages, findQuery) {
        val q = findQuery.trim()
        if (q.isBlank()) emptyList()
        else visibleMessages.mapIndexedNotNull { idx, m ->
            val haystack = buildString {
                append(m.content)
                m.parts.forEach { append('\n').append(it.text).append('\n').append(it.output) }
            }
            if (haystack.contains(q, ignoreCase = true)) idx else null
        }
    }
    // 查询变化时把游标归零
    LaunchedEffect(findQuery) { findCursor = 0 }
    val currentFindIndex = findMatches.getOrNull(findCursor.coerceIn(0, (findMatches.size - 1).coerceAtLeast(0)))

    // 与 LazyColumn 内实际 item 数严格对齐：流式项（stream / thinking 二选一）+ 错误红条 + 底部 spacer。
    // 之前只算 streaming，有 errorMessage 时少算 1，切换会话/报错后 scrollToItem 会停错位置。
    val hasStreamItem = ui.currentStream.isNotEmpty() || ui.streamParts.isNotEmpty()
    val listItemCount = visibleMessages.size +
        (if (hasStreamItem) 1 else 0) +
        (if (ui.streaming && !hasStreamItem) 1 else 0) +
        (if (ui.errorMessage != null) 1 else 0) +
        1 // 最后一项是底部 spacer
    // 底部跟随状态机：用户一旦向上滑离底部即置 false，推理逐 token 期间绝不强行拉回；
    // 只有当用户主动回滚到底部附近或点击「回到底部」时才恢复跟随。
    var followBottom by remember(ui.sessionId) { mutableStateOf(true) }
    LaunchedEffect(listState, ui.sessionId) {
        var lastIdx = listState.firstVisibleItemIndex
        var lastOff = listState.firstVisibleItemScrollOffset
        androidx.compose.runtime.snapshotFlow {
            Triple(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, listState.isScrollInProgress)
        }.collect { (idx, off, _) ->
            val movedUp = idx < lastIdx || (idx == lastIdx && off < lastOff)
            val movedDown = idx > lastIdx || (idx == lastIdx && off > lastOff)
            lastIdx = idx
            lastOff = off
            if (movedUp) {
                followBottom = false
            } else if (movedDown) {
                val info = listState.layoutInfo
                val lastVis = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                if (info.totalItemsCount > 0 && lastVis >= info.totalItemsCount - 2) followBottom = true
            }
        }
    }
    // 结构变化（新消息落库 / 工具卡增删）：仅在用户处于底部跟随时平滑落位一次
    LaunchedEffect(listItemCount) {
        val info = listState.layoutInfo
        val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
        val nearBottom = lastVisible >= info.totalItemsCount - 2 || !listState.canScrollForward
        if (listItemCount > 1 && followBottom && (nearBottom || pendingJumpToBottom) && !findOpen) {
            if (pendingJumpToBottom || ui.reduceMotion || ui.streaming) {
                listState.scrollToItem(listItemCount - 1)
            } else {
                listState.animateScrollToItem(listItemCount - 1)
            }
            pendingJumpToBottom = false
        }
    }
    // 流式逐字推进：不做动画、不重启旧 effect 队列，仅在仍在底部跟随时轻量钉住底部
    LaunchedEffect(ui.currentStream.length, ui.streamParts.size, followBottom) {
        if (listItemCount <= 1 || !followBottom || findOpen) return@LaunchedEffect
        if (listState.isScrollInProgress) return@LaunchedEffect
        val info = listState.layoutInfo
        val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
        if (lastVisible >= info.totalItemsCount - 3 || !listState.canScrollForward) {
            listState.scrollToItem(listItemCount - 1)
        }
    }
    // 页内查找：命中游标或当前命中项变化时，把该项滚到可视区中部。
    LaunchedEffect(currentFindIndex, findCursor) {
        if (findOpen && currentFindIndex != null) {
            listState.animateScrollToItem(currentFindIndex)
        }
    }

    // 用户上滑翻看更早消息时，显示"回到底部"按钮；流式生成期间不显示（自动跟随中）。
    val showJumpDown by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 3 && lastVisible < info.totalItemsCount - 3
        }
    }
    // 错误改为聊天流内的持久红条（见下方 error item）：Snackbar 一闪而过且会被立刻
    // dismiss，用户往往只看到「模型没有输出可见文本」却不知道哪出错了。红条会一直
    // 留到用户下一次发送或手动点关闭才消失，真正能看见。
    // snackbarHost 保留给其它临时提示使用，这里不再自动弹错误、也不再立即清除。

    var menuOpen by remember { mutableStateOf(false) }
    var clearOpen by remember { mutableStateOf(false) }
    var sheetOpen by remember { mutableStateOf(false) }
    var toolHubOpen by remember { mutableStateOf(false) }
    // 加号菜单/思考档位/联网模式全部走统一 AIBoxSheet（动画与容器由组件自己负责）
    var thinkingDialog by remember { mutableStateOf(false) }
    var processDialog by remember { mutableStateOf(false) }
    var networkDialog by remember { mutableStateOf(false) }
    var roleplaySheetOpen by remember { mutableStateOf(false) }
    var contextPreviewOpen by remember { mutableStateOf(false) }
    var skillSheetOpen by remember { mutableStateOf(false) }
    // 用户消息编辑：编辑前的内容会作为历史版本保留
    var editTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var editText by remember { mutableStateOf("") }

    // 进入页面时内容渐显（导航 → 聊天）：透明度 + 轻微上移，避免只剩一瞬间的淡入
    var contentVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { contentVisible = true }
    // note 14：统一动效 token（ease-out + 340ms）；尊重减弱动效，直接到终态不动画
    val motionSpec = tween<Float>(
        durationMillis = com.aibox.ui.theme.DesignTokens.durationEmphasis,
        easing = com.aibox.ui.theme.DesignTokens.easingOut
    )
    val contentProgress by animateFloatAsState(
        targetValue = if (contentVisible || ui.reduceMotion) 1f else 0f,
        animationSpec = motionSpec,
        label = "chatFade"
    )
    // 输入栏稍晚一点出现，让「内容 → 输入」有层次而不是一起闪出来
    val composerProgress by animateFloatAsState(
        targetValue = if (contentVisible || ui.reduceMotion) 1f else 0f,
        animationSpec = if (ui.reduceMotion) motionSpec else tween<Float>(
            durationMillis = com.aibox.ui.theme.DesignTokens.durationEmphasis,
            delayMillis = 90,
            easing = com.aibox.ui.theme.DesignTokens.easingOut
        ),
        label = "composerFade"
    )

    // 相册 / 文件选择（系统 Photo Picker 与 SAF，无需存储权限）
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) vm.addImageAttachment(uri) }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.addFileAttachment(uri) }

    // 拍照：用 TakePicture + FileProvider 共享临时 URI，调起系统相机。
    // 调用方无需 CAMERA 权限（系统相机 App 自己持有权限），Manifest 也已刻意不声明 CAMERA——
    // 声明却不运行时申请会让部分国产 ROM（Honor/MagicOS）启动 Intent 时抛 Permission Denial。
    // 若设备无相机 / 被 ROM 拦截，launch 会抛异常，这里 runCatching 兜底并引导改用相册选图。
    var pendingCameraUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok ->
        if (ok) pendingCameraUri?.let { vm.addImageAttachment(it) }
        pendingCameraUri = null
    }
    fun launchCamera() {
        runCatching {
            val dir = java.io.File(context.cacheDir, "camera").apply { mkdirs() }
            val file = java.io.File(dir, "shot_${System.currentTimeMillis()}.jpg")
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file
            )
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        }.onFailure { t ->
            android.widget.Toast.makeText(
                context,
                "无法启动相机，请点左侧 + 从相册选图（或检查系统相机权限）",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    // 语音输入：先走系统识别（零体积、走厂商 DSP，耗电最低）。
    // 麦克风权限由系统识别界面自己申请，宿主不需要 RECORD_AUDIO。
    var voiceText by remember { mutableStateOf<String?>(null) }
    val speechLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            val text = res.data
                ?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
            if (!text.isNullOrBlank()) voiceText = text
        }
    }
    val voiceFeatureSettings = AIBoxApp.instance.container.voiceFeatureSettings
    val voiceInputEnabled by voiceFeatureSettings.voiceInputEnabled
        .collectAsStateWithLifecycle(initialValue = true)
    val ttsReadEnabled by voiceFeatureSettings.ttsReadEnabled
        .collectAsStateWithLifecycle(initialValue = true)

    // v24：当语音识别页首选为云端 HTTP ASR 时，聊天麦克风直接在应用内录音并上传识别回填输入框。
    var cloudAsrSession by remember { mutableStateOf<com.aibox.domain.audio.AsrSession?>(null) }
    var cloudAsrBusy by remember { mutableStateOf(false) }
    val startCloudAsrMic: () -> Unit = mic@{
        val container = AIBoxApp.instance.container
        val provider = container.audioProviderRegistry.getAsrProvider(
            com.aibox.domain.audio.CloudVoiceSettings.CLOUD_ASR_ID
        ) ?: run {
            Toast.makeText(context, "云端语音识别引擎未注册", Toast.LENGTH_SHORT).show()
            return@mic
        }
        cloudAsrBusy = false
        scope.launch {
            val lang = java.util.Locale.getDefault().toLanguageTag()
            when (val r = provider.startRecognition(com.aibox.domain.audio.AsrConfig(language = lang))) {
                is com.aibox.util.outcome.Outcome.Failure -> {
                    Toast.makeText(context, r.reason, Toast.LENGTH_LONG).show()
                }
                is com.aibox.util.outcome.Outcome.Success -> {
                    cloudAsrSession = r.value
                    Toast.makeText(context, "云端录音中…说完再次点击麦克风结束并识别", Toast.LENGTH_SHORT).show()
                    try {
                        r.value.partialResults.collect { text ->
                            if (text.isNotBlank()) voiceText = text
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Toast.makeText(context, "云端语音识别失败：${t.message ?: t.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                    } finally {
                        cloudAsrSession = null
                        cloudAsrBusy = false
                    }
                }
            }
        }
    }
    val cloudMicPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCloudAsrMic()
        else Toast.makeText(context, "云端语音识别需要麦克风权限（RECORD_AUDIO）", Toast.LENGTH_SHORT).show()
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            runCatching { cloudAsrSession?.stop() }
            cloudAsrSession = null
        }
    }

    val requestMic: () -> Unit = mic@{
        if (!voiceInputEnabled) {
            Toast.makeText(context, "语音输入已关闭，可在供应商配置页开启「语音输入与朗读」", Toast.LENGTH_SHORT).show()
            return@mic
        }
        val isCloudAsrPreferred = AIBoxApp.instance.container.audioProviderRegistry.preferredAsrId ==
            com.aibox.domain.audio.CloudVoiceSettings.CLOUD_ASR_ID
        if (isCloudAsrPreferred) {
            when {
                cloudAsrBusy -> {
                    Toast.makeText(context, "正在识别中，请稍候…", Toast.LENGTH_SHORT).show()
                    return@mic
                }
                cloudAsrSession != null -> {
                    cloudAsrBusy = true
                    runCatching { cloudAsrSession?.stop() }
                    Toast.makeText(context, "录音结束，正在上传识别…", Toast.LENGTH_SHORT).show()
                    return@mic
                }
                else -> {
                    val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                        context, android.Manifest.permission.RECORD_AUDIO
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    if (granted) startCloudAsrMic()
                    else cloudMicPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                    return@mic
                }
            }
        }
        val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(
                android.speech.RecognizerIntent.EXTRA_LANGUAGE,
                java.util.Locale.getDefault().toLanguageTag()
            )
            putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "说话，识别结果会填入输入框")
        }
        runCatching { speechLauncher.launch(intent) }
            .onFailure {
                Toast.makeText(context, "此设备没有可用的语音识别服务", Toast.LENGTH_SHORT).show()
            }
    }

    val hazeState = rememberAIBoxHazeState()
    val glassMode = LocalGlassMode.current
    val density = LocalDensity.current
    // 底部悬浮控件栈实测高度（px），换算为列表底部 contentPadding，使内容能滚入玻璃羽化区下方而不被硬切
    var bottomBarHeightPx by remember { mutableIntStateOf(380) }
    val bottomOverlayDp = with(density) { bottomBarHeightPx.toDp() }

    Scaffold(
        modifier = Modifier.background(MaterialTheme.colorScheme.background),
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
                    TopBarCircleButton(
                        icon = com.aibox.ui.components.AIBoxIcons.Menu,
                        desc = "菜单",
                        onClick = { scope.launch { drawerState.open() } }
                    )
                },
                title = {
                    if (findOpen) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.TextField(
                                value = findQuery,
                                onValueChange = { findQuery = it },
                                placeholder = { Text("在本页查找…") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                colors = androidx.compose.material3.TextFieldDefaults.colors(
                                    focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                                    unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent
                                )
                            )
                            Text(
                                if (findQuery.isBlank()) "" else "${if (findMatches.isEmpty()) 0 else findCursor + 1}/${findMatches.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 2.dp)
                            )
                            IconButton(
                                onClick = {
                                    if (findMatches.isNotEmpty()) {
                                        findCursor = (findCursor - 1 + findMatches.size) % findMatches.size
                                    }
                                },
                                enabled = findMatches.isNotEmpty(),
                                modifier = Modifier.size(32.dp)
                            ) { Text("↑", style = MaterialTheme.typography.titleMedium) }
                            IconButton(
                                onClick = {
                                    if (findMatches.isNotEmpty()) {
                                        findCursor = (findCursor + 1) % findMatches.size
                                    }
                                },
                                enabled = findMatches.isNotEmpty(),
                                modifier = Modifier.size(32.dp)
                            ) { Text("↓", style = MaterialTheme.typography.titleMedium) }
                        }
                    } else {
                        // 轻量顶栏：不摆粗框 FilterChip，模型与思考档位下沉到输入框左下胶囊
                        val isRoleplay = ui.mode == "ROLEPLAY" && ui.characterName.isNotBlank()
                        val title = if (isRoleplay) {
                            "${ui.characterEmoji} ${ui.characterName}".trim()
                        } else if (ui.sessionTitle.isNotBlank()) {
                            cleanSessionTitle(ui.sessionTitle, fallback = "AIBox")
                        } else {
                            "AIBox"
                        }
                        val modelSub = ui.modelName
                            .substringAfterLast('/')
                            .removeSuffix(".gguf")
                            .ifBlank { "未选择模型" }
                        Column(
                            modifier = Modifier.clickable { onOpenModels() },
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                title,
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 16.sp,
                                lineHeight = 20.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                if (ui.groupId != 0L) "群聊 · ${ui.groupMembersInfo.size} 人 · $modelSub" else if (isRoleplay) "角色扮演 · $modelSub" else modelSub,
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    TopBarCircleButton(
                        icon = com.aibox.ui.components.AIBoxIcons.Edit,
                        desc = "新对话",
                        onClick = {
                            com.aibox.ui.roleplay.RoleplayLauncher.setPending(0L, 0L)
                            vm.resetToChat()
                        }
                    )
                    Spacer(Modifier.width(4.dp))
                    Box {
                        TopBarCircleButton(
                            icon = com.aibox.ui.components.AIBoxIcons.MoreVert,
                            desc = "更多",
                            onClick = { menuOpen = true }
                        )
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(if (findOpen) "关闭页内查找" else "页内查找") },
                                leadingIcon = {
                                    Icon(com.aibox.ui.components.AIBoxIcons.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    findOpen = !findOpen
                                    if (!findOpen) findQuery = ""
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("切换模型") },
                                leadingIcon = {
                                    Icon(com.aibox.ui.components.AIBoxIcons.Swap, contentDescription = null, modifier = Modifier.size(20.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    onOpenModels()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("全局搜索所有会话") },
                                leadingIcon = {
                                    Icon(com.aibox.ui.components.AIBoxIcons.Globe, contentDescription = null, modifier = Modifier.size(20.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    onOpenSearch()
                                }
                            )
                            if (ui.mode == "ROLEPLAY") {
                                DropdownMenuItem(
                                    text = { Text("注入上下文预览") },
                                    leadingIcon = {
                                        Icon(com.aibox.ui.components.AIBoxIcons.Info, contentDescription = null, modifier = Modifier.size(20.dp))
                                    },
                                    onClick = {
                                        menuOpen = false
                                        contextPreviewOpen = true
                                    }
                                )
                                if (ui.characterGreetingAlternatives.size > 1 && ui.messages.none { it.role == "user" }) {
                                    DropdownMenuItem(
                                        text = { Text("换一条开场白（共 ${ui.characterGreetingAlternatives.size} 条）") },
                                        leadingIcon = {
                                            Icon(com.aibox.ui.components.AIBoxIcons.Edit, contentDescription = null, modifier = Modifier.size(20.dp))
                                        },
                                        onClick = {
                                            menuOpen = false
                                            vm.cycleRoleplayGreeting()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("退出角色扮演") },
                                    leadingIcon = {
                                        Icon(
                                            com.aibox.ui.components.AIBoxIcons.Close,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    },
                                    onClick = {
                                        menuOpen = false
                                        vm.resetToChat()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("保存为快捷方式") },
                                leadingIcon = {
                                    Icon(com.aibox.ui.components.AIBoxIcons.Save, contentDescription = null, modifier = Modifier.size(20.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    // 构造当前配置草稿 → 通过 ShortcutEditorLauncher 桥接给编辑器
                                    val draft = vm.buildShortcutDraft()
                                    ShortcutEditorLauncher.setPendingDraft(draft)
                                    onOpenShortcutEditor()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("清空工具调用历史") },
                                leadingIcon = {
                                    Icon(com.aibox.ui.components.AIBoxIcons.Trash, contentDescription = null, modifier = Modifier.size(20.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    vm.clearToolInvocations()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("清空对话") },
                                leadingIcon = {
                                    Icon(com.aibox.ui.components.AIBoxIcons.Trash, contentDescription = null, modifier = Modifier.size(20.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    clearOpen = true
                                }
                            )
                        }
                    }
                }
            )
        },
        // 底部 inset 交给 Composer 自己处理（ime ∪ navigationBars），
        // 否则 Scaffold 的导航栏留白会和 IME 叠加，在输入框和键盘之间多出一段空隙
        contentWindowInsets = WindowInsets.systemBars.only(
            WindowInsetsSides.Top + WindowInsetsSides.Horizontal
        ),
        snackbarHost = { SnackbarHost(snackbarHost) }
    ) { inner ->
        // 外层 Box：消息流铺满全屏并滚入顶栏与底部玻璃羽化区下方；底部控件栈作为兄弟节点叠在其上，
        // 与 glassSource 容器分离，避免 hazeChild 采到自身源导致重影。
        Box(
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    // 全页唯一 glassSource 挂在内容宿主外层：有消息与空态都采样同一模糊源
                    .glassSource(hazeState, glassMode != GLASS_OFF)
                    .alpha(contentProgress)
                    .offset(y = (18 * (1f - contentProgress)).dp)
            ) {
                when {
                    !ui.hasModel -> {
                        Box(
                            Modifier.fillMaxSize().padding(top = inner.calculateTopPadding(), bottom = bottomOverlayDp),
                            contentAlignment = Alignment.Center
                        ) {
                            EmptyModelState()
                        }
                    }
                    ui.messages.isEmpty() && ui.currentStream.isEmpty() && !ui.streaming -> {
                        EmptyChatState(
                            modifier = Modifier.fillMaxSize().padding(
                                top = inner.calculateTopPadding(),
                                bottom = bottomOverlayDp
                            ),
                            plan = greetingPlan,
                            onSuggestion = { vm.send(it) },
                            greeting = if (ui.mode == "ROLEPLAY") ui.characterGreeting else "",
                            characterName = if (ui.mode == "ROLEPLAY") ui.characterName else "",
                            characterEmoji = if (ui.mode == "ROLEPLAY") ui.characterEmoji else "",
                            personaName = if (ui.mode == "ROLEPLAY") ui.personaName else ""
                        )
                    }
                    else -> {
                        // 首屏基线：进会话后先记下当前已存在的消息，400ms 内异步补齐的历史消息也并入基线（不播飞入）。
                        val baselineKeys = androidx.compose.runtime.remember(ui.sessionId) {
                            androidx.compose.runtime.mutableStateOf<Set<String>?>(null)
                        }
                        LaunchedEffect(ui.sessionId) {
                            baselineKeys.value = visibleMessages.mapIndexed { i, m -> itemStableKey(m, i) }.toSet()
                            kotlinx.coroutines.delay(400)
                            val more = visibleMessages.mapIndexed { i, m -> itemStableKey(m, i) }
                            baselineKeys.value = (baselineKeys.value ?: emptySet()) + more
                        }
                        val consumedNewKeys = androidx.compose.runtime.remember(ui.sessionId) {
                            java.util.Collections.synchronizedSet(mutableSetOf<String>())
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            state = listState,
                            contentPadding = PaddingValues(
                                start = 20.dp,
                                end = 20.dp,
                                top = inner.calculateTopPadding() + 12.dp,
                                bottom = bottomOverlayDp + 20.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(if (ui.docStyle) 18.dp else 8.dp)
                        ) {
                            val lastAssistantIndex = visibleMessages.indexOfLast {
                                it.role == "assistant" && it.parts.none { p -> p.kind == MsgPart.KIND_ERROR }
                            }
                            itemsIndexed(
                                items = visibleMessages,
                                // 稳定 key：绝不拼 content 哈希（否则流式每 40ms 整条消息销毁重建，既闪烁又生硬）。
                                key = { index, m -> itemStableKey(m, index) }
                            ) { index, m ->
                                val mKey = itemStableKey(m, index)
                                val isFreshMessage = (baselineKeys.value?.let { base -> mKey !in base } == true) && !consumedNewKeys.contains(mKey)
                                val playEnter = isFreshMessage && !ui.reduceMotion
                                val playFadeOnly = isFreshMessage && ui.reduceMotion
                                val enterAlpha = androidx.compose.runtime.remember(mKey) {
                                    androidx.compose.animation.core.Animatable(if (playEnter || playFadeOnly) 0f else 1f)
                                }
                                val enterOffset = androidx.compose.runtime.remember(mKey) {
                                    androidx.compose.animation.core.Animatable(if (playEnter) 1f else 0f)
                                }
                                LaunchedEffect(mKey) {
                                    consumedNewKeys.add(mKey)
                                    if (playEnter) {
                                        kotlinx.coroutines.coroutineScope {
                                            launch {
                                                enterAlpha.animateTo(
                                                    1f,
                                                    androidx.compose.animation.core.tween(
                                                        com.aibox.ui.theme.MotionSpec.emphasisMs,
                                                        easing = com.aibox.ui.theme.MotionSpec.enterEasing
                                                    )
                                                )
                                            }
                                            launch {
                                                enterOffset.animateTo(
                                                    0f,
                                                    androidx.compose.animation.core.tween(
                                                        com.aibox.ui.theme.MotionSpec.emphasisMs,
                                                        easing = com.aibox.ui.theme.MotionSpec.enterEasing
                                                    )
                                                )
                                            }
                                        }
                                    } else if (playFadeOnly) {
                                        enterAlpha.animateTo(
                                            1f,
                                            androidx.compose.animation.core.tween(
                                                com.aibox.ui.theme.MotionSpec.shortMs,
                                                easing = com.aibox.ui.theme.MotionSpec.enterEasing
                                            )
                                        )
                                    } else if (enterAlpha.value != 1f) {
                                        enterAlpha.snapTo(1f)
                                        enterOffset.snapTo(0f)
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .graphicsLayer {
                                            alpha = enterAlpha.value
                                            // 减弱动态时只保留透明度淡入，不做位移
                                            translationY = if (ui.reduceMotion) 0f else enterOffset.value * 16.dp.toPx()
                                        }
                                ) {
                                MessageItem(
                                    m = m,
                                    docStyle = ui.docStyle,
                                    processMode = ui.processMode,
                                    processNarrationGroup = ui.processNarrationGroup,
                                    reduceMotion = ui.reduceMotion,
                                    showActions = !ui.streaming && index == lastAssistantIndex,
                                    highlight = findOpen && findQuery.isNotBlank() && index == currentFindIndex,
                                    animate = false,
                                    choicesEnabled = ui.choicesBeta && !ui.streaming && index == lastAssistantIndex,
                                    htmlPreview = ui.htmlPreview,
                                    onAskSelected = { text -> vm.send(text) },
                                    onTranslateSelected = { text ->
                                        com.aibox.ui.translate.TranslatePresetBridge.setText(text)
                                        onOpenTranslate()
                                    },
                                    onCopy = {
                                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                                as android.content.ClipboardManager
                                        cm.setPrimaryClip(android.content.ClipData.newPlainText("AIBox", m.content))
                                        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                                    },
                                    onRegenerate = if (ui.groupId == 0L && m.role == "assistant") {
                                        { vm.regenerate() }
                                    } else null,
                                    onRegenerateAt = if (ui.groupId == 0L && m.role == "assistant") {
                                        { vm.regenerateAt(m) }
                                    } else null,
                                    onDelete = { vm.deleteMessage(m) },
                                    onChoice = { vm.send(it) },
                                    onSwitchVersion = { vm.switchVersion(m, it) },
                                    onEdit = if (m.role == "user" && ui.groupId == 0L) {
                                        { editTarget = m; editText = m.content }
                                    } else null,
                                    onRetryFailure = { vm.retryFailure(m) },
                                    onOpenCloudModelEdit = onOpenCloudModelEdit,
                                    ttsReadEnabled = ttsReadEnabled,
                                    onContinueStopped = if (ui.groupId == 0L && !ui.streaming && m.role == "assistant" && m.parts.any { it.kind == MsgPart.KIND_STOP }) ({ vm.continueFromStopped(m) }) else null,
                                    roleplayMode = ui.mode == "ROLEPLAY",
                                    avatarUri = if (m.role == "user") ui.personaAvatarUri else if (ui.groupId != 0L) (m.speakerCharacterId?.let { ui.groupMembersInfo[it]?.avatarUri } ?: "") else ui.characterAvatarUri,
                                    avatarName = if (m.role == "user") ui.personaName else if (ui.groupId != 0L) (m.speakerCharacterId?.let { ui.groupMembersInfo[it]?.name } ?: "群成员") else ui.characterName
                                )
                                }
                            }
                            // 工具调用不再单独渲染第二份：时间线里的 MsgPart.tool
                            // 已经是唯一来源，额外的 ui.toolInvocations 列表会造成
                            // “同一张工具卡出现两次、且一直残留在最底部”的问题。
                            if (ui.currentStream.isNotEmpty() || ui.streamParts.isNotEmpty()) {
                                item(key = "stream") {
                                    MessageItem(
                                        m = ChatMessage(
                                            role = "assistant",
                                            content = ui.currentStream,
                                            sessionId = 0,
                                            parts = ui.streamParts
                                        ),
                                        docStyle = ui.docStyle,
                                        processMode = ui.processMode,
                                    processNarrationGroup = ui.processNarrationGroup,
                                        reduceMotion = ui.reduceMotion,
                                        showActions = false,
                                        animate = true,
                                        choicesEnabled = ui.choicesBeta,
                                        onChoice = { vm.send(it) },
                                        roleplayMode = ui.mode == "ROLEPLAY",
                                        avatarUri = if (ui.groupId != 0L) ui.activeSpeakerAvatar else ui.characterAvatarUri,
                                        avatarName = if (ui.groupId != 0L) ui.activeSpeakerName.ifBlank { "群成员" } else ui.characterName
                                    )
                                }
                            }
                            if (ui.streaming && ui.currentStream.isEmpty() && ui.streamParts.isEmpty()) {
                                item(key = "thinking") {
                                    if (ui.groupId != 0L && ui.activeSpeakerName.isNotBlank()) {
                                        Column(modifier = Modifier.padding(start = 14.dp, bottom = 6.dp)) {
                                            Text(
                                                "「" + ui.activeSpeakerName + "」正在输入…",
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            ThinkingIndicator(docStyle = ui.docStyle, reduceMotion = ui.reduceMotion)
                                        }
                                    } else {
                                        ThinkingIndicator(docStyle = ui.docStyle, reduceMotion = ui.reduceMotion)
                                    }
                                }
                            }
                            // 错误红条：推理失败 / 无可见输出时给出可读、可关闭的提示。
                            // 用 M3 语义色 errorContainer/onErrorContainer 自动适配深色/浅色模式。
                            ui.errorMessage?.let { err ->
                                item(key = "error") {
                                    ErrorBar(text = err, onDismiss = { vm.dismissError() })
                                }
                            }
                            val bgOtherSid = runBadges.keys.firstOrNull {
                                it != ui.sessionId && (runBadges[it] == "running" || runBadges[it] == "queued")
                            }
                            if (bgOtherSid != null) {
                                item(key = "bg_other_session_banner") {
                                    val state = runBadges[bgOtherSid]
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = if (state == "queued") "另一会话正在排队等待生成槽位" else "另一会话正在后台生成",
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(1f)
                                            )
                                            TextButton(onClick = { onOpenSessionById(bgOtherSid) }) {
                                                Text("查看", fontSize = 12.sp)
                                            }
                                            TextButton(onClick = { vm.stopSession(bgOtherSid) }) {
                                                Text("停止", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                            item(key = "bottom_spacer") { Spacer(Modifier.height(4.dp)) }
                        }
                    }
                }
            }

            // 底部悬浮层：玻璃背景铺满外层并延伸到屏幕底边（mask 渐隐上沿，底边无硬切）；
            // 前景输入栈按 ime ∪ navigationBars 较大值抬升，键盘弹出时不再与导航栏 inset 叠加，
            // 并保留 12dp 呼吸边距 + Composer 自身 10dp 底距，胶囊不再贴底。
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .dsProgressiveGlass(
                            hazeState,
                            MaterialTheme.colorScheme.background,
                            glassMode,
                            isTop = false
                        )
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { if (it.height > 0) bottomBarHeightPx = it.height }
                        .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                        .padding(bottom = 12.dp)
                ) {
                    if (showJumpDown && ui.hasModel) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(end = 18.dp, top = 8.dp, bottom = 2.dp),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .border(
                                        0.8.dp,
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                        CircleShape
                                    )
                                    .clickable {
                                        scope.launch {
                                            followBottom = true
                                            if (ui.reduceMotion) listState.scrollToItem(listItemCount - 1)
                                            else listState.animateScrollToItem(listItemCount - 1)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    com.aibox.ui.components.AIBoxIcons.ChevronDown,
                                    contentDescription = "回到最新消息",
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = ui.streaming,
                        enter = fadeIn(tween(com.aibox.ui.theme.MotionSpec.shortMs, easing = com.aibox.ui.theme.MotionSpec.enterEasing)),
                        exit = fadeOut(tween(com.aibox.ui.theme.MotionSpec.shortMs, easing = com.aibox.ui.theme.MotionSpec.enterEasing))
                    ) {
                        StatusPill(
                            tokensPerSecond = ui.tokensPerSecond,
                            contextUsed = ui.contextUsed,
                            contextMax = ui.contextMax,
                            backendName = ui.backendName,
                            thermalCelsius = ui.thermalCelsius,
                            skinCelsius = ui.skinCelsius,
                            thermalPercent = ui.thermalPercent
                        )
                    }

                    PowerNoticeBanner()

                    if (ui.cloudContextWindow > 0 && ui.cloudContextRatio >= 0.85f) {
                        val pct = (ui.cloudContextRatio * 100).toInt()
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                        ) {
                            Row(
                                Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    com.aibox.ui.components.AIBoxIcons.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "当前会话上下文已用约 $pct%，建议新开会话或精简历史",
                                    fontFamily = FontFamily.SansSerif,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { vm.newSession() }) {
                                    Text("新会话", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    Composer(
                        micEnabled = voiceInputEnabled,
                        streaming = ui.streaming,
                        enabled = ui.hasModel,
                        attachments = ui.pendingAttachments,
                        onRemoveAttachment = vm::removePendingAttachment,
                        onSend = { txt -> vm.send(txt); keyboard?.hide() },
                        onStop = { vm.stop() },
                        onOpenPlus = {
                            keyboard?.hide()
                            sheetOpen = true
                        },
                        onMic = requestMic,
                        voiceText = voiceText,
                        onVoiceConsumed = { voiceText = null },
                        enterToSend = ui.enterToSend,
                        modelName = ui.modelName,
                        thinkingLevel = ui.thinkingLevel,
                        onThinkingChange = { vm.setThinkingLevel(it) },
                        onOpenModels = onOpenModels,
                        modifier = Modifier.graphicsLayer {
                            alpha = composerProgress
                            translationY = (1f - composerProgress) * 26f
                        }
                    )
                }
            }
        }
    }


    if (clearOpen) {
        AlertDialog(
            onDismissRequest = { clearOpen = false },
            title = { Text("清空对话？") },
            text = { Text("当前对话的 ${ui.messages.size} 条消息将被全部清空。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearMessages()
                    clearOpen = false
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { clearOpen = false }) { Text("取消") }
            }
        )
    }

    // 编辑用户消息：保存后旧内容进入版本历史
    editTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { editTarget = null },
            title = { Text("编辑消息") },
            text = {
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 8
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.editMessage(target, editText)
                    editTarget = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editTarget = null }) { Text("取消") }
            }
        )
    }

    // B6 工具调用 UI: 高级工具执行前弹确认 dialog
    ui.pendingToolConfirmation?.let { pending ->
        ToolConfirmDialog(
            pending = pending,
            onConfirm = { vm.confirmToolInvocation() },
            onDeny = { vm.denyToolInvocation() },
            onAlwaysAllow = { vm.alwaysAllowTool() }
        )
    }

    // user_choice：模型请求用户选择 / 补充
    ui.pendingUserChoice?.let { pending ->
        UserChoiceDialog(
            pending = pending,
            onSubmit = { vm.submitUserChoice(it) },
            onCancel = { vm.cancelUserChoice() }
        )
    }

    // ===== 加号菜单：附件三宫格 + 4 行本轮设置（原过程显示/角色/MCP/工具开关收进「工具」二级面板） =====
    if (sheetOpen) {
        val mountedSkillCount = remember(sheetOpen, skillSheetOpen) {
            runCatching { vm.getMountedSkills().size }.getOrDefault(0)
        }
        AIBoxSheet(
            onDismiss = { sheetOpen = false },
            title = "添加到对话"
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SheetAttachTile(
                    icon = com.aibox.ui.components.AIBoxIcons.Camera,
                    label = "拍照",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        sheetOpen = false
                        launchCamera()
                    }
                )
                SheetAttachTile(
                    icon = com.aibox.ui.components.AIBoxIcons.Image,
                    label = "照片",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        sheetOpen = false
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )
                SheetAttachTile(
                    icon = com.aibox.ui.components.AIBoxIcons.Attach,
                    label = "文件",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        sheetOpen = false
                        filePicker.launch(arrayOf("*/*"))
                    }
                )
            }
            Spacer(Modifier.height(8.dp))
            SheetSettingRow(
                icon = com.aibox.ui.components.AIBoxIcons.Globe,
                title = "联网",
                value = networkMode.label,
                onClick = { networkDialog = true }
            )
            SheetSettingRow(
                icon = com.aibox.ui.components.AIBoxIcons.Bulb,
                title = "思考",
                value = when (ui.thinkingLevel) {
                    "off" -> "关闭"
                    "low" -> "低"
                    "high" -> "高"
                    else -> "中"
                },
                onClick = { thinkingDialog = true }
            )
            SheetSettingRow(
                icon = com.aibox.ui.components.AIBoxIcons.Wrench,
                title = "工具",
                value = "已启用 ${enabledTools.size} 个",
                onClick = {
                    sheetOpen = false
                    toolHubOpen = true
                }
            )
            SheetSettingRow(
                icon = com.aibox.ui.components.AIBoxIcons.Book,
                title = "技能",
                value = when {
                    ui.mode == "ROLEPLAY" -> "角色会话不注入"
                    mountedSkillCount > 0 -> "已挂 $mountedSkillCount 个"
                    else -> "未挂载"
                },
                onClick = {
                    sheetOpen = false
                    skillSheetOpen = true
                }
            )
            Spacer(Modifier.height(16.dp))
        }
    }

    // 工具二级面板：收纳加号主面板移出的工具开关、过程显示、角色与身份、MCP，原有功能一个不丢
    if (toolHubOpen) {
        AIBoxSheet(
            onDismiss = { toolHubOpen = false },
            title = "工具与对话过程"
        ) {
            SheetActionRow(
                icon = com.aibox.ui.components.AIBoxIcons.Wrench,
                title = "工具开关与调用设置",
                subtitle = "已启用 ${enabledTools.size} 个工具，管理工具权限与参数",
                onClick = {
                    toolHubOpen = false
                    onOpenToolSettings()
                }
            )
            SheetActionRow(
                icon = com.aibox.ui.components.AIBoxIcons.Chip,
                title = "过程显示",
                subtitle = "当前：" + when (ui.processMode) {
                    "expanded" -> "保持展开"
                    "minimal" -> "仅显示结果"
                    else -> "完成后收起"
                },
                onClick = {
                    toolHubOpen = false
                    processDialog = true
                }
            )
            SheetActionRow(
                icon = com.aibox.ui.components.AIBoxIcons.Bulb,
                title = "角色扮演与我的身份",
                subtitle = if (ui.mode == "ROLEPLAY") "当前角色：${ui.characterName} · 当前身份：${ui.personaName.ifBlank { "未设置" }} · 点击切换" else "选择角色、编辑我的人设与设定",
                onClick = {
                    toolHubOpen = false
                    if (ui.mode == "ROLEPLAY") roleplaySheetOpen = true else onOpenRoleplay()
                }
            )
            SheetActionRow(
                icon = com.aibox.ui.components.AIBoxIcons.Hub,
                title = "MCP 服务器",
                subtitle = "连接远程 MCP 工具服务器（Streamable HTTP / SSE）",
                onClick = {
                    toolHubOpen = false
                    onOpenMcp()
                }
            )
            Spacer(Modifier.height(16.dp))
        }
    }

    // 思考档位 / 联网模式：从 AlertDialog 迁入统一 AIBoxSheet（面板层级：就地完成的一件小事）
    if (processDialog) {
        AIBoxSheet(
            onDismiss = { processDialog = false },
            title = "过程与工具显示",
            actions = {
                TextButton(onClick = { processDialog = false }) { Text("完成") }
            }
        ) {
            listOf(
                "auto" to "完成后收起（推荐）",
                "expanded" to "保持展开（适合看调试过程）",
                "minimal" to "仅显示结果（保留未恢复失败提示）"
            ).forEach { (id, label) ->
                SheetRadioRow(
                    label = label,
                    selected = ui.processMode == id,
                    onClick = { vm.setProcessDisplayMode(id) }
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("短碎话归入过程导轨", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                    Text("默认关闭。开启后，夹在两个过程之间的短句（80 字内、单行、非标题）收进导轨小横线；最后活动后的正文始终留在正文流。", fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                androidx.compose.material3.Switch(
                    checked = ui.processNarrationGroup,
                    onCheckedChange = { vm.setProcessNarrationGroup(it) }
                )
            }
            Text(
                "默认模型的过渡说明原样保留在正文里；工具失败没有被后续重试恢复时，过程会自动展开到出错位置。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
            )
            Spacer(Modifier.height(12.dp))
        }
    }

    if (thinkingDialog) {
        AIBoxSheet(
            onDismiss = { thinkingDialog = false },
            title = "思考",
            actions = {
                TextButton(onClick = { thinkingDialog = false }) { Text("完成") }
            }
        ) {
            listOf("off" to "关闭", "low" to "低", "medium" to "中", "high" to "高")
                .forEach { (id, label) ->
                    SheetRadioRow(
                        label = label,
                        selected = ui.thinkingLevel == id,
                        onClick = {
                            vm.setThinkingLevel(id)
                            thinkingDialog = false
                        }
                    )
                }
        }
    }

    if (roleplaySheetOpen) {
        val roleplayPersonas by vm.roleplayPersonas.collectAsStateWithLifecycle()
        AIBoxSheet(
            onDismiss = { roleplaySheetOpen = false },
            title = "角色扮演 · ${ui.characterName}",
            actions = {
                TextButton(onClick = { roleplaySheetOpen = false }) { Text("完成") }
            }
        ) {
            Text(
                "我的身份（切换后立即作用于当前会话上下文）",
                fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
            if (roleplayPersonas.isEmpty()) {
                Text("暂无身份，点击下方「管理角色与身份」新建", fontFamily = FontFamily.SansSerif, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            }
            roleplayPersonas.forEach { p ->
                SheetRadioRow(
                    label = p.name + if (p.description.isNotBlank()) " · ${p.description.take(18)}" else "",
                    selected = p.name == ui.personaName,
                    onClick = { vm.switchRoleplayPersona(p.id) }
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            SheetActionRow(
                icon = com.aibox.ui.components.AIBoxIcons.Edit,
                title = "管理角色与编辑我的身份",
                subtitle = "进入角色扮演页内全屏编辑器",
                onClick = {
                    roleplaySheetOpen = false
                    onOpenRoleplay()
                }
            )
            if (ui.characterGreetingAlternatives.size > 1) {
                SheetActionRow(
                    icon = com.aibox.ui.components.AIBoxIcons.Edit,
                    title = "换一条开场白",
                    subtitle = if (ui.messages.any { it.role == "user" }) "已开始正式对话，为保证剧情连贯不再替换开场白" else "当前第 ${ui.greetingIndex + 1} / ${ui.characterGreetingAlternatives.size} 条，点击切换下一条",
                    onClick = { vm.cycleRoleplayGreeting() }
                )
            }
            SheetActionRow(
                icon = com.aibox.ui.components.AIBoxIcons.Info,
                title = "本轮注入上下文预览",
                subtitle = "查看本轮实际注入的角色设定、总记忆、角色记忆与世界书命中",
                onClick = {
                    roleplaySheetOpen = false
                    contextPreviewOpen = true
                }
            )
            SheetActionRow(
                icon = com.aibox.ui.components.AIBoxIcons.Close,
                title = "退出角色扮演",
                subtitle = "回到普通对话（历史会话保留）",
                onClick = {
                    roleplaySheetOpen = false
                    vm.resetToChat()
                }
            )
            Spacer(Modifier.height(16.dp))
        }
    }

    if (contextPreviewOpen) {
        val context = LocalContext.current
        var previewText by remember { mutableStateOf("正在读取本轮注入上下文…") }
        androidx.compose.runtime.LaunchedEffect(contextPreviewOpen) {
            previewText = vm.buildContextPreviewNow()
        }
        AIBoxSheet(onDismiss = { contextPreviewOpen = false }, title = "本轮注入上下文预览") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    androidx.compose.material3.OutlinedButton(onClick = {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("AIBox Context Preview", previewText))
                        Toast.makeText(context, "已复制注入预览", Toast.LENGTH_SHORT).show()
                    }) { Text("复制全文", fontSize = 12.sp) }
                    TextButton(onClick = { contextPreviewOpen = false }) { Text("关闭") }
                }
                Text(previewText, fontSize = 12.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }

    if (skillSheetOpen) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val skillMgr = remember { com.aibox.domain.skill.SkillProvider.manager(context) }
        val allSkills by skillMgr.skills.collectAsStateWithLifecycle()
        var mounted by remember { mutableStateOf(vm.getMountedSkills()) }
        LaunchedEffect(Unit) { skillMgr.refresh() }
        AIBoxSheet(
            onDismiss = { skillSheetOpen = false },
            title = "技能（Skill）挂载到本次对话",
            actions = {
                TextButton(onClick = { skillSheetOpen = false }) { Text("完成") }
            }
        ) {
            Text(
                if (ui.mode == "ROLEPLAY") "当前是角色扮演会话，为保持人设纯粹不会向模型注入技能内容。" else "已勾选的技能正文会在每轮直接注入上下文（无需模型再判断）；未挂载的已启用技能会出现在索引里供 skill_load 按需读取。",
                fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            if (allSkills.isEmpty()) {
                Text("暂无技能，点击下方「管理技能库」新建或导入 SKILL.md。", fontSize = 13.sp)
            }
            allSkills.forEach { s ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(s.description, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                    }
                    Checkbox(
                        checked = s.slug in mounted,
                        enabled = s.enabled && ui.mode != "ROLEPLAY",
                        onCheckedChange = { checked ->
                            vm.setSkillMounted(s.slug, checked)
                            mounted = vm.getMountedSkills()
                        }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { skillSheetOpen = false; onOpenSkills() }) {
                    Text("管理技能库（导入 / 新建）", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }

    if (networkDialog) {
        val networkScopeHint by vm.networkScopeHint.collectAsStateWithLifecycle()
        AIBoxSheet(
            onDismiss = { networkDialog = false },
            title = "联网",
            actions = {
                TextButton(onClick = { networkDialog = false }) { Text("完成") }
            }
        ) {
            Text(
                "供应商联网搜索（API 原生）",
                fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
            if (networkUiInfo.nativeSupported) {
                com.aibox.ui.models.WebSearchDialectSelector(
                    selected = networkUiInfo.webSearchDialect,
                    onSelect = { vm.setWebSearchDialect(it) },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                )
                if (networkUiInfo.nativeSupportsUrl) {
                    SheetRadioRow(
                        label = "开启供应商联网 · 搜索 + 阅读链接",
                        selected = networkUiInfo.nativeSearchEnabled,
                        onClick = {
                            vm.setNativeWebSearch(true)
                            networkDialog = false
                        }
                    )
                    SheetRadioRow(
                        label = "仅阅读链接（不主动搜索）",
                        selected = !networkUiInfo.nativeSearchEnabled && networkUiInfo.nativeUrlEnabled,
                        onClick = {
                            vm.setDeepSeekNativeReadOnly()
                            networkDialog = false
                        }
                    )
                    Text(
                        "DeepSeek 官方限制：原生联网/阅读开启时不混用本地自定义工具；如需边用本地工具边联网请用下方 APP 联网搜索。",
                        fontFamily = FontFamily.SansSerif, fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
                    )
                } else {
                    SheetRadioRow(
                        label = "开启供应商联网 · ${networkUiInfo.nativeLabel.ifBlank { "API 原生搜索" }}",
                        selected = networkUiInfo.nativeEnabled,
                        onClick = {
                            vm.setNativeWebSearch(true)
                            networkDialog = false
                        }
                    )
                    SheetRadioRow(
                        label = "关闭供应商联网",
                        selected = !networkUiInfo.nativeEnabled,
                        onClick = {
                            vm.setNativeWebSearch(false)
                            networkDialog = false
                        }
                    )
                }
                if (networkUiInfo.nativeBilling.isNotBlank()) {
                    Text(networkUiInfo.nativeBilling, fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp))
                }
            } else {
                Text(
                    "供应商联网搜索由云端 API 服务端执行，当前为本地模型。使用云端模型时任意供应商均可开启；本地模型请用下方 APP 联网搜索。",
                    fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Text(
                "APP 联网搜索（本地工具通道） · 引擎：${networkUiInfo.appEngineLabel}",
                fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
            listOf(
                com.aibox.domain.tool.NetworkMode.OFF to "离线（关闭搜索与网页读取）",
                com.aibox.domain.tool.NetworkMode.READ to "仅链接（只读取你给的网页）",
                com.aibox.domain.tool.NetworkMode.SEARCH to "可搜索（主动搜索并读链接）"
            ).forEach { (mode, label) ->
                SheetRadioRow(
                    label = label,
                    selected = !networkUiInfo.nativeEnabled && networkMode == mode,
                    onClick = {
                        vm.setNetworkMode(mode)
                        networkDialog = false
                    }
                )
            }
            Text(
                text = networkScopeHint,
                fontFamily = FontFamily.SansSerif,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
            )
        }
    }
}


@Composable
private fun TopBarCircleButton(
    icon: ImageVector,
    desc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) = com.aibox.ui.ds.DsTopBarButton(
    icon = icon, desc = desc, onClick = onClick, modifier = modifier
)

/** 底部面板里的「设置项」行：标题 + 当前值 + 箭头。 */
@Composable
private fun SheetSettingRow(
    icon: ImageVector,
    title: String,
    value: String,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(16.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Icon(
            com.aibox.ui.components.AIBoxIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
}

/** 加号面板顶部附件三宫格：圆角纸感小方块 + 单色线性图标 + 短标签。 */
@Composable
private fun SheetAttachTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.height(6.dp))
            Text(label, fontFamily = FontFamily.SansSerif, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** 底部面板里的「动作」行：图标 + 标题 + 副标题，和添加模型面板一致。 */
@Composable
private fun SheetActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.size(40.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SheetRadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * user_choice 交互面板：单选 / 多选 / 文字回答，可附带补充说明。
 */
@Composable
private fun UserChoiceDialog(
    pending: com.aibox.ui.tool.PendingUserChoice,
    onSubmit: (com.aibox.domain.tool.UserChoiceAnswer) -> Unit,
    onCancel: () -> Unit
) {
    val req = pending.request
    var selected by remember(pending.invocationId) { mutableStateOf(emptySet<String>()) }
    var text by remember(pending.invocationId) { mutableStateOf("") }
    val needsText = req.mode == com.aibox.domain.tool.ChoiceMode.TEXT
    val canSubmit = selected.isNotEmpty() || text.isNotBlank()

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(req.question) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (req.options.isNotEmpty()) {
                    req.options.forEach { option ->
                        FilterChip(
                            selected = option in selected,
                            onClick = {
                                selected = when (req.mode) {
                                    com.aibox.domain.tool.ChoiceMode.MULTIPLE ->
                                        if (option in selected) selected - option else selected + option
                                    else -> if (option in selected) emptySet() else setOf(option)
                                }
                            },
                            label = { Text(option) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                if (needsText || req.allowExtra) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(
                                req.extraHint.ifBlank {
                                    if (needsText) "输入你的回答" else "补充说明（可选）"
                                }
                            )
                        },
                        minLines = 1,
                        maxLines = 4
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit,
                onClick = {
                    onSubmit(
                        com.aibox.domain.tool.UserChoiceAnswer(
                            selected = selected.toList(),
                            text = text.trim()
                        )
                    )
                }
            ) { Text("发送回答") }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text("取消") }
        }
    )
}

@Composable
private fun ThermalPill(percent: Int) {
    // percent < 0 表示未读到温度，显示 "—" 而不是误导性的 "0%"
    if (percent < 0) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.small
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    com.aibox.ui.components.AIBoxIcons.Thermometer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    "—",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }
    val color = when {
        percent >= 85 -> MaterialTheme.colorScheme.error
        percent >= 70 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    val containerColor = when {
        percent >= 85 -> MaterialTheme.colorScheme.errorContainer
        percent >= 70 -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.small
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                com.aibox.ui.components.AIBoxIcons.Thermometer,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(14.dp)
            )
            Text(
                "$percent%",
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/**
 * 顶栏的思考档位胶囊：点击切换 关 / 低 / 中 / 高。
 * 本地模型按 chat template 注入 /no_think；云端按供应商下发 thinking / enable_thinking / reasoning_effort。
 */
@Composable
private fun ThinkingPill(level: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = when (level) {
        "off" -> "思考关"
        "low" -> "思考·低"
        "medium" -> "思考·中"
        "high" -> "思考·高"
        else -> "思考"
    }
    val active = level != "off"
    Box {
        Surface(
            shape = CircleShape,
            color = if (active) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.clickable { open = true }
        ) {
            Row(
                Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    com.aibox.ui.components.AIBoxIcons.Bulb,
                    contentDescription = "思考强度",
                    modifier = Modifier.size(14.dp),
                    tint = if (active) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = if (active) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf("off" to "关闭", "low" to "低", "medium" to "中", "high" to "高").forEach { (id, name) ->
                DropdownMenuItem(
                    text = { Text("思考 · $name") },
                    leadingIcon = {
                        if (level == id) {
                            Icon(
                                com.aibox.ui.components.AIBoxIcons.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Spacer(Modifier.size(18.dp))
                        }
                    },
                    onClick = {
                        open = false
                        onChange(id)
                    }
                )
            }
        }
    }
}

/** 生成中的运行状态胶囊：贴在手感区上方，不占常驻空间。 */
@Composable
private fun StatusPill(
    tokensPerSecond: Float,
    contextUsed: Int,
    contextMax: Int,
    backendName: String,
    thermalCelsius: Double = -1.0,
    skinCelsius: Double = -1.0,
    thermalPercent: Int = -1
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.Center
    ) {
        // 轻玻璃悬浮层：半透明 + hairline 描边，浮在输入区上方的唯一"玻璃"用法
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
            shape = CircleShape,
            border = BorderStroke(1.dp, hairlineBrush())
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    backendName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (tokensPerSecond > 0f) {
                    Dot()
                    // 仪表数字：连续插值不跳变 + 等宽数字不抖动——控制台质感的关键细节
                    val smoothTps by animateFloatAsState(
                        targetValue = tokensPerSecond,
                        animationSpec = tween(300),
                        label = "tpsSmooth"
                    )
                    Text(
                        "%.1f t/s".format(smoothTps),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (contextMax > 0) {
                    Dot()
                    Text(
                        "${formatCtx(contextUsed)}/${formatCtx(contextMax)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // 体感优先：有 skin 热区读数时显示七档文案，读不到回退结温数值，再回退热档位。
                val feelTemp = if (skinCelsius > 0) skinCelsius else thermalCelsius
                if (feelTemp > 0) {
                    val feel = skinFeel(feelTemp)
                    Dot()
                    Text(
                        // 有体感读数时“文案 + 数值”，只有结温时仅数值（避免把结温说成体感）
                        if (skinCelsius > 0) "${feel.label} · %.1f°C".format(feelTemp)
                        else "%.1f°C".format(feelTemp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (feel.severity >= 5) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (thermalPercent >= 0) {
                    // 只有离散热档位、没有真实温度时，显示档位而不是伪造的摄氏度
                    Dot()
                    Text(
                        thermalLevelLabel(thermalPercent),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (thermalPercent >= 65) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** 只有离散热档位时的文案（避免把百分比当成温度显示）。 */
private fun thermalLevelLabel(pct: Int): String = when {
    pct < 25 -> "凉爽"
    pct < 50 -> "常温"
    pct < 70 -> "偏热"
    pct < 88 -> "发烫"
    else -> "过热"
}

@Composable
private fun Dot() {
    Box(
        Modifier
            .size(3.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.outline)
    )
}

@Composable
private fun EmptyModelState() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    com.aibox.ui.components.AIBoxIcons.Mask,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(48.dp)
                )
            }
            Text(
                "尚未加载模型",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                "请到「模型」页加载已下载的 gguf，或下载推荐模型",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val ctx = LocalContext.current
            Button(onClick = {
                Toast.makeText(ctx, "请到「模型」页加载", Toast.LENGTH_SHORT).show()
            }) {
                Icon(com.aibox.ui.components.AIBoxIcons.Swap, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("前往模型管理")
            }
        }
    }
}

/**
 * 空会话：左对齐动态问候 + 靠左建议（2026-12-24）。
 *
 * 与消息流共用同一条 20dp 左基线、从顶部起始，去掉中央图标与居中排布——
 * 空态即"对话的第一条内容"，发出第一句时只是往下续，不发生页面跳变。
 * 问候与建议来自 [GreetingPlan]（节日 / 时段 / 周末 / 使用情况混排），标点按语气：
 * 逗号等你接，句号带主张。角色扮演会话保留角色开场白与角色向建议。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmptyChatState(
    modifier: Modifier = Modifier,
    plan: GreetingPlan,
    onSuggestion: (String) -> Unit,
    greeting: String = "",
    characterName: String = "",
    characterEmoji: String = "",
    personaName: String = ""
) {
    val suggestions = remember(characterName, plan.chatSuggestions) {
        if (characterName.isNotBlank()) {
            listOf("你好呀", "我们聊聊吧", "今天过得怎么样？")
        } else {
            plan.chatSuggestions
        }
    }
    val roleSubtitle = if (characterName.isNotBlank()) {
        buildString {
            append("正在扮演 $characterName")
            if (personaName.isNotBlank()) append(" · 你是 $personaName")
        }
    } else ""

    Column(
        // 暖色氛围光：空态是全屏唯一"无内容区域"，也是 AIBox 唯一的色彩签名
        modifier = modifier
            .ambientWarmGlow()
            .padding(start = DesignTokens.spacing20, end = DesignTokens.spacing20, top = 28.dp),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.Top
    ) {
        if (greeting.isNotBlank()) {
            // 角色扮演：角色的开场白就是对话第一条消息，靠左自然接续
            if (characterEmoji.isNotBlank()) {
                Text(characterEmoji, style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(6.dp))
            }
            Text(
                greeting,
                style = Type.headingMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold
            )
            if (roleSubtitle.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    roleSubtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Text(
                plan.headline,
                style = Type.headingMedium,
                fontFamily = com.aibox.ui.theme.LocalReadingFontFamily.current,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                plan.followUp,
                style = Type.titleMedium,
                fontFamily = com.aibox.ui.theme.LocalReadingFontFamily.current,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(32.dp))
        // 建议：与问候同一条左基线的一列可点句子，轻行式，不用按钮壳
        suggestions.forEach { s ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(squircleShape(10.dp))
                    .clickable(onClick = { onSuggestion(s) })
                    .padding(horizontal = DesignTokens.spacing8, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(16.dp)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
                )
                Spacer(Modifier.width(DesignTokens.spacing12))
                Text(
                    text = s,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/**
 * 会话内联「具体报错卡」（v21 纸感适配，随消息持久化，重进会话仍可见）。
 *
 * 展示：人话结论 + 供应商原话 + 针对性建议 + 底部操作（重试 / 复制脱敏报错 / 展开详情 / 去检查 Key）。
 */
@Composable
private fun FailureCard(
    info: com.aibox.data.model.FailureInfo,
    onRetry: (() -> Unit)?,
    onOpenCloudModelEdit: (Long) -> Unit
) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.error

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            accent.copy(alpha = 0.30f)
        )
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = com.aibox.ui.components.AIBoxIcons.ErrorCircle,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = info.headline(),
                    fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }

            if (info.providerMessage.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = info.providerMessage,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (expanded) Int.MAX_VALUE else 5,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val metaParts = listOfNotNull(
                info.model.takeIf { it.isNotBlank() },
                info.host.takeIf { it.isNotBlank() },
                info.retryAfterSec.takeIf { it > 0L }?.let { "约 ${it}s 后可重试" }
            )
            if (metaParts.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = metaParts.joinToString("  ·  "),
                    fontSize = 11.5.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (info.suggestion.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = info.suggestion,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (expanded && info.rawDetail.isNotBlank() && info.rawDetail != info.providerMessage) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = info.rawDetail,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (onRetry != null) {
                    TextButton(
                        onClick = onRetry,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) {
                        Text(
                            if (info.retryAfterSec > 0L) "立即重试" else "重试",
                            fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("AIBox 报错诊断", info.diagnosticText()))
                        Toast.makeText(context, "已复制报错诊断（已脱敏 Key）", Toast.LENGTH_SHORT).show()
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                ) {
                    Text(
                        "复制报错",
                        fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                ) {
                    Text(
                        if (expanded) "收起" else "详情",
                        fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (info.kind == com.aibox.data.model.FailureInfo.Kind.AUTH ||
                    info.kind == com.aibox.data.model.FailureInfo.Kind.NOT_CONFIGURED
                ) {
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = { onOpenCloudModelEdit(info.profileId) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text(
                            "去检查 Key ›",
                            fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

/**
 * 聊天流内的错误红条。
 *
 * 用 M3 语义色 errorContainer / onErrorContainer，深色与浅色主题自动适配。
 * 持久展示直到用户下一次发送（errorMessage 被清空）或手动点 × 关闭，
 * 避免 Snackbar 一闪而过让用户只看到「模型没有输出可见文本」却不知原因。
 */
@Composable
private fun ErrorBar(text: String, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        shape = squircleShape(10.dp)
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "!",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.15f)),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    com.aibox.ui.components.AIBoxIcons.Close,
                    contentDescription = "关闭错误提示",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun ThinkingIndicator(docStyle: Boolean, reduceMotion: Boolean = false) {
    ProcessIdleThinkingRow(reduceMotion = reduceMotion, docStyle = docStyle)
}

/**
 * 单条消息。
 *
 * - [docStyle] = true：用户右侧浅色气泡，助手无气泡纯文本
 * - [docStyle] = false：双方气泡
 * - 长按任意消息弹出 复制 / 重新生成 / 删除
 * - 最后一条助手消息在非生成状态下常驻一行小操作图标
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MessageItem(
    m: ChatMessage,
    docStyle: Boolean,
    processMode: String = "auto",
    processNarrationGroup: Boolean = false,
    showActions: Boolean,
    animate: Boolean = false,
    reduceMotion: Boolean = false,
    choicesEnabled: Boolean = true,
    htmlPreview: Boolean = false,
    highlight: Boolean = false,
    onCopy: () -> Unit = {},
    onAskSelected: (String) -> Unit = {},
    onTranslateSelected: (String) -> Unit = {},
    onRegenerate: (() -> Unit)? = null,
    onRegenerateAt: (() -> Unit)? = null,
    onDelete: () -> Unit = {},
    onChoice: (String) -> Unit = {},
    onAskTerm: ((String, String) -> Unit)? = null,
    onSwitchVersion: (Int) -> Unit = {},
    onEdit: (() -> Unit)? = null,
    onRetryFailure: (() -> Unit)? = null,
    onOpenCloudModelEdit: (Long) -> Unit = {},
    ttsReadEnabled: Boolean = true,
    onContinueStopped: (() -> Unit)? = null,
    roleplayMode: Boolean = false,
    avatarUri: String = "",
    avatarName: String = ""
) {
    val isUser = m.role == "user"
    var menuOpen by remember { mutableStateOf(false) }
    var selectTextOpen by remember { mutableStateOf(false) }

    val ttsScope = androidx.compose.runtime.rememberCoroutineScope()
    val ttsContext = LocalContext.current
    var activeTtsSession by remember { mutableStateOf<com.aibox.domain.audio.TtsSession?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            runCatching { activeTtsSession?.stop() }
            activeTtsSession = null
        }
    }
    val onSpeak: () -> Unit = {
        val running = activeTtsSession
        if (running != null) {
            running.stop()
            activeTtsSession = null
            Toast.makeText(ttsContext, "已停止朗读", Toast.LENGTH_SHORT).show()
        } else {
            val clean = m.content
                .replace(Regex("(?s)<!--think-->.*?<!--/think-->"), " ")
                .replace(Regex("<!--.*?-->"), " ")
                .replace(Regex("[#*`_>]"), "")
                .trim()
                .take(2500)
            if (clean.isBlank()) {
                Toast.makeText(ttsContext, "这条消息没有可朗读的正文", Toast.LENGTH_SHORT).show()
            } else {
                val provider = AIBoxApp.instance.container.audioProviderRegistry.getDefaultTtsProvider()
                if (provider == null) {
                    Toast.makeText(ttsContext, "系统语音不可用，请选其他引擎", Toast.LENGTH_SHORT).show()
                } else {
                    ttsScope.launch {
                        val outcome = provider.startSynthesis(
                            com.aibox.domain.audio.TtsConfig(
                                text = clean,
                                language = if (clean.any { it.code in 0x4E00..0x9FFF }) "zh-CN" else "en-US"
                            )
                        )
                        val session = outcome.getOrNull()
                        if (session == null) {
                            Toast.makeText(
                                ttsContext,
                                outcome.reasonOrNull() ?: "系统语音不可用，请选其他引擎",
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            activeTtsSession = session
                            var failedMsg: String? = null
                            try {
                                kotlinx.coroutines.withTimeoutOrNull(180_000L) {
                                    session.progress.collect { ev ->
                                        if (ev is com.aibox.domain.audio.TtsProgress.Failed) failedMsg = ev.reason
                                    }
                                }
                            } finally {
                                activeTtsSession = null
                            }
                            if (failedMsg != null) {
                                Toast.makeText(ttsContext, "朗读失败：$failedMsg", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }
    }
    // 释义面板：点击虚线词后从底部弹出（统一 AIBoxSheet）
    var expandedTerm by remember { mutableStateOf<Pair<String, String>?>(null) }
    val handleAskTerm: (String, String) -> Unit = { term, gloss ->
        expandedTerm = term to gloss
    }
    // 自定义回答面板：选项下面的「其他…自己输入」走同款底部面板，输入框不常驻。
    var customChoiceOpen by remember { mutableStateOf(false) }
    var customChoiceText by remember { mutableStateOf("") }
    // 结构化时间线；旧消息没有 parts 时按正文解析（思考 / 工具标记）
    val parts = remember(m.content, m.parts) {
        if (m.parts.isNotEmpty()) m.parts else parseTimeline(m.content)
    }

    val longPress = Modifier.combinedClickable(
        onClick = {},
        onLongClick = { menuOpen = true }
    )

    val highlightModifier = if (highlight) {
        Modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), MaterialTheme.shapes.medium)
            .padding(horizontal = 4.dp, vertical = 2.dp)
    } else Modifier

    Column(Modifier.fillMaxWidth().then(highlightModifier)) {
        Box(Modifier.fillMaxWidth()) {
            when {
            // 用户：左右都靠右的浅色气泡
            isUser -> {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.Top
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = squircleBubbleShape(18.dp, 5.dp, tailAtEnd = true),
                        modifier = Modifier
                            .widthIn(max = 340.dp)
                            .then(longPress)
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            MessageAttachments(
                                m.attachments,
                                Modifier.padding(bottom = if (m.content.isBlank()) 0.dp else 8.dp)
                            )
                            if (m.content.isNotBlank()) {
                                // 字号与 AI 正文统一（16sp），身份靠气泡底色 + 文字 85% 透明度区分，
                                // 不再用小一号的字表达"用户说的话"（双方是平等对话，不是主从）
                                Text(
                                    m.content,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.bodyLarge,
                                    lineHeight = 24.sp
                                )
                            }
                        }
                    }
                    if (roleplayMode) {
                        androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                        com.aibox.ui.roleplay.RoleplayCircleAvatar(avatarUri, avatarName.ifBlank { "我" }, size = 32.dp)
                    }
                }
            }

            // 助手 + 文档流：无气泡
            docStyle -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(longPress)
                ) {
                    if (roleplayMode) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                            com.aibox.ui.roleplay.RoleplayCircleAvatar(avatarUri, avatarName, size = 28.dp)
                            Text(avatarName, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    AssistantParts(
                        parts = parts,
                        streaming = animate,
                        reduceMotion = reduceMotion,
                        onChoice = onChoice,
                        onCustomChoice = { customChoiceOpen = true },
                        onAskTerm = handleAskTerm,
                        choicesEnabled = choicesEnabled,
                        htmlPreview = htmlPreview,
                        processMode = processMode,
                        processNarrationGroup = processNarrationGroup,
                        onRetryFailure = onRetryFailure,
                        onOpenCloudModelEdit = onOpenCloudModelEdit
                    )
                }
            }

            // 助手 + 气泡：过程与图片移出气泡全宽展示，只有正文段落放在气泡里
            else -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(longPress)
                ) {
                    if (roleplayMode) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                            com.aibox.ui.roleplay.RoleplayCircleAvatar(avatarUri, avatarName, size = 28.dp)
                            Text(avatarName, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    AssistantParts(
                        parts = parts,
                        streaming = animate,
                        reduceMotion = reduceMotion,
                        onChoice = onChoice,
                        onCustomChoice = { customChoiceOpen = true },
                        onAskTerm = handleAskTerm,
                        choicesEnabled = choicesEnabled,
                        htmlPreview = htmlPreview,
                        processMode = processMode,
                        processNarrationGroup = processNarrationGroup,
                        wrapBodyInBubble = true,
                        onRetryFailure = onRetryFailure,
                        onOpenCloudModelEdit = onOpenCloudModelEdit
                    )
                }
            }
        }

        if (onContinueStopped != null) {
            Row(
                modifier = Modifier
                    .clickable { onContinueStopped.invoke() }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("继续说完", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                Text("从断点接着写，原内容保留在版本里", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false }
        )


 {
            DropdownMenuItem(
                text = { Text("复制") },
                leadingIcon = { Icon(com.aibox.ui.components.AIBoxIcons.Copy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = { menuOpen = false; onCopy() }
            )
            DropdownMenuItem(
                text = { Text("选取文字") },
                leadingIcon = { Icon(com.aibox.ui.components.AIBoxIcons.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = { menuOpen = false; selectTextOpen = true }
            )
            if (onEdit != null) {
                DropdownMenuItem(
                    text = { Text("编辑") },
                    leadingIcon = { Icon(com.aibox.ui.components.AIBoxIcons.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuOpen = false; onEdit() }
                )
            }
            if (onRegenerate != null) {
            if (!isUser && ttsReadEnabled && m.parts.none { it.kind == MsgPart.KIND_ERROR }) {
                DropdownMenuItem(
                    text = { Text("朗读") },
                    leadingIcon = { Icon(com.aibox.ui.components.AIBoxIcons.Volume, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuOpen = false; onSpeak() }
                )
            }
            if (onRegenerate != null) {
            DropdownMenuItem(
                text = { Text("重新生成") },
                    leadingIcon = { Icon(com.aibox.ui.components.AIBoxIcons.Refresh, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuOpen = false; onRegenerate() }
                )
            }
            }
            if (onRegenerateAt != null) {
                DropdownMenuItem(
                    text = { Text("从此处分支") },
                    leadingIcon = { Icon(com.aibox.ui.components.AIBoxIcons.Swap, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuOpen = false; onRegenerateAt() }
                )
            }
            DropdownMenuItem(
                text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(com.aibox.ui.components.AIBoxIcons.Trash, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error) },
                onClick = { menuOpen = false; onDelete() }
            )
        }
        if (selectTextOpen) {
            val ctx = LocalContext.current
            val fullText = remember(m.id, m.content, m.parts) { selectableMessageText(m) }
            var tfv by remember(fullText) { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(fullText)) }
            val askEnabled by AIBoxApp.instance.container.settingsRepository.textSelectAsk.collectAsState(initial = true)
            val translateEnabled by AIBoxApp.instance.container.settingsRepository.textSelectTranslate.collectAsState(initial = true)
            val sel = tfv.selection
            val hasSel = !sel.collapsed && sel.end <= fullText.length && sel.start >= 0
            val effectiveText = if (hasSel) tfv.text.substring(sel.min, sel.max) else tfv.text

            fun copyStr(s: String) {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("AIBox", s))
                Toast.makeText(ctx, if (hasSel) "已复制所选文字" else "已复制全文", Toast.LENGTH_SHORT).show()
            }

            androidx.compose.material3.AlertDialog(
                onDismissRequest = { selectTextOpen = false },
                title = { Text("选取文字") },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            if (hasSel) "已选中 ${effectiveText.length} 字（下方按钮作用于所选片段）" else "长按文字拖动选片段；未选择时下方操作默认作用于全文。",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                tfv = tfv.copy(selection = androidx.compose.ui.text.TextRange(0, tfv.text.length))
                            }) { Text("全选", fontSize = 12.sp) }
                            TextButton(onClick = { copyStr(effectiveText) }) { Text("复制", fontSize = 12.sp) }
                            TextButton(onClick = { tfv = tfv.copy(selection = androidx.compose.ui.text.TextRange(0)) }) {
                                Text("取消选择", fontSize = 12.sp)
                            }
                        }
                        if (askEnabled || translateEnabled) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (askEnabled) {
                                    OutlinedButton(
                                        onClick = {
                                            selectTextOpen = false
                                            onAskSelected(effectiveText)
                                        }
                                    ) { Text("提问", fontSize = 12.sp) }
                                }
                                if (translateEnabled) {
                                    OutlinedButton(
                                        onClick = {
                                            selectTextOpen = false
                                            onTranslateSelected(effectiveText)
                                        }
                                    ) { Text("翻译", fontSize = 12.sp) }
                                }
                            }
                        }
                        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        androidx.compose.foundation.text.BasicTextField(
                            value = tfv,
                            onValueChange = { tfv = it },
                            readOnly = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 14.sp,
                                lineHeight = 22.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { selectTextOpen = false }) { Text("完成") }
                }
            )
        }

    }

    // 版本切换器：重新生成 / 编辑前的历史版本（1/3、2/3 …）
    // 跟随气泡方向：用户消息靠右，助手消息靠左，避免切换器孤零零掉到另一侧。
    if (m.versions.size > 1) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
        ) {
            VersionSwitcher(m, onSwitchVersion)
        }
    }

    // 最后一条助手消息的常驻小操作行（参考 ChatGPT / Claude）
    // P5：与输入区之间拉开固定呼吸（top 2→12dp），不再贴脸；
    // t/s 从与图标并列的显眼常驻，降为操作行末尾的弱化后缀（alpha 0.5 + 更间距），
    // 调试信息不再和操作图标同一视觉权重。
    if (!isUser && showActions && m.parts.none { it.kind == MsgPart.KIND_ERROR }) {
        Row(
            Modifier.padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MiniAction(com.aibox.ui.components.AIBoxIcons.Copy, "复制", onCopy)
            if (ttsReadEnabled && m.parts.none { it.kind == MsgPart.KIND_ERROR }) {
                MiniAction(com.aibox.ui.components.AIBoxIcons.Volume, "朗读") { onSpeak() }
            }
            if (onRegenerate != null) {
                MiniAction(com.aibox.ui.components.AIBoxIcons.Refresh, "重新生成", onRegenerate)
            }
            MiniAction(com.aibox.ui.components.AIBoxIcons.MoreHoriz, "更多") { menuOpen = true }
            // 单条消息生成速度：弱化为末尾后缀，不再抢在图标前面
            if (m.tokensPerSecond > 0f) {
                Text(
                    text = "%.1f t/s".format(m.tokensPerSecond),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
    }
    }

    // 虚线词释义面板：与加号菜单/模型添加菜单同款底部面板，全 App 一种交互形态。
    if (expandedTerm != null) {
        val (term, gloss) = expandedTerm!!
        // 迁移到统一面板组件：squircle 顶部、实色 surfaceHigh、统一头部与内容边距
        AIBoxSheet(
            onDismiss = { expandedTerm = null },
            title = "释义 · $term"
        ) {
            if (gloss.isNotBlank()) {
                Text(
                    gloss,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
            SheetActionRow(
                icon = com.aibox.ui.components.AIBoxIcons.Bulb,
                title = "继续追问",
                subtitle = "请模型解释「$term」在这段话里的含义和用法",
                onClick = {
                    expandedTerm = null
                    onChoice("请解释「$term」在这段话里的含义和用法。")
                }
            )
            Spacer(Modifier.padding(bottom = 16.dp))
        }
    }

    // 自定义回答面板：选项不完全贴合时用户自己输入，走和点 A/B/C 同一个 onChoice 发送通道。
    if (customChoiceOpen) {
        AIBoxSheet(
            onDismiss = { customChoiceOpen = false; customChoiceText = "" },
            title = "自定义回答"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = customChoiceText,
                    onValueChange = { customChoiceText = it },
                    placeholder = { Text("输入你想回答的内容…") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 6
                )
                Button(
                    onClick = {
                        val text = customChoiceText.trim()
                        if (text.isNotBlank()) onChoice(text)
                        customChoiceOpen = false
                        customChoiceText = ""
                    },
                    enabled = customChoiceText.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("发送") }
                Spacer(Modifier.padding(bottom = 16.dp))
            }
        }
    }
}

/**
 * 助手消息时间线：思考 / 工具 / 正文按出现顺序交错渲染。
 *
 * 连续的「思考 + 工具」段按正文切段分组：
 * - 进行中且位于时间线末尾的段直接渲染实时 [ActivityFeed]（左侧竖线活动流）；
 * - 已被正文"盖上"或消息已完成的段收为 [ProcessGroup] 聚合行
 *   （思考/工具计数 + 失败数，点击就地展开还原时间线）。
 * 正文段落打断分组——过程与答案在视觉上彻底分层。
 */
@Composable
private fun AssistantBodyTexts(
    items: List<Pair<Int, MsgPart>>,
    parts: List<MsgPart>,
    streaming: Boolean,
    reduceMotion: Boolean,
    htmlPreview: Boolean,
    choicesEnabled: Boolean,
    onChoice: (String) -> Unit,
    onCustomChoice: (() -> Unit)?,
    onAskTerm: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (index, part) ->
            if (part.text.isNotBlank()) {
                MarkdownText(
                    text = part.text,
                    color = MaterialTheme.colorScheme.onSurface,
                    onChoice = onChoice,
                    onCustomChoice = onCustomChoice,
                    onAskTerm = onAskTerm,
                    choicesEnabled = choicesEnabled,
                    streaming = streaming,
                    showCaret = streaming && !reduceMotion && index == parts.lastIndex,
                    htmlPreview = htmlPreview
                )
            }
        }
    }
}

/**
 * 助手消息时间线：思考 / 工具 / 正文按出现顺序交错渲染。
 * - 连续「思考 + 工具」交给统一的 [ProcessTimelineBlock]（L0 摘要 / L1 导轨 / L2 详情面板）；
 * - 过渡碎话（正文段）原样保留在正文流，不被吞进折叠块；
 * - 气泡模式下过程块与图片全宽展示在气泡外，正文保留气泡包裹。
 */
@Composable
private fun AssistantParts(
    parts: List<MsgPart>,
    streaming: Boolean,
    reduceMotion: Boolean = false,
    processMode: String = "auto",
    processNarrationGroup: Boolean = false,
    wrapBodyInBubble: Boolean = false,
    onChoice: (String) -> Unit,
    onCustomChoice: (() -> Unit)? = null,
    onAskTerm: (String, String) -> Unit = { _, _ -> },
    choicesEnabled: Boolean = true,
    htmlPreview: Boolean = false,
    onRetryFailure: (() -> Unit)? = null,
    onOpenCloudModelEdit: (Long) -> Unit = {},
    modifier: Modifier = Modifier
) {
    class Chunk(val kind: Int, val items: MutableList<Pair<Int, MsgPart>>) // 0=过程（含可选 narration 短碎话）, 1=正文, 2=单条错误
    val activityIndices = if (processNarrationGroup) {
        parts.indices.filter { parts[it].kind == MsgPart.KIND_THINK || parts[it].kind == MsgPart.KIND_TOOL }
    } else emptyList()
    fun isNarrationAt(index: Int, part: MsgPart): Boolean {
        if (!processNarrationGroup || part.kind != MsgPart.KIND_TEXT) return false
        val t = part.text.trim()
        if (t.isEmpty() || t.length > 80 || part.text.contains('\n') || t.startsWith("#")) return false
        // 只收「夹在两个活动之间」的短碎话；首个活动之前与最后活动之后的正文都留在正文流
        return activityIndices.any { it < index } && activityIndices.any { it > index }
    }
    val chunks = mutableListOf<Chunk>()
    parts.forEachIndexed { index, part ->
        val kind = when {
            part.kind == MsgPart.KIND_THINK || part.kind == MsgPart.KIND_TOOL || isNarrationAt(index, part) -> 0
            part.kind == MsgPart.KIND_TEXT -> 1
            part.kind == MsgPart.KIND_STOP -> 3
            else -> 2
        }
        val last = chunks.lastOrNull()
        if (last == null || last.kind != kind || kind == 2 || kind == 3) {
            chunks.add(Chunk(kind, mutableListOf(index to part)))
        } else {
            last.items.add(index to part)
        }
    }
    val lastActivityChunk = chunks.indexOfLast { it.kind == 0 }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (wrapBodyInBubble) 10.dp else 8.dp)
    ) {
        chunks.forEachIndexed { cIdx, chunk ->
            when (chunk.kind) {
                0 -> {
                    ProcessTimelineBlock(
                        items = chunk.items.toList(),
                        isLiveTail = streaming && chunk.items.last().first == parts.lastIndex,
                        isLastActivity = cIdx == lastActivityChunk,
                        processMode = processMode,
                        reduceMotion = reduceMotion
                    )
                }
                1 -> {
                    if (wrapBodyInBubble) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = squircleBubbleShape(18.dp, 5.dp, tailAtEnd = false),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AssistantBodyTexts(
                                items = chunk.items.toList(),
                                parts = parts,
                                streaming = streaming,
                                reduceMotion = reduceMotion,
                                htmlPreview = htmlPreview,
                                choicesEnabled = choicesEnabled,
                                onChoice = onChoice,
                                onCustomChoice = onCustomChoice,
                                onAskTerm = onAskTerm,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                    } else {
                        AssistantBodyTexts(
                            items = chunk.items.toList(),
                            parts = parts,
                            streaming = streaming,
                            reduceMotion = reduceMotion,
                            htmlPreview = htmlPreview,
                            choicesEnabled = choicesEnabled,
                            onChoice = onChoice,
                            onCustomChoice = onCustomChoice,
                            onAskTerm = onAskTerm
                        )
                    }
                }
                3 -> {
                    chunk.items.forEach { (_, part) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(vertical = 2.dp)
                        ) {
                            Box(
                                Modifier
                                    .size(5.dp)
                                    .background(MaterialTheme.colorScheme.outline)
                            )
                            Text(
                                text = part.text.ifBlank { "已停止" },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                else -> {
                    chunk.items.forEach { (_, part) ->
                        if (part.kind == MsgPart.KIND_ERROR) {
                            part.failure?.let { info ->
                                FailureCard(
                                    info = info,
                                    onRetry = onRetryFailure,
                                    onOpenCloudModelEdit = onOpenCloudModelEdit
                                )
                            }
                        } else if (part.text.isNotBlank()) {
                            MarkdownText(
                                text = part.text,
                                color = MaterialTheme.colorScheme.onSurface,
                                onChoice = onChoice,
                                onCustomChoice = onCustomChoice,
                                onAskTerm = onAskTerm,
                                choicesEnabled = choicesEnabled,
                                streaming = streaming,
                                showCaret = false,
                                htmlPreview = htmlPreview
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 分支/版本切换器：‹ 2/3 ›，切换重新生成、编辑或分叉出的多个版本。 */
@Composable
private fun VersionSwitcher(m: ChatMessage, onSwitch: (Int) -> Unit) {
    Row(
        Modifier.padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        VersionArrow("‹", enabled = m.versionIndex > 0) { onSwitch(m.versionIndex - 1) }
        Text(
            "${m.versionIndex + 1}/${m.versions.size}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        VersionArrow("›", enabled = m.versionIndex < m.versions.lastIndex) { onSwitch(m.versionIndex + 1) }
    }
}

@Composable
private fun VersionArrow(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(24.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.3f)
        )
    }
}

@Composable
private fun MiniAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(30.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
    }
}

/**
 * 悬浮胶囊输入区。
 *
 * 结构参考 ChatGPT / Gemini：
 * ```
 * ┌──────────────────────────────────┐
 * │ 输入内容（1~6 行自动增高）        │
 * │ [+]                    [🎤] [↑] │
 * └──────────────────────────────────┘
 * ```
 */

/**
 * Claude 式紧凑两态输入区（Composer）：
 * - 空输入：54dp 单行胶囊（左 + 圆钮、placeholder、右麦克风圆钮）；
 * - 有内容/多行：上层文字（14dp 内边距）+ 下层紧凑控制排（+ 圆钮、模型·思考档位合一胶囊、
 *   开启时的联网小胶囊、右侧赤陶发送圆钮）。取消笨重 24dp 内边距与宽度测量锁存。
 */
private fun itemStableKey(m: com.aibox.data.model.ChatMessage, index: Int): String =
    if (m.id != 0L) "m_${m.id}" else "tmp_${m.ts}_$index"

@Composable

private fun Composer(
    micEnabled: Boolean = true,
    streaming: Boolean,
    enabled: Boolean,
    attachments: List<ChatAttachment>,
    onRemoveAttachment: (Int) -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onOpenPlus: () -> Unit,
    onMic: () -> Unit,
    voiceText: String? = null,
    onVoiceConsumed: () -> Unit = {},
    enterToSend: Boolean = false,
    modelName: String = "",
    thinkingLevel: String = "medium",
    onThinkingChange: (String) -> Unit = {},
    onOpenModels: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var input by rememberSaveable { mutableStateOf("") }
    var capsuleOpen by remember { mutableStateOf(false) }

    LaunchedEffect(voiceText) {
        val v = voiceText?.trim().orEmpty()
        if (v.isNotEmpty()) {
            input = if (input.isBlank()) v else input.trimEnd() + " " + v
            onVoiceConsumed()
        }
    }

    // 流式期间也允许发送：此时 vm.send() 会把它作为「插话」排队，不打断当前生成。
    val canSend = enabled && (input.isNotBlank() || attachments.isNotEmpty())
    val canInterject = streaming && enabled && input.isNotBlank()
    val doSend: () -> Unit = {
        if (canSend) {
            onSend(input.trim())
            input = ""
        }
    }
    val textStyle = MaterialTheme.typography.bodyLarge.copy(
        color = if (enabled) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant,
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.None
        )
    )
    val placeholder = if (enabled) "发消息…" else "请先加载模型"
    val expandedLayout = input.isNotEmpty() || attachments.isNotEmpty()
    val reduceMotion = com.aibox.ui.theme.LocalReduceMotion.current
    val cornerScale = com.aibox.ui.theme.LocalCornerScale.current
    // 胶囊↔卡片形态进度：只驱动测量/摆放坐标、尺寸与曲度参数，4 槽位组合树恒定（不断 IME）。
    val expandAnim = androidx.compose.runtime.remember {
        androidx.compose.animation.core.Animatable(if (expandedLayout) 1f else 0f)
    }
    LaunchedEffect(expandedLayout, reduceMotion) {
        val target = if (expandedLayout) 1f else 0f
        if (reduceMotion) {
            expandAnim.snapTo(target)
        } else {
            expandAnim.animateTo(
                target,
                animationSpec = androidx.compose.animation.core.tween(
                    com.aibox.ui.theme.MotionSpec.emphasisMs,
                    easing = com.aibox.ui.theme.MotionSpec.moveEasing
                )
            )
        }
    }
    val expandP = expandAnim.value.coerceIn(0f, 1f)
    // 胶囊态（pc=0）：26dp 纯半圆，与旧版像素一致；卡片态（pc=1）：随圆角倍率缩放的连续曲率大圆角。
    val cardRadius = (22.dp * cornerScale).coerceIn(12.dp, 30.dp)
    val cardN = com.aibox.ui.theme.squircleExponentFor(22.dp, cornerScale)
    val rNow = 26.dp + (cardRadius - 26.dp) * expandP
    val nNow = 2f + (cardN - 2f) * expandP
    val composerShape: androidx.compose.ui.graphics.Shape = if (expandP < 0.01f) {
        RoundedCornerShape(26.dp)
    } else {
        com.aibox.ui.theme.SquircleShape(rNow, nNow)
    }

    // 固定 4 槽位 Layout：槽位 0=input、1=plus、2=modelCapsule、3=action。
    // 单行胶囊与多行卡片只做测量/摆放切换，BasicTextField 在组合树位置恒定，
    // 全选删除或敲第一个字时不会销毁重组节点，因此不会断开 IME InputConnection 掉键盘。
    val composerBody: @Composable () -> Unit = {
        Layout(
            content = {
                Box {
                    ComposerInput(
                        input = input,
                        onValueChange = { input = it },
                        enabled = enabled,
                        textStyle = textStyle,
                        placeholder = placeholder,
                        enterToSend = enterToSend,
                        onSend = doSend,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Box(contentAlignment = Alignment.Center) {
                    ComposerPlusButton(enabled = enabled, onClick = onOpenPlus)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.graphicsLayer { alpha = expandP }
                ) {
                    ModelThinkCapsule(
                        modelName = modelName,
                        thinkingLevel = thinkingLevel,
                        onClick = { capsuleOpen = true }
                    )
                }
                Box(contentAlignment = Alignment.Center) {
                    ComposerActionButton(
                        micEnabled = micEnabled,
                        streaming = streaming,
                        canSend = canSend,
                        enabled = enabled,
                        onSend = doSend,
                        onStop = onStop,
                        onMic = onMic
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
            measurePolicy = androidx.compose.ui.layout.MeasurePolicy { measurables, constraints ->
                val w = constraints.maxWidth
                val pc = expandP
                fun lerpInt(a: Int, b: Int, t: Float) = (a + (b - a) * t).toInt().coerceAtLeast(0)
                val btnW = 34.dp.roundToPx()
                val h0 = 52.dp.roundToPx()
                // 胶囊态边距（冻结像素不变）
                val pad0 = 9.dp.roundToPx()
                val gap0 = 8.dp.roundToPx()
                // 卡片态视觉平衡边距（非数值对称：底部给足呼吸承托实心发送钮色重，顶部文字自带行高留白只微增）
                val padBtn1 = 13.dp.roundToPx()
                val textPadX1 = 14.dp.roundToPx()
                val topPad1 = 12.dp.roundToPx()
                val bottomTextPad1 = 4.dp.roundToPx()
                val bottomRowH1 = 52.dp.roundToPx() // 按钮上下各 9dp（约直径 1/4），摆脱咬边
                val gap1 = 8.dp.roundToPx()

                val maxInputW0 = (w - 2 * pad0 - 2 * btnW - 2 * gap0).coerceAtLeast(0)
                val maxInputW1 = (w - 2 * textPadX1).coerceAtLeast(0)
                val inputMaxW = lerpInt(maxInputW0, maxInputW1, pc).coerceAtLeast(1)
                val maxInputH = 300.dp.roundToPx()
                val inputP = measurables[0].measure(
                    Constraints(minWidth = 0, maxWidth = inputMaxW, minHeight = 0, maxHeight = maxInputH)
                )
                val plusP = measurables[1].measure(Constraints.fixed(btnW, btnW))
                val actionP = measurables[3].measure(Constraints.fixed(btnW, btnW))
                val capsuleMaxW = ((w - 2 * padBtn1 - 2 * btnW - 2 * gap1).coerceAtLeast(0) * pc).toInt().coerceAtLeast(0)
                val capsuleP = measurables[2].measure(
                    Constraints(minWidth = 0, maxWidth = capsuleMaxW, minHeight = 0, maxHeight = bottomRowH1)
                )

                val cardTotalH = (inputP.height + topPad1 + bottomTextPad1 + bottomRowH1).coerceAtLeast(h0)
                val totalH = lerpInt(h0, cardTotalH, pc)

                layout(w, totalH) {
                    val plusY0 = (h0 - btnW) / 2f
                    val plusY1 = (inputP.height + topPad1 + (bottomRowH1 - btnW) / 2).toFloat()
                    val plusX = lerpInt(pad0, padBtn1, pc)
                    val plusY = (plusY0 + (plusY1 - plusY0) * pc).toInt().coerceAtLeast(0)
                    plusP.placeRelative(plusX, plusY)

                    val inputX0 = pad0 + btnW + gap0
                    val inputX = lerpInt(inputX0, textPadX1, pc)
                    val inputY0 = (h0 - inputP.height) / 2f
                    val inputY1 = topPad1.toFloat()
                    val inputY = (inputY0 + (inputY1 - inputY0) * pc).toInt().coerceAtLeast(0)
                    inputP.placeRelative(inputX, inputY)

                    val capsuleX = plusX + btnW + lerpInt(gap0, gap1, pc)
                    val capsuleY0 = plusY0 + (btnW - capsuleP.height) / 2f
                    val capsuleY1 = (inputP.height + topPad1 + (bottomRowH1 - capsuleP.height) / 2).toFloat()
                    val capsuleY = (capsuleY0 + (capsuleY1 - capsuleY0) * pc).toInt().coerceAtLeast(0)
                    capsuleP.placeRelative(capsuleX, capsuleY)

                    val actionX = (w - lerpInt(pad0, padBtn1, pc) - btnW).coerceAtLeast(0)
                    actionP.placeRelative(actionX, plusY)
                }
            }
        )
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        shape = composerShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 0.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(Modifier.fillMaxWidth()) {
            val attVisibility = androidx.compose.animation.AnimatedVisibility(
                visible = attachments.isNotEmpty(),
                enter = if (reduceMotion) androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(0))
                        else androidx.compose.animation.expandVertically(
                            animationSpec = androidx.compose.animation.core.tween(240, easing = com.aibox.ui.theme.MotionSpec.enterEasing),
                            expandFrom = Alignment.Top
                        ) + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200)),
                exit = if (reduceMotion) androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(0))
                       else androidx.compose.animation.shrinkVertically(
                           animationSpec = androidx.compose.animation.core.tween(200, easing = com.aibox.ui.theme.MotionSpec.exitEasing),
                           shrinkTowards = Alignment.Top
                       ) + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))
            ) {
                PendingAttachmentBar(
                    attachments = attachments,
                    onRemove = onRemoveAttachment,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp)
                )
            }
            // 推理进行中 + 输入框有内容：给一条「插话」入口。
            // 不占 action 按钮的位置（那个必须是「停止」，不能没有出口），单独一条薄提示。
            if (streaming && input.isNotBlank()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 6.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "回答进行中，可插话（下一轮生效）",
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = doSend) {
                        Text("插话", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                    }
                }
            }
            composerBody()
        }
    }

    if (capsuleOpen) {
        AIBoxSheet(
            onDismiss = { capsuleOpen = false },
            title = "模型与思考",
            actions = {
                TextButton(onClick = { capsuleOpen = false }) { Text("完成") }
            }
        ) {
            SheetSettingRow(
                icon = com.aibox.ui.components.AIBoxIcons.Mask,
                title = "当前模型",
                value = modelName.ifEmpty { "未选择" },
                onClick = {
                    capsuleOpen = false
                    onOpenModels()
                }
            )
            HorizontalDivider(
                Modifier.padding(vertical = 6.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            Text(
                "思考强度",
                fontFamily = FontFamily.SansSerif,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp)
            )
            listOf("off" to "关闭", "low" to "低", "medium" to "中", "high" to "高")
                .forEach { (id, label) ->
                    SheetRadioRow(
                        label = "思考 · $label",
                        selected = thinkingLevel == id,
                        onClick = {
                            onThinkingChange(id)
                            capsuleOpen = false
                        }
                    )
                }
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** 模型简称 · 思考档位 合一胶囊（学 Claude 的 Sonnet 5.5 中等，紧凑单层文字）。 */
@Composable
private fun ModelThinkCapsule(
    modelName: String,
    thinkingLevel: String,
    onClick: () -> Unit
) {
    val modelShort = modelName.ifBlank { "选模型" }
        .removeSuffix(".gguf")
        .let { if (it.length > 10) it.take(10) else it }
    val thinkSuffix = when (thinkingLevel) {
        "low" -> " · 低"
        "medium" -> " · 中"
        "high" -> " · 高"
        else -> ""
    }
    Box(
        Modifier
            .widthIn(max = 164.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            modelShort + thinkSuffix,
            fontFamily = FontFamily.SansSerif,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ComposerInput(
    input: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    textStyle: TextStyle,
    placeholder: String,
    enterToSend: Boolean,
    onSend: () -> Unit,
    modifier: Modifier = Modifier
) {
    BasicTextField(
        value = input,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        textStyle = textStyle,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        maxLines = 6,
        minLines = 1,
        keyboardOptions = KeyboardOptions(
            imeAction = if (enterToSend) ImeAction.Send else ImeAction.Default
        ),
        keyboardActions = KeyboardActions(onSend = { if (enterToSend) onSend() }),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth()) {
                if (input.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = textStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                inner()
            }
        }
    )
}

@Composable
private fun ComposerPlusButton(enabled: Boolean, onClick: () -> Unit) {
    val interactionSource = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed) com.aibox.ui.theme.MotionSpec.pressScale else 1f,
        animationSpec = androidx.compose.animation.core.tween(
            com.aibox.ui.theme.MotionSpec.pressMs,
            easing = com.aibox.ui.theme.MotionSpec.enterEasing
        ),
        label = "plusPressScale"
    )
    Box(
        Modifier
            .size(34.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            com.aibox.ui.components.AIBoxIcons.Add,
            contentDescription = "添加",
            tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun ComposerActionButton(
    micEnabled: Boolean = true,
    streaming: Boolean,
    canSend: Boolean,
    enabled: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onMic: () -> Unit
) {
    val reduceMotion = com.aibox.ui.theme.LocalReduceMotion.current
    val targetContainer = when {
        streaming -> MaterialTheme.colorScheme.onSurface
        canSend -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val targetTint = when {
        streaming -> MaterialTheme.colorScheme.background
        canSend -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val colorSpec = androidx.compose.animation.core.tween<androidx.compose.ui.graphics.Color>(
        durationMillis = if (reduceMotion) 0 else com.aibox.ui.theme.MotionSpec.mediumMs,
        easing = com.aibox.ui.theme.MotionSpec.enterEasing
    )
    val container by androidx.compose.animation.animateColorAsState(
        targetValue = targetContainer, animationSpec = colorSpec, label = "composerActionBg"
    )
    val tint by androidx.compose.animation.animateColorAsState(
        targetValue = targetTint, animationSpec = colorSpec, label = "composerActionTint"
    )
    val interactionSource = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed) com.aibox.ui.theme.MotionSpec.pressScale else 1f,
        animationSpec = androidx.compose.animation.core.tween(
            com.aibox.ui.theme.MotionSpec.pressMs,
            easing = com.aibox.ui.theme.MotionSpec.enterEasing
        ),
        label = "composerActionScale"
    )
    Box(
        Modifier
            .size(34.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .background(container)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = streaming || enabled
            ) {
                when {
                    streaming -> onStop()
                    canSend -> onSend()
                    else -> onMic()
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Crossfade(
            targetState = when {
                streaming -> 0
                canSend -> 1
                else -> 2
            },
            animationSpec = tween(if (reduceMotion) 0 else com.aibox.ui.theme.MotionSpec.shortMs, easing = com.aibox.ui.theme.MotionSpec.enterEasing),
            label = "composerAction"
        ) { mode ->
            when (mode) {
                0 -> Icon(
                    com.aibox.ui.components.AIBoxIcons.StopSquare,
                    contentDescription = "停止",
                    tint = tint,
                    modifier = Modifier.size(15.dp)
                )
                1 -> Icon(
                    com.aibox.ui.components.AIBoxIcons.ArrowUp,
                    contentDescription = "发送",
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
                else -> Icon(
                    if (micEnabled) com.aibox.ui.components.AIBoxIcons.Mic else com.aibox.ui.components.AIBoxIcons.MicOff,
                    contentDescription = "语音输入",
                    tint = if (micEnabled) tint else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

private fun formatCtx(n: Int): String = when {
    n >= 1024 -> "%.1fK".format(n / 1024.0)
    else -> n.toString()
}

/* ==================== 低电量提示条 ==================== */

/**
 * 低电量提示：只提醒与建议，绝不自动改用户手动选择的 HTP 档。
 *
 * 规则：
 * - 充电中 / 自动档 / 已是均衡或省电 → 不显示
 * - ≤阈值且手动选了性能优先 → 轻提示
 * - ≤5% 且手动选了性能优先 → 强警告（说明可能关机的后果）
 * - 本次忽略 / 不再提醒 都支持；永久关闭后仍可在设置页看到当前档位
 */
@Composable
private fun PowerNoticeBanner() {
    val container = com.aibox.AIBoxApp.instance.container
    val status by container.batteryMonitor.status.collectAsStateWithLifecycle()
    val settings by container.optimizationSettingsRepository.settingsFlow
        .collectAsStateWithLifecycle(initialValue = com.aibox.domain.optimization.OptimizationSettings.DEFAULT)
    val warnLowAllowed by container.settingsRepository.warnLowBattery
        .collectAsStateWithLifecycle(initialValue = true)
    val warnCriticalAllowed by container.settingsRepository.warnCriticalBattery
        .collectAsStateWithLifecycle(initialValue = true)
    var dismissedLow by rememberSaveable { mutableStateOf(false) }
    var dismissedCritical by rememberSaveable { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    val mode = com.aibox.domain.power.PowerPolicy.resolve(settings, status)
    val level = com.aibox.domain.power.PowerPolicy.warningLevel(settings.htpPerfMode, mode)
    val visible = when (level) {
        com.aibox.domain.power.PowerPolicy.Warning.LOW -> warnLowAllowed && !dismissedLow
        com.aibox.domain.power.PowerPolicy.Warning.CRITICAL -> warnCriticalAllowed && !dismissedCritical
        null -> false
    }
    if (!visible) return

    val critical = level == com.aibox.domain.power.PowerPolicy.Warning.CRITICAL
    val setHtp: (String) -> Unit = { id ->
        scope.launch {
            runCatching {
                container.optimizationSettingsRepository.update { it.copy(htpPerfMode = id) }
            }
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = squircleShape(12.dp),
        color = if (critical) MaterialTheme.colorScheme.errorContainer
        else MaterialTheme.colorScheme.secondaryContainer
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                text = if (critical) {
                    "当前电量极低，Burst 模式会明显加快耗电，仍要使用吗？"
                } else {
                    "当前电量较低，均衡档能兼顾稳定速度与更低耗电。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (critical) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onSecondaryContainer
            )
            if (critical) {
                Text(
                    "极端情况下可能触发系统关机，未保存内容会丢失。也可以先复制重要内容。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (critical) {
                    TextButton(onClick = { dismissedCritical = true }) { Text("仍要使用") }
                    TextButton(onClick = { setHtp(com.aibox.domain.power.HtpPerfMode.BALANCED) }) {
                        Text("降为均衡")
                    }
                    TextButton(onClick = { setHtp(com.aibox.domain.power.HtpPerfMode.POWERSAVE) }) {
                        Text("降为省电")
                    }
                } else {
                    TextButton(onClick = { setHtp(com.aibox.domain.power.HtpPerfMode.BALANCED) }) {
                        Text("切为均衡")
                    }
                    TextButton(onClick = { dismissedLow = true }) { Text("本次忽略") }
                }
                TextButton(
                    onClick = {
                        scope.launch {
                            if (critical) {
                                container.settingsRepository.setWarnCriticalBattery(false)
                                dismissedCritical = true
                            } else {
                                container.settingsRepository.setWarnLowBattery(false)
                                dismissedLow = true
                            }
                        }
                    }
                ) { Text("不再提醒") }
            }
        }
    }
}
