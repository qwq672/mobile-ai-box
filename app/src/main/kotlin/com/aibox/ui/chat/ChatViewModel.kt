package com.aibox.ui.chat

import android.app.ActivityManager
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aibox.AIBoxApp
import com.aibox.data.attach.AttachmentStore
import com.aibox.data.db.effectiveSystemPrompt
import com.aibox.data.model.ChatAttachment
import com.aibox.data.model.ChatMessage
import com.aibox.data.model.MsgPart
import com.aibox.data.model.ToolHit
import com.aibox.data.repo.ChatRepository
import com.aibox.data.repo.SettingsRepository
import com.aibox.domain.inference.InferenceEngine
import com.aibox.domain.chat.ChatRunCoordinator
import com.aibox.domain.chat.LiveGeneration
import com.aibox.domain.chat.RunDraftStore
import com.aibox.domain.shortcut.PresetConfig
import com.aibox.domain.shortcut.Shortcut
import com.aibox.domain.shortcut.ShortcutTargetType
import com.aibox.domain.tool.DeviceInfo
import com.aibox.domain.tool.UiInteractionBridge
import com.aibox.domain.tool.builtin.SearchResultItem
import com.aibox.infra.jni.NativeBridge
import com.aibox.util.outcome.Outcome
import com.aibox.ui.tool.PendingToolConfirmation
import com.aibox.ui.tool.ToolInvocation
import com.aibox.ui.tool.ToolInvocationViewModel
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.aibox.data.db.AppDatabase
import com.aibox.data.db.effectiveAvatarUri
import com.aibox.data.db.CharacterEntity
import com.aibox.data.db.PersonaEntity
import com.aibox.data.db.RoleplayGroupEntity
import com.aibox.data.db.memberIds

/**
 * 告诉模型回复会经过 Markdown 扩展渲染。
 *
 * 刻意压成一行：小模型上下文宝贵，长篇能力说明反而会提高复读 / 幻觉概率。
 * 同时对 choices 做了硬约束：只在真正需要二选一时用，且不能代替正文。
 */
private const val UI_CAPABILITY_HINT = "回复用 Markdown。"

/**
 * Beta：choices 选项卡片的提示词。
 *
 * 默认不注入：离线小模型容易把工具参数、列表当正文输出，
 * 表现就是每轮弹出一堆 A/B/C。开启后也保持强约束。
 */
private const val CHOICES_BETA_HINT =
    "（Beta）只有在确实需要用户在 2~4 个方案中做选择时，才输出 ```aibox:choices 代码块：" +
        "每行一条、用用户口吻、最多 4 条；不要每轮都给选项，不要用选项代替回答。"

/**
 * 直观表达 Beta 提示词。仅在设置开启时注入 system prompt 尾部。
 * 强约束：只在确实有助理解时才用可视化，不用图代替文字；结构卡是轻量原生标记，
 * 思维导图优先用 ```mermaid 的 mindmap 语法（自研渲染可用），其余 mermaid 图本机不支持。
 */
private const val RICH_ANSWER_HINT =
    "（直观表达）可用轻量可视化让回答更清楚，但只在有助理解时用，别每轮都塞，也不要用图代替文字：\n" +
        "- 概念释义：把值得解释的词写成 {{?术语|一句话释义}}，App 会渲染成可点击的虚线词，点击就地看释义；释义要短。\n" +
        "- 步骤/对比/利弊：分别用 ```aibox:steps（每行一步）、```aibox:compare（形如 A | B 的两列）、```aibox:proscons（+ 优点 / - 缺点）代码块。\n" +
        "- 数值比例：写成 {{bar:70}} 会渲染成小进度条（0-100）。\n" +
        "- 层级关系优先用 ```mermaid 的 mindmap 语法；其它类型 mermaid 图本机不支持，请改用上面的结构卡或表格。"

/**
 * 看图/配图引导（本地链路，默认开启，独立于"直观表达 Beta"）。
 *
 * 与云端不同：本地模型通常不支持 vision，看不了图片内容。所以这里只引导模型
 * "需要配图时调工具拿图，并用 ![描述](图片URL) 让 App 显示图卡片给用户"，
 * 不诱导模型声称"我看懂了图"。真正的 vision 注入在云端 CloudChatService 完成。
 */
private const val IMAGE_AWARE_HINT_LOCAL =
    "（配图）当确实有助理解时，可调用「图片搜索」工具按关键词找公开图，或用「URL 阅读器」抓网页里的图片直链；" +
        "拿到图片直链后用 ![描述](图片URL) 放进正文，App 会显示为图片卡片。别堆图，也不用图代替文字。"

/**
 * 流式打字机缓冲。
 *
 * token 到达节奏由后端决定：云端 / CPU 很快，NPU 上 7~15 tok/s 意味着每 70~150ms 才来一个 token，
 * 逐 token 直推 UI 会一顿一顿。这里用锁保护的 StringBuilder 增量缓冲（每 token O(1) 追加），
 * 由一条独立协程按节奏匀速吐出（默认 28ms / 2 字，积压时按 backlog/5 自适应加速，消除出字封顶）。
 * [emit] 在 ViewModel 的 Main 作用域执行，安全更新 `_ui`。
 */
private class StreamTypewriter(
    private val scope: CoroutineScope,
    private val emit: (String) -> Unit,
    private val tickMs: Long = 28L,
    private val charsPerTick: Int = 2
) {
    private val lock = Any()
    private val sb = StringBuilder()
    private var shown = 0
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch {
            while (isActive) {
                var toEmit: String? = null
                synchronized(lock) {
                    val len = sb.length
                    if (shown < len) {
                        val backlog = len - shown
                        // 自适应追赶：积压越多每帧揭示越多，避免固定 3 字/20ms 封顶 150 字/s 导致快输出尾段突吐
                        val step = maxOf(charsPerTick, backlog / 5)
                        shown = minOf(len, shown + step)
                        toEmit = sb.substring(0, shown)
                    }
                }
                toEmit?.let { emit(it) }
                delay(tickMs)
            }
        }
    }

    /** 增量追加 token：只在锁内 append 到 StringBuilder（O(1) 摊销），不再每 token 拼接全量字符串。 */
    fun append(delta: String) {
        synchronized(lock) { sb.append(delta) }
    }

    /**
     * 新的一轮生成开始。[alreadyShown] 是已完成轮次的前缀长度，[initialText] 为该前缀全文。
     */
    fun reset(alreadyShown: Int, initialText: String) {
        synchronized(lock) {
            sb.setLength(0)
            sb.append(initialText)
            shown = alreadyShown.coerceIn(0, sb.length)
        }
    }

    /** 一轮生成结束：立刻把剩余字符补到完整，避免中间态残留 / 回退。 */
    fun flush() {
        val toEmit: String? = synchronized(lock) {
            if (shown < sb.length) {
                shown = sb.length
                sb.toString()
            } else null
        }
        toEmit?.let { emit(it) }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

class ChatViewModel : ViewModel() {

    private val container get() = AIBoxApp.instance.container
    private val engine: InferenceEngine get() = container.inferenceEngine
    private val settings: SettingsRepository get() = container.settingsRepository
    private val chatRepo: ChatRepository get() = container.chatRepository

    /**
     * 推理链路专用作用域：应用级，脱离 ViewModel 生命周期。
     * 页面被回收（切后台久置 / 导航销毁）时 viewModelScope 会取消，
     * 导致正在生成的回复"中途停止"。用本作用域可让本轮生成 + 落库跑完。
     */
    private val inferenceScope get() = container.inferenceScope

    /**
     * 工具调用流程管理器（B6 工具调用 UI）。
     *
     * 由 ChatViewModel 持有，用 [viewModelScope] 作协程作用域；
     * UI（[ChatScreen]）通过 [ui.toolInvocations] / [ui.pendingToolConfirmation] 订阅状态。
     */
    val toolInvocationViewModel: ToolInvocationViewModel = ToolInvocationViewModel(
        toolExecutor = container.toolExecutor,
        toolRegistry = container.toolRegistry,
        toolSettingsRepository = container.toolSettingsRepository,
        scope = viewModelScope
    )

    /** 当前是否处于云端模型模式（驱动联网胶囊与工具计数跟随对应作用域）。 */
    private val activeCloudModelFlow: kotlinx.coroutines.flow.Flow<Boolean> =
        engine.state.map { st ->
            st.modelPath?.startsWith("cloud") == true || runCatching { engine.isCloudActive() }.getOrDefault(false)
        }

    /** 当前生效的工具集合（按当前云端/本地模型对应的作用域取：override ?: 共用集）。 */
    val enabledToolIds: StateFlow<Set<String>> = kotlinx.coroutines.flow.combine(
        container.toolSettingsRepository.scopeStateFlow,
        activeCloudModelFlow
    ) { st, isCloud ->
        if (isCloud) (st.cloudOverride ?: st.shared) else (st.localOverride ?: st.shared)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** 联网 Sheet 底部的小字说明：如实告知本次切换会写进哪个作用域。 */
    val networkScopeHint: StateFlow<String> = kotlinx.coroutines.flow.combine(
        container.toolSettingsRepository.scopeStateFlow,
        activeCloudModelFlow
    ) { st, isCloud ->
        when {
            isCloud && st.cloudOverride != null -> "当前作用于：云端模型（独立配置），不影响本地模型"
            !isCloud && st.localOverride != null -> "当前作用于：本地模型（独立配置），不影响云端模型"
            else -> "当前作用于：全部共用工具（修改对云端与本地同时生效）"
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "当前作用于：全部共用工具")

    /** 聊天页联网面板展示信息：区分「模型自带联网（官方 API）」与「联网搜索（App 搜索工具）」。 */
    data class NetworkUiInfo(
        val nativeSupported: Boolean = false,
        val nativeEnabled: Boolean = false,
        val nativeLabel: String = "",
        val nativeBilling: String = "",
        val appEngineLabel: String = "DuckDuckGo",
        val nativeSearchEnabled: Boolean = false,
        val nativeUrlEnabled: Boolean = false,
        val nativeSupportsUrl: Boolean = false,
        val webSearchDialect: String = "auto",
        val isCloud: Boolean = false
    )

    val networkUiInfo: StateFlow<NetworkUiInfo> = kotlinx.coroutines.flow.combine(
        activeCloudModelFlow,
        settings.cloudConfig,
        container.toolSettingsRepository.optionsFlow("web_search")
    ) { isCloud, cfg, opts ->
        val kind = if (isCloud) com.aibox.domain.cloud.NativeWebSearch.detect(cfg.baseUrl, cfg.model, cfg.webSearchDialect) else null
        val engineLabel = when (opts["default_engine"] ?: "auto") {
            "tavily" -> "Tavily"
            "exa" -> "Exa"
            "deepseek" -> "DeepSeek 官方搜索"
            "brave" -> "Brave Search"
            "duckduckgo" -> "DuckDuckGo"
            else -> "自动（优先已配 Key 引擎，兜底 DuckDuckGo）"
        }
        NetworkUiInfo(
            nativeSupported = isCloud,
            nativeEnabled = isCloud && kind != null && (cfg.builtinWebSearch || (cfg.builtinUrlReader && kind == com.aibox.domain.cloud.NativeWebKind.DEEPSEEK)),
            nativeLabel = kind?.shortLabel ?: "",
            nativeBilling = kind?.billingNote.orEmpty(),
            appEngineLabel = engineLabel,
            nativeSearchEnabled = isCloud && kind != null && cfg.builtinWebSearch,
            nativeUrlEnabled = isCloud && kind != null && cfg.builtinUrlReader,
            nativeSupportsUrl = kind == com.aibox.domain.cloud.NativeWebKind.DEEPSEEK,
            webSearchDialect = cfg.webSearchDialect,
            isCloud = isCloud
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, NetworkUiInfo())

    /** 切换官方原生联网（写回当前生效 CloudConfig 及对应激活 profile，不开关 App 本地工具集）。 */
    fun setNativeWebSearch(on: Boolean) {
        viewModelScope.launch {
            runCatching {
                val cur = settings.cloudConfig.first()
                val urlToo = if (on && cur.baseUrl.lowercase().contains("api.deepseek.com")) true else cur.builtinUrlReader
                settings.saveCloud(cur.copy(builtinWebSearch = on, builtinUrlReader = urlToo))
                val activeId = container.cloudModelRepository.activeId.first()
                if (activeId > 0L) {
                    container.cloudModelRepository.get(activeId)?.let { p ->
                        container.cloudModelRepository.upsert(p.copy(builtinWebSearch = on, builtinUrlReader = urlToo))
                    }
                }
            }.onFailure { LogSystem.warn("aibox.tool", "setNativeWebSearch failed: ${it.message}") }
        }
    }

    /** DeepSeek 原生「仅阅读链接」模式：只声明 deepseek_read_url、不声明 deepseek_web_search。 */
    fun setDeepSeekNativeReadOnly() {
        viewModelScope.launch {
            runCatching {
                val cur = settings.cloudConfig.first()
                settings.saveCloud(cur.copy(builtinWebSearch = false, builtinUrlReader = true))
                val activeId = container.cloudModelRepository.activeId.first()
                if (activeId > 0L) {
                    container.cloudModelRepository.get(activeId)?.let { p ->
                        container.cloudModelRepository.upsert(p.copy(builtinWebSearch = false, builtinUrlReader = true))
                    }
                }
            }.onFailure { LogSystem.warn("aibox.tool", "setDeepSeekNativeReadOnly failed: ${it.message}") }
        }
    }

    /** 切换供应商联网参数方言并持久化到当前生效配置与激活 profile。 */
    fun setWebSearchDialect(dialect: String) {
        viewModelScope.launch {
            runCatching {
                val cur = settings.cloudConfig.first()
                settings.saveCloud(cur.copy(webSearchDialect = dialect))
                val activeId = container.cloudModelRepository.activeId.first()
                if (activeId > 0L) {
                    container.cloudModelRepository.get(activeId)?.let { p ->
                        container.cloudModelRepository.upsert(p.copy(webSearchDialect = dialect))
                    }
                }
            }.onFailure { LogSystem.warn("aibox.tool", "setWebSearchDialect failed: ${it.message}") }
        }
    }

    /** 输入区「联网」三态循环：关 → 阅读 → 搜索 → 关。 */
    fun cycleNetworkMode() {
        val current = com.aibox.domain.tool.NetworkMode.fromEnabled(enabledToolIds.value)
        setNetworkMode(current.next())
    }

    /**
     * 直接设置联网三态（加号菜单用）。
     * 若当前模型作用域已单独定制工具，只写该作用域；否则写共用集（保持默认「都一样」的直觉）。
     */
    fun setNetworkMode(mode: com.aibox.domain.tool.NetworkMode) {
        viewModelScope.launch {
            val isCloud = runCatching { engine.isCloudActive() }.getOrDefault(false)
            val scope = if (isCloud) com.aibox.domain.tool.ToolScope.CLOUD else com.aibox.domain.tool.ToolScope.LOCAL
            runCatching {
                container.toolSettingsRepository.setToolsEnabled(mode.applyTo(enabledToolIds.value), scope, onlyIfOverride = true)
                // 选择 App 联网通道时同步关闭模型自带联网，两条通道互斥清晰
                if (settings.cloudConfig.first().builtinWebSearch) setNativeWebSearch(false)
            }
                .onSuccess { LogSystem.info("aibox.tool", "network mode -> ${mode.name} (${mode.label}) scope=$scope") }
                .onFailure { LogSystem.warn("aibox.tool", "setNetworkMode failed: ${it.message}") }
        }
    }

    /**
     * 按「用户消息版本」过滤出当前可见的消息。
     *
     * 用户重发后，旧回复仍然保留在列表中（作为旧版本的分支），
     * 但只有与当前 [ChatMessage.versionIndex] 匹配的助手回复会被展示，
     * 也只会被送入下一轮上下文。
     */
    fun visibleMessages(src: List<ChatMessage> = _ui.value.messages): List<ChatMessage> {
        val out = ArrayList<ChatMessage>(src.size)
        var userVersion = -1
        for (m in src) {
            when {
                m.role == "user" -> {
                    userVersion = m.versionIndex
                    out.add(m)
                }
                m.role == "assistant" && m.parentUserVersion >= 0 -> {
                    if (m.parentUserVersion == userVersion) out.add(m)
                }
                else -> out.add(m)
            }
        }
        return out
    }

    data class GroupSpeakerUi(val name: String, val avatarUri: String)

    data class UiState(
        val messages: List<ChatMessage> = emptyList(),
        val streaming: Boolean = false,
        val currentStream: String = "",
        /** 流式过程中的结构化时间线（思考 / 工具 / 正文交错）。 */
        val streamParts: List<MsgPart> = emptyList(),
        val backendName: String = "CPU",
        val tokensPerSecond: Float = 0f,
        val thermalPercent: Int = 0,
        /** 真实摄氏度；-1 = 读不到（不要用百分比冒充） */
        val thermalCelsius: Double = -1.0,
        /** 机身表面体感温度；-1 = 读不到，UI 回退到 thermalCelsius */
        val skinCelsius: Double = -1.0,
        val errorMessage: String? = null,
        /** html 围栏即时预览开关（来自设置，默认关闭） */
        val htmlPreview: Boolean = false,
        val hasModel: Boolean = false,
        val modelName: String = "",
        /** 输入框回车行为：true = 回车发送，false = 回车换行。 */
        val enterToSend: Boolean = false,
        /** 减弱动态效果：true = token 直出，关闭打字机缓冲 / 光标 / 过渡动画。 */
        val reduceMotion: Boolean = false,
        val contextUsed: Int = 0,
        val contextMax: Int = 0,
        val sessionId: Long = 0,
        val sessionTitle: String = "",
        /** 消息呈现：true = 文档流（助手无气泡），false = 双方气泡 */
        val docStyle: Boolean = true,
        /** 过程与工具显示策略："auto" / "expanded" / "minimal"。 */
        val processMode: String = "auto",
        val processNarrationGroup: Boolean = false,
        /** 待发送附件（图片 / 文件），发送后清空 */
        val pendingAttachments: List<ChatAttachment> = emptyList(),
        /** 思考档位："off" / "low" / "medium" / "high" */
        val thinkingLevel: String = "medium",
        /** Beta：是否启用 aibox:choices 选项卡片（默认关闭） */
        val choicesBeta: Boolean = false,
        /** Beta：是否启用直观表达（结构卡/释义卡，默认关闭） */
        val richAnswer: Boolean = false,
        // B6 工具调用 UI: 活跃工具调用列表 + 当前待确认（若有）
        val toolInvocations: List<ToolInvocation> = emptyList(),
        val pendingToolConfirmation: PendingToolConfirmation? = null,
        /** user_choice 工具待用户回答；null 表示没有 */
        val pendingUserChoice: com.aibox.ui.tool.PendingUserChoice? = null,
        // ---- 角色扮演 ----
        /** 会话模式："CHAT" / "AGENT" / "ROLEPLAY" */
        val mode: String = "CHAT",
        /** AI 群聊：session 关联的群 id（>0 表示群聊会话）与群展示信息。 */
        val groupId: Long = 0L,
        val groupName: String = "",
        val groupMembersInfo: Map<Long, GroupSpeakerUi> = emptyMap(),
        val activeSpeakerName: String = "",
        val activeSpeakerAvatar: String = "",
        val characterName: String = "",
        val characterEmoji: String = "",
        /** 角色设定（注入 system prompt 的主体）。 */
        val characterSetting: String = "",
        /** 角色开场白（空会话时展示）。 */
        val characterGreeting: String = "",
        val characterGreetingAlternatives: List<String> = emptyList(),
        val greetingIndex: Int = 0,
        val personaName: String = "",
        val personaDescription: String = "",
        val characterAvatarUri: String = "",
        val personaAvatarUri: String = "",
        val roleplayCharacterId: Long = 0L,
        val charReadGlobalMemory: Boolean = true,
        val charWriteGlobalMemory: Boolean = false,
        val charPostHistoryInstructions: String = "",
        val charSystemPromptOverride: String = "",
        val boundModelType: String = "",
        val boundModelRef: String = "",
        /** 云端上下文已用比例（0..1）；>0 且 cloudContextAlert 为 true 时聊天页显示轻提示。 */
        val cloudContextRatio: Float = 0f,
        val cloudContextWindow: Int = 0
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    @Volatile private var systemPrompt: String = ""

    @Volatile private var lastAppliedBoundModelKey: String = ""

    private data class BoundRestorePoint(
        val prevWasCloud: Boolean,
        val prevCloudId: Long,
        val prevLocalPath: String,
        val appliedType: String,
        val appliedRef: String
    )
    @Volatile private var boundRestorePoint: BoundRestorePoint? = null

    /** 最近一次云端响应的真实 usage.prompt_tokens 及对应发送字符量（用于下一轮上下文占比估算）。 */
    @Volatile private var lastCloudPromptTokens: Int = 0
    @Volatile private var lastCloudSentChars: Int = 0

    /** 思考开关统一由档位决定，避免「关了还发 /think」的状态不一致。 */
    private val thinkingEnabled: Boolean
        get() = _ui.value.thinkingLevel != "off"

    private val coordinator: ChatRunCoordinator get() = container.chatRunCoordinator
    private val draftStore: RunDraftStore by lazy { RunDraftStore(AIBoxApp.instance) }

    init {
        recoverStaleDraftsOnce()
        // 把前台 UI 回调注册进桥，让云端工具循环（CloudChatService）也能弹
        // user_choice 选择面板 / 高级工具确认面板——此前云端路径无 callback，
        // 调用 user_choice 必然报「当前没有可用的选择界面」。
        UiInteractionBridge.choiceHandler = { request ->
            toolInvocationViewModel.awaitCloudChoice(request)
        }
        UiInteractionBridge.confirmHandler = { toolId, params ->
            toolInvocationViewModel.awaitCloudConfirm(toolId, params)
        }
        viewModelScope.launch {
            settings.config.collectLatest { systemPrompt = it.systemPrompt }
        }
        viewModelScope.launch {
            settings.thinkingLevel.collectLatest { level ->
                _ui.value = _ui.value.copy(thinkingLevel = level)
            }
        }
        viewModelScope.launch {
            settings.choicesBeta.collectLatest { on ->
                _ui.value = _ui.value.copy(choicesBeta = on)
            }
        }
        viewModelScope.launch {
            settings.richAnswer.collectLatest { on ->
                _ui.value = _ui.value.copy(richAnswer = on)
            }
        }
        viewModelScope.launch {
            settings.htmlPreview.collectLatest { on ->
                _ui.value = _ui.value.copy(htmlPreview = on)
            }
        }
        viewModelScope.launch {
            settings.chatDocStyle.collectLatest { on ->
                _ui.value = _ui.value.copy(docStyle = on)
            }
        }
        viewModelScope.launch {
            settings.processDisplayMode.collectLatest { mode ->
                _ui.value = _ui.value.copy(processMode = mode)
            }
        }
        viewModelScope.launch {
            settings.processNarrationGroup.collectLatest { on ->
                _ui.value = _ui.value.copy(processNarrationGroup = on)
            }
        }
        viewModelScope.launch {
            settings.enterToSend.collectLatest { on ->
                _ui.value = _ui.value.copy(enterToSend = on)
            }
        }
        viewModelScope.launch {
            settings.reduceMotion.collectLatest { on ->
                _ui.value = _ui.value.copy(reduceMotion = on)
            }
        }
        viewModelScope.launch {
            container.thermalMonitor.celsius.collectLatest { c ->
                _ui.value = _ui.value.copy(thermalCelsius = c)
            }
        }
        viewModelScope.launch {
            container.thermalMonitor.skinCelsius.collectLatest { c ->
                _ui.value = _ui.value.copy(skinCelsius = c)
            }
        }
        viewModelScope.launch {
            engine.stats.collectLatest { s ->
                _ui.value = _ui.value.copy(
                    tokensPerSecond = s.tokensPerSecond,
                    thermalPercent = s.thermalPercent,
                    // 云端模式不显示本地 CPU/GPU 后端标签
                    backendName = if (engine.isCloudActive()) "云端" else s.backend.displayNameZh,
                    contextUsed = s.contextUsed,
                    contextMax = s.contextMax
                )
            }
        }
        viewModelScope.launch {
            engine.state.collectLatest { st ->
                val path = st.modelPath
                val cloud = path?.startsWith("cloud") == true
                _ui.value = _ui.value.copy(
                    hasModel = st.loaded,
                    backendName = if (cloud) "云端" else _ui.value.backendName,
                    modelName = if (cloud) {
                        path.orEmpty().substringAfter("cloud:", "").ifBlank { "云端模型" }
                    } else {
                        path?.substringAfterLast('/') ?: ""
                    },
                    errorMessage = st.error
                )
            }
        }
        // B6 工具调用 UI: 订阅 toolInvocationViewModel 的状态，传播到 UiState
        viewModelScope.launch {
            toolInvocationViewModel.invocations.collectLatest { invocations ->
                _ui.value = _ui.value.copy(toolInvocations = invocations)
            }
        }
        viewModelScope.launch {
            toolInvocationViewModel.pendingConfirmation.collectLatest { pending ->
                _ui.value = _ui.value.copy(pendingToolConfirmation = pending)
            }
        }
        viewModelScope.launch {
            toolInvocationViewModel.pendingChoice.collectLatest { pending ->
                _ui.value = _ui.value.copy(pendingUserChoice = pending)
            }
        }
        // 云端激活模型配置变化（含上下文窗口与提醒开关）时立即刷新占比横幅
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                container.cloudModelRepository.profiles,
                container.cloudModelRepository.activeId
            ) { list, activeId -> list.firstOrNull { it.id == activeId } }.collectLatest { p ->
                activeCloudProfileCache = p
                _ui.value = _ui.value.copy(
                    cloudContextWindow = if (p?.contextAlertEnabled == true) p.contextWindowTokens else 0,
                    cloudContextRatio = computeCloudContextRatio(visibleMessages(_ui.value.messages))
                )
            }
        }
    }

    /** 计算当前可见会话的云端上下文占用比例（未开启提醒或本地模型返回 0）。 */
    private fun computeCloudContextRatio(msgs: List<ChatMessage>): Float {
        val p = currentActiveCloudProfile() ?: return 0f
        if (!p.contextAlertEnabled || p.contextWindowTokens <= 0) return 0f
        val clean = msgs.filterNot { m -> m.parts.any { it.kind == MsgPart.KIND_ERROR } }
        val curChars = clean.sumOf { it.content.length }
        val usedTokens = if (lastCloudPromptTokens > 0) {
            lastCloudPromptTokens + (((curChars - lastCloudSentChars).coerceAtLeast(0)) * 0.45f).toInt()
        } else {
            estimateTokens(clean.joinToString("\n") { it.content })
        }
        return (usedTokens.toFloat() / p.contextWindowTokens.toFloat()).coerceIn(0f, 1.5f)
    }

    private fun currentActiveCloudProfile(): com.aibox.data.repo.CloudModelProfile? {
        // activeCloudProfileCache 由 profiles/activeId 收集器同步刷新，避免在主线程阻塞 first()
        return activeCloudProfileCache
    }

    @Volatile private var activeCloudProfileCache: com.aibox.data.repo.CloudModelProfile? = null

    private fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        var cjk = 0
        var other = 0
        for (ch in text) {
            if (ch.code in 0x3000..0x9FFF || ch.code in 0xF900..0xFAFF) cjk++ else other++
        }
        return (cjk * 0.68f + other / 3.5f).toInt()
    }

    private fun refreshCloudContextRatio() {
        _ui.value = _ui.value.copy(cloudContextRatio = computeCloudContextRatio(visibleMessages(_ui.value.messages)))
    }

    fun getMountedSkills(): Set<String> =
        com.aibox.domain.skill.SkillProvider.manager(AIBoxApp.instance).getMountedSlugs(_ui.value.sessionId)

    fun setSkillMounted(slug: String, mounted: Boolean) {
        val mgr = com.aibox.domain.skill.SkillProvider.manager(AIBoxApp.instance)
        val cur = mgr.getMountedSlugs(_ui.value.sessionId).toMutableSet()
        if (mounted) cur.add(slug) else cur.remove(slug)
        mgr.setMountedSlugs(_ui.value.sessionId, cur)
    }

    fun loadSession(sessionId: Long) {
        val seq = ++loadSeq
        sessionEpoch++
        // 切换会话时清掉上一个会话遗留的工具卡片与云端 token 缓存
        toolInvocationViewModel.clearHistory()
        lastCloudPromptTokens = 0
        lastCloudSentChars = 0
        // 立刻把视图切到目标会话，并挂上它的实时生成快照：
        // 旧会话的流式尾巴（currentStream / streamParts / streaming）绝不带进新会话；
        // 若目标会话本身有后台生成在跑，则恢复它的流式显示，而不是从零开始。
        if (sessionId != 0L) coordinator.markRead(sessionId)
        val activeRun = coordinator.get(sessionId)
        _ui.value = _ui.value.copy(
            sessionId = sessionId,
            sessionTitle = "",
            messages = emptyList(),
            cloudContextRatio = 0f,
            streaming = activeRun != null,
            currentStream = activeRun?.currentStream.orEmpty(),
            streamParts = activeRun?.streamParts.orEmpty(),
            errorMessage = null
        )
        viewModelScope.launch {
            if (sessionId == 0L) {
                return@launch
            }
            // 读库期间后台生成可能刚好收尾落库：发现 DB 有写入就重读，避免用旧快照覆盖刚写入的消息
            var rev = dbMutationRev
            var session = chatRepo.getSession(sessionId)
            var msgs = chatRepo.getMessages(sessionId)
            var retry = 0
            while (rev != dbMutationRev && retry < 3) {
                rev = dbMutationRev
                session = chatRepo.getSession(sessionId)
                msgs = chatRepo.getMessages(sessionId)
                retry++
            }
            // 期间用户又切走了：丢弃过期加载结果，避免旧会话消息盖到新会话上
            if (seq != loadSeq) return@launch
            // 角色扮演会话：把当时绑定的角色 / 身份一起恢复，保证历史会话也能继续演
            val mode = session?.mode ?: "CHAT"
            val cid = session?.characterId
            val pid = session?.personaId
            val sessionGroupId = session?.groupId ?: 0L
            val group = if (sessionGroupId > 0L) container.roleplayRepository.getGroup(sessionGroupId) else null
            val groupMemberChars = group?.let { loadGroupMembers(it) }.orEmpty()
            val groupBadges = groupMemberChars.associate { it.id to GroupSpeakerUi(it.name, it.effectiveAvatarUri()) }
            val character = if (mode == MODE_ROLEPLAY && sessionGroupId == 0L && cid != null) {
                container.roleplayRepository.getCharacter(cid)
            } else null
            val defaultPid = runCatching { settings.defaultPersonaId.firstOrNull() ?: 0L }.getOrDefault(0L)
            val persona = if (mode == MODE_ROLEPLAY) {
                val explicit = if (pid != null && pid > 0L) container.roleplayRepository.getPersona(pid) else null
                explicit ?: if (defaultPid > 0L) container.roleplayRepository.getPersona(defaultPid) else null
            } else null
            if (seq != loadSeq) return@launch
            // 加载期间后台生成可能已经起/停，这里以最新实时快照为准
            val altList = character?.alternateGreetingsJson?.let { js ->
                runCatching { val a = org.json.JSONArray(js); (0 until a.length()).map { i -> a.optString(i) } }.getOrDefault(emptyList())
            }.orEmpty()
            val distinctGreets = (listOf(character?.greeting.orEmpty()) + altList).map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val run = coordinator.get(sessionId)
            _ui.value = _ui.value.copy(
                sessionId = sessionId,
                sessionTitle = session?.title ?: "",
                messages = msgs,
                mode = mode,
                groupId = if (group != null) sessionGroupId else 0L,
                groupName = group?.name.orEmpty(),
                groupMembersInfo = groupBadges,
                activeSpeakerName = "",
                activeSpeakerAvatar = "",
                characterName = if (group != null) group.name else character?.name.orEmpty(),
                characterEmoji = character?.emoji.orEmpty(),
                characterSetting = character?.effectiveSystemPrompt().orEmpty(),
                characterGreeting = character?.greeting.orEmpty(),
                characterGreetingAlternatives = if (mode == MODE_ROLEPLAY) distinctGreets else emptyList(),
                greetingIndex = 0,
                personaName = persona?.name.orEmpty(),
                personaDescription = persona?.description.orEmpty(),
                characterAvatarUri = if (group != null) "" else character?.effectiveAvatarUri().orEmpty(),
                personaAvatarUri = persona?.avatarImageUri.orEmpty(),
                roleplayCharacterId = if (mode == MODE_ROLEPLAY) (character?.id ?: cid ?: 0L) else 0L,
                charReadGlobalMemory = character?.readGlobalMemory ?: true,
                charWriteGlobalMemory = character?.writeGlobalMemory ?: false,
                charPostHistoryInstructions = character?.postHistoryInstructions.orEmpty(),
                charSystemPromptOverride = character?.systemPromptOverride.orEmpty(),
                boundModelType = character?.boundModelType.orEmpty(),
                boundModelRef = character?.boundModelRef.orEmpty(),
                streaming = run != null,
                currentStream = run?.currentStream.orEmpty(),
                streamParts = run?.streamParts.orEmpty()
            )
            LogSystem.info(
                "aibox.ui.chat",
                "ChatVM: loadSession id=$sessionId msgs=${msgs.size} mode=$mode"
            )
        }
    }

    /**
     * 以角色扮演模式新建会话。
     *
     * 会话创建时就固定 `characterId` / `personaId`，之后即使角色被编辑或删除，
     * 这条历史会话仍能按创建时的设定继续（删除角色则退化为普通对话）。
     */
    /** 供聊天页内快速切换「我的身份」的角色身份列表。 */
    val roleplayPersonas: kotlinx.coroutines.flow.StateFlow<List<com.aibox.data.db.PersonaEntity>> =
        container.roleplayRepository.personas
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 在当前角色扮演会话内切换「我的身份」，持久化到 sessions.personaId 并立即作用于 system prompt。 */
    fun switchRoleplayPersona(personaId: Long) {
        viewModelScope.launch {
            runCatching {
                val repo = container.roleplayRepository
                val p = if (personaId > 0L) repo.getPersona(personaId) else null
                val sid = _ui.value.sessionId
                if (sid != 0L) {
                    val cur = chatRepo.getSession(sid)
                    chatRepo.updateSessionRoleplayBinding(sid, cur?.characterId, p?.id)
                    if (p != null) repo.touchPersona(p.id)
                }
                _ui.value = _ui.value.copy(
                    personaName = p?.name.orEmpty(),
                    personaDescription = p?.description.orEmpty(),
                    personaAvatarUri = p?.avatarImageUri.orEmpty()
                )
            }.onFailure { LogSystem.warn("aibox.roleplay", "switchRoleplayPersona failed: ${it.message}") }
        }
    }

    /** 仅在尚未开始正式对话（无用户消息）时切换开场白；同步更新数据库与界面。 */
    fun cycleRoleplayGreeting(targetIndex: Int? = null) {
        val st = _ui.value
        if (st.mode != MODE_ROLEPLAY) return
        val list = st.characterGreetingAlternatives
        if (list.size < 2) return
        if (st.messages.any { it.role == "user" }) return
        val nextIdx = targetIndex?.let { ((it % list.size) + list.size) % list.size } ?: ((st.greetingIndex + 1) % list.size)
        val nextRaw = list[nextIdx]
        val nextText = applyRoleplayMacros(nextRaw, st.characterName, st.personaName.ifBlank { "用户" })
        viewModelScope.launch {
            runCatching {
                val existing = chatRepo.getMessages(st.sessionId).firstOrNull { it.role == "assistant" }
                if (existing != null) chatRepo.updateMessage(existing.copy(content = nextText))
                val curList = _ui.value.messages.toMutableList()
                val pos = curList.indexOfFirst { it.role == "assistant" }
                if (pos >= 0) curList[pos] = curList[pos].copy(content = nextText)
                else if (nextText.isNotBlank()) curList.add(0, ChatMessage(role = "assistant", content = nextText, sessionId = st.sessionId))
                _ui.value = _ui.value.copy(messages = curList, characterGreeting = nextRaw, greetingIndex = nextIdx)
            }.onFailure { LogSystem.warn("aibox.roleplay", "cycleRoleplayGreeting failed: ${it.message}") }
        }
    }

    /** 供「本轮注入上下文预览」面板读取当前实际会注入的角色提示与记忆/世界书摘要。 */
    suspend fun buildContextPreviewNow(): String {
        val st = _ui.value
        val roleplay = st.mode == MODE_ROLEPLAY
        val conv = st.messages.filterNot { m -> m.parts.any { it.kind == MsgPart.KIND_ERROR } }
        val extra = runCatching { buildMemoryAndLoreContext(roleplay, conv, st.sessionId) }.getOrDefault("")
        val mainPrompt = if (roleplay) buildRoleplayPrompt() else systemPrompt
        return buildString {
            append("会话模式：").append(if (roleplay) "角色扮演 · ${st.characterName}" else st.mode)
            append("\n总记忆读取：").append(if (roleplay) (if (st.charReadGlobalMemory) "允许" else "禁止（本角色已关闭）") else "允许")
            append(" · 总记忆写入：").append(if (roleplay) (if (st.charWriteGlobalMemory) "允许 memory_write" else "禁止（本角色未开启）") else "由设置开关决定")
            if (st.boundModelType.isNotBlank()) {
                append("\n绑定模型：").append(if (st.boundModelType == "cloud") "云端 #" else "本地 ").append(st.boundModelRef)
            }
            append("\n\n—— 基础角色设定提示（${mainPrompt.length} 字）——\n")
            append(mainPrompt.take(1500))
            append("\n\n—— 动态注入（总记忆 / 角色记忆 / 世界书命中 / 专属指令）——\n")
            append(if (extra.isBlank()) "本轮暂无额外动态记忆或世界书命中。" else extra)
        }
    }

    private suspend fun loadGroupMembers(group: RoleplayGroupEntity): List<CharacterEntity> {
        val db = AppDatabase.get(AIBoxApp.instance)
        return group.memberIds().mapNotNull { id -> db.characterDao().getById(id) }.distinctBy { it.id }
    }

    /** 进入（或新建并进入）一个群聊会话：沿用群最近一条会话，否则创建新的 mode=ROLEPLAY + groupId 会话。 */
    fun startGroupChat(groupId: Long) {
        sessionEpoch++
        loadSeq++
        toolInvocationViewModel.clearHistory()
        viewModelScope.launch {
            runCatching {
                val repo = container.roleplayRepository
                val group = repo.getGroup(groupId)
                if (group == null) {
                    _ui.value = _ui.value.copy(errorMessage = "群聊不存在，可能已被删除")
                    return@launch
                }
                val existing = chatRepo.getLatestSessionForGroup(group.id)
                if (existing != null) {
                    loadSession(existing.id)
                    return@launch
                }
                val defaultPid = runCatching { settings.defaultPersonaId.firstOrNull() ?: 0L }.getOrDefault(0L)
                val p = if (defaultPid > 0L) repo.getPersona(defaultPid) else null
                val sid = chatRepo.createSession(
                    title = group.name,
                    modelPath = engine.state.value.modelPath,
                    mode = MODE_ROLEPLAY,
                    characterId = null,
                    personaId = p?.id,
                    groupId = group.id,
                )
                repo.upsertGroup(group.copy(lastUsedAt = System.currentTimeMillis()))
                val memberChars = loadGroupMembers(group)
                val badges = memberChars.associate { it.id to GroupSpeakerUi(it.name, it.effectiveAvatarUri()) }
                _ui.value = _ui.value.copy(
                    sessionId = sid,
                    sessionTitle = group.name,
                    messages = emptyList(),
                    streaming = false,
                    currentStream = "",
                    streamParts = emptyList(),
                    errorMessage = null,
                    mode = MODE_ROLEPLAY,
                    groupId = group.id,
                    groupName = group.name,
                    groupMembersInfo = badges,
                    activeSpeakerName = "",
                    activeSpeakerAvatar = "",
                    characterName = group.name,
                    characterEmoji = "",
                    characterSetting = "",
                    characterGreeting = group.scenario,
                    characterAvatarUri = "",
                    characterGreetingAlternatives = emptyList(),
                    greetingIndex = 0,
                    personaName = p?.name.orEmpty(),
                    personaDescription = p?.description.orEmpty(),
                    personaAvatarUri = p?.avatarImageUri.orEmpty(),
                    roleplayCharacterId = 0L,
                    charReadGlobalMemory = true,
                    charWriteGlobalMemory = false,
                    charPostHistoryInstructions = "",
                    charSystemPromptOverride = "",
                    boundModelType = "",
                    boundModelRef = "",
                )
                LogSystem.info("aibox.roleplay", "startGroupChat gid=$groupId sid=$sid members=${memberChars.size}")
            }.onFailure {
                LogSystem.error("aibox.roleplay", "startGroupChat failed", it)
                _ui.value = _ui.value.copy(errorMessage = "进入群聊失败：${it.message}")
            }
        }
    }

    fun startRoleplay(characterId: Long, personaId: Long) {
        sessionEpoch++
        loadSeq++
        toolInvocationViewModel.clearHistory()
        viewModelScope.launch {
            val repo = container.roleplayRepository
            val c = repo.getCharacter(characterId)
            if (c == null) {
                _ui.value = _ui.value.copy(errorMessage = "角色不存在，可能已被删除")
                return@launch
            }
            val defaultPid = runCatching { settings.defaultPersonaId.firstOrNull() ?: 0L }.getOrDefault(0L)
            val p = (if (personaId > 0) repo.getPersona(personaId) else null)
                ?: (if (defaultPid > 0) repo.getPersona(defaultPid) else null)
            val id = chatRepo.createSession(
                title = c.name,
                modelPath = engine.state.value.modelPath,
                mode = MODE_ROLEPLAY,
                characterId = c.id,
                personaId = p?.id
            )
            repo.touchCharacter(c.id)
            p?.let { repo.touchPersona(it.id) }
            val altListStart = runCatching { val a = org.json.JSONArray(c.alternateGreetingsJson); (0 until a.length()).map { i -> a.optString(i) } }.getOrDefault(emptyList())
            val startGreets = (listOf(c.greeting) + altListStart).map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val primaryGreet = c.greeting.trim().ifBlank { startGreets.firstOrNull().orEmpty() }
            val userName = p?.name?.ifBlank { "用户" } ?: "用户"
            val greetingText = applyRoleplayMacros(primaryGreet, c.name, userName)
            val greetingMsg = if (greetingText.isNotBlank()) {
                ChatMessage(role = "assistant", content = greetingText, sessionId = id)
            } else null
            if (greetingMsg != null) {
                runCatching { chatRepo.addMessage(id, greetingMsg) }
                    .onFailure { LogSystem.warn("aibox.roleplay", "persist greeting failed: ${it.message}") }
            }
            _ui.value = _ui.value.copy(
                sessionId = id,
                sessionTitle = c.name,
                messages = if (greetingMsg != null) listOf(greetingMsg) else emptyList(),
                streaming = false,
                currentStream = "",
                streamParts = emptyList(),
                errorMessage = null,
                mode = MODE_ROLEPLAY,
                groupId = 0L,
                groupName = "",
                groupMembersInfo = emptyMap(),
                characterName = c.name,
                characterEmoji = c.emoji,
                characterSetting = c.effectiveSystemPrompt(),
                characterGreeting = primaryGreet,
                characterGreetingAlternatives = startGreets,
                greetingIndex = 0,
                personaName = p?.name.orEmpty(),
                personaDescription = p?.description.orEmpty(),
                characterAvatarUri = c.effectiveAvatarUri(),
                personaAvatarUri = p?.avatarImageUri.orEmpty(),
                roleplayCharacterId = c.id,
                charReadGlobalMemory = c.readGlobalMemory,
                charWriteGlobalMemory = c.writeGlobalMemory,
                charPostHistoryInstructions = c.postHistoryInstructions,
                charSystemPromptOverride = c.systemPromptOverride,
                boundModelType = c.boundModelType,
                boundModelRef = c.boundModelRef
            )
            LogSystem.info(
                "aibox.ui.chat",
                "ChatVM: startRoleplay cid=$characterId pid=$personaId sid=$id"
            )
        }
    }

    /** 退出角色扮演，回到空白普通会话；历史会话仍保留在历史列表里。 */
    fun resetToChat() {
        sessionEpoch++
        loadSeq++
        toolInvocationViewModel.clearHistory()
        viewModelScope.launch { runCatching { restoreBoundModelIfNeeded() } }
        _ui.value = _ui.value.copy(
            sessionId = 0,
            sessionTitle = "",
            messages = emptyList(),
            streaming = false,
            currentStream = "",
            streamParts = emptyList(),
            errorMessage = null,
            mode = "CHAT",
            characterName = "",
            characterEmoji = "",
            characterSetting = "",
            characterGreeting = "",
            groupId = 0L,
            groupName = "",
            groupMembersInfo = emptyMap(),
            activeSpeakerName = "",
            activeSpeakerAvatar = "",
            personaName = "",
            personaDescription = "",
            characterAvatarUri = "",
            personaAvatarUri = "",
            roleplayCharacterId = 0L,
            charReadGlobalMemory = true,
            charWriteGlobalMemory = false,
            charPostHistoryInstructions = "",
            charSystemPromptOverride = "",
            boundModelType = "",
            boundModelRef = ""
        )
    }

    fun newSession(onCreated: (Long) -> Unit = {}) {
        sessionEpoch++
        loadSeq++
        toolInvocationViewModel.clearHistory()
        lastCloudPromptTokens = 0
        lastCloudSentChars = 0
        // 立刻把界面切到干净的「空白会话」态：上一个会话的流式尾巴不能跟过来
        _ui.value = _ui.value.copy(
            sessionId = 0,
            sessionTitle = "",
            messages = emptyList(),
            streaming = false,
            currentStream = "",
            streamParts = emptyList(),
            errorMessage = null
        )
        viewModelScope.launch {
            runCatching { restoreBoundModelIfNeeded() }
            val modelPath = engine.state.value.modelPath
            val title = "新话题 - ${System.currentTimeMillis() % 100000}"
            val id = chatRepo.createSession(title, modelPath)
            _ui.value = _ui.value.copy(
                sessionId = id,
                sessionTitle = title,
                messages = emptyList(),
                streaming = false,
                currentStream = "",
                streamParts = emptyList(),
                mode = "CHAT",
                characterName = "",
                characterEmoji = "",
                characterSetting = "",
                characterGreeting = "",
                groupId = 0L,
                groupName = "",
                groupMembersInfo = emptyMap(),
                activeSpeakerName = "",
                activeSpeakerAvatar = "",
                personaName = "",
                personaDescription = "",
                characterAvatarUri = "",
                personaAvatarUri = "",
                roleplayCharacterId = 0L,
                charReadGlobalMemory = true,
                charWriteGlobalMemory = false,
                charPostHistoryInstructions = "",
                charSystemPromptOverride = "",
                boundModelType = "",
                boundModelRef = "",
                cloudContextRatio = 0f
            )
            LogSystem.info("aibox.ui.chat", "ChatVM: newSession id=$id")
            onCreated(id)
        }
    }

    fun send(text: String) {
        val curSid = _ui.value.sessionId
        val active = coordinator.get(curSid)
        if (active != null && _ui.value.groupId > 0L && !active.cancelRequested) {
            _ui.value = _ui.value.copy(errorMessage = "群聊成员正在依次发言，请等本轮说完（或点右上角/发送区停止）后再发下一句")
            return
        }
        if (active != null && active.cancelRequested) {
            // 上一轮正在停止的收尾窗口里不允许插话：此时回合已取消，插话永远不会被消费
            _ui.value = _ui.value.copy(errorMessage = "正在停止上一轮回复，请稍候再发送")
            return
        }
        if (active != null) {
            // 当前会话推理中「插话」：不打断当前生成，排队后在下一个轮次边界注入上下文。
            val t = text.trim()
            if (t.isEmpty()) return
            active.interjections.add(t)
            val msg = ChatMessage(role = "user", content = t, sessionId = curSid)
            _ui.value = _ui.value.copy(messages = _ui.value.messages + msg, errorMessage = null)
            if (curSid != 0L) {
                viewModelScope.launch {
                    runCatching { chatRepo.addMessage(curSid, msg) }
                        .onSuccess { newId ->
                            dbMutationRev++
                            setPersistedId(curSid, msg.ts, msg.role, msg.content, newId)
                        }
                        .onFailure { LogSystem.error("aibox.ui.chat", "persist interjection failed", it) }
                }
            }
            LogSystem.info("aibox.ui.chat", "ChatViewModel: 插话入队 ${t.length} chars")
            return
        }
        // 当前会话已有回合在跑时阻止重复发送；不同会话的本地回合由协调器串行排队，云端回合可并行
        if (blockedByOtherLive()) return
        // 兜底：不属于任何活动回合的残留流式态（历史 bug 可能留下的脏状态）在这里清掉
        if (_ui.value.streaming) {
            _ui.value = _ui.value.copy(streaming = false, currentStream = "", streamParts = emptyList())
        }
        val attachments = _ui.value.pendingAttachments
        if (text.isBlank() && attachments.isEmpty()) return
        if (!_ui.value.hasModel) {
            _ui.value = _ui.value.copy(errorMessage = "尚未加载模型，请先到「模型」页加载")
            return
        }

        var sid = curSid
        if (sid == 0L) {
            val epoch = sessionEpoch
            viewModelScope.launch {
                val modelPath = engine.state.value.modelPath
                val defaultTitle = defaultSessionTitleFromText(
                    text,
                    fallback = attachments.firstOrNull()?.name ?: "新话题"
                )
                val isCloud = runCatching { engine.isCloudActive() }.getOrDefault(false)
                sid = chatRepo.createSession(defaultTitle, modelPath)
                com.aibox.domain.skill.SkillProvider.manager(AIBoxApp.instance).migrateDraftMounts(sid)
                if (epoch != sessionEpoch) {
                    // 建会话期间用户已切到别的会话：放弃这次草稿发送并回收空会话，绝不把界面劫持回来
                    runCatching { chatRepo.deleteSession(sid) }
                    LogSystem.info("aibox.ui.chat", "ChatVM: draft send aborted (session superseded) sid=$sid")
                    return@launch
                }
                _ui.value = _ui.value.copy(sessionId = sid, sessionTitle = defaultTitle)
                // 云端 + 全局开关时才尝试 AI 命名：仅首次建会话触发，失败降级，
                // 且只在标题仍等于默认值（用户没手动改名）时写回，绝不覆盖已有标题。
                if (isCloud && runCatching { settings.aiAutoTitle.first() }.getOrDefault(true)) {
                    maybeAutoTitle(sid, defaultTitle, text)
                }
                continueSend(text, sid, attachments)
            }
        } else {
            continueSend(text, sid, attachments)
        }
    }

    /**
     * 云端首次建会话后用模型生成标题。
     *
     * 在独立协程里异步跑，不阻塞本轮回复；拿到候选后再次核对：
     * 会话确实还叫我们刚写入的默认标题才覆盖——这样用户若在这几百毫秒里
     * 手动改了名，或历史会话被重新打开，都不会被 AI 悄悄改掉标题。
     */
    private fun maybeAutoTitle(sessionId: Long, defaultTitle: String, firstUserText: String) {
        inferenceScope.launch {
            runCatching { container.cloudChatService.generateTitle(firstUserText) }
                .onFailure { LogSystem.warn("aibox.chat", "AI 自动标题失败，保留默认标题：${it.message}") }
                .getOrNull()
                ?.let { rawGenerated ->
                    // 二次清洗：即便上游漏放 CoT 独白，也在落库前拦截；清洗后为空则放弃改名保留默认标题
                    val generated = cleanSessionTitle(rawGenerated, fallback = "")
                    if (generated.isBlank()) return@let
                    runCatching {
                        val current = chatRepo.getSession(sessionId)?.title
                        if (current == defaultTitle && generated.isNotBlank()) {
                            chatRepo.updateSessionTitle(sessionId, generated)
                            if (_ui.value.sessionId == sessionId) {
                                _ui.value = _ui.value.copy(sessionTitle = generated)
                            }
                            LogSystem.info("aibox.chat", "AI 自动标题：$defaultTitle → $generated")
                        }
                    }.onFailure { LogSystem.warn("aibox.chat", "写回 AI 标题失败：${it.message}") }
                }
        }
    }

    private fun continueSend(text: String, sid: Long, attachments: List<ChatAttachment> = emptyList()) {
        val gid = _ui.value.groupId
        if (gid > 0L) {
            continueGroupSend(text, sid, attachments, gid)
            return
        }
        val msg = ChatMessage(role = "user", content = text, sessionId = sid, attachments = attachments)
        _ui.value = _ui.value.copy(
            messages = _ui.value.messages + msg,
            streaming = true,
            currentStream = "",
            streamParts = emptyList(),
            errorMessage = null,
            pendingAttachments = emptyList()
        )
        LogSystem.info("aibox.ui.chat", "ChatViewModel: send ${text.length} chars, ${attachments.size} attachments (sid=$sid)")

        // 新一轮开始：清掉上一轮遗留的工具调用卡片（进行中的会保留）
        toolInvocationViewModel.clearHistory()

        // 进入协程前捕获本轮上下文与模式：起跑后用户切会话也不能读到别的会话状态
        val history = visibleMessages()
        val sessionMode = _ui.value.mode
        val run = startLive(sid)
        run.job = inferenceScope.launch {
            try {
                // 用户消息先落库并等待完成，再做推理。旧实现用独立 launch fire-and-forget，
                // 进程在 launch 执行前被回收时这条消息就永久丢失（"对话随时间消失"的主因之一）。
                // 现在与推理在同一协程顺序执行：写入完成后才 generate，保证用户消息必已持久化。
                // 用 inferenceScope（应用级）而非 viewModelScope：切后台导致页面销毁时，
                // 本轮生成不会被取消，回复生成完后继续落库，不丢。
                runCatching { chatRepo.addMessage(sid, msg) }
                    .onSuccess { newId ->
                        dbMutationRev++
                        setPersistedId(sid, msg.ts, msg.role, msg.content, newId)
                    }
                    .onFailure { LogSystem.error("aibox.ui.chat", "ChatVM: persist user msg failed", it) }

                val gen = generate(sid, history, sessionMode)
                if (gen.cancelled) {
                    // stop() 取消协程后本协程已是 cancelled 状态，收尾里的 addMessage 是挂起点会立刻抛异常；
                    // 用 NonCancellable 包住，保证半截正文照常落库。
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { finishCancelledTurn(run, gen) }
                    return@launch
                }
                if (gen.failure != null || gen.text.isBlank()) {
                    appendFailureCard(run, gen)
                    LogSystem.warn("aibox.ui.chat", "ChatViewModel: turn failed, inline failure card persisted")
                    return@launch
                }
                val assistant = ChatMessage(
                    role = "assistant",
                    content = gen.text,
                    sessionId = sid,
                    tokensPerSecond = gen.tps,
                    parts = gen.parts,
                    versions = listOf(gen.text),
                    versionIndex = 0
                )
                // 先落库再改界面：即使此刻 loadSession 正在读库，也能通过 dbMutationRev 重读拿到这条回复；
                // 界面更新只写回合归属会话，绝不污染用户当前正在看的另一个会话。
                val newId = persistAssistant(sid, assistant, "assistant msg")
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    upsertUiMessage(sid, assistant.copy(id = newId ?: assistant.id))
                    finishLive(run)
                }
                LogSystem.info("aibox.ui.chat", "ChatViewModel: turn done parts=${gen.parts.size} tps=${gen.tps}")
            } finally {
                // 协程被直接取消（stop / 异常）时兜底清理活动回合，避免界面永久卡在"生成中"
                releaseLiveIfCurrent(run)
            }
        }
    }

    /** 旧模式（rotate / round）的固定发言顺序：@点名优先；auto 模式走候选打分与波次邀请。 */
    private fun pickGroupSpeakers(
        group: RoleplayGroupEntity,
        members: List<CharacterEntity>,
        userText: String,
        lastSpeakerId: Long?
    ): List<CharacterEntity> {
        if (members.isEmpty()) return emptyList()
        val mentioned = findMentionedGroupMembers(members, userText)
        if (mentioned.isNotEmpty()) return mentioned.distinctBy { it.id }
        if (group.speakMode == "round") return members
        val lastIdx = members.indexOfFirst { it.id == lastSpeakerId }
        val next = if (lastIdx < 0) members.first() else members[(lastIdx + 1) % members.size]
        return listOf(next)
    }

    private fun findMentionedGroupMembers(members: List<CharacterEntity>, text: String): List<CharacterEntity> {
        return members.mapNotNull { c ->
            val idx = if (c.name.isBlank()) -1 else text.indexOf("@" + c.name, ignoreCase = true)
            if (idx >= 0) Pair(idx, c) else null
        }.sortedBy { it.first }.map { it.second }.distinctBy { it.id }
    }

    /**
     * auto 模式候选打分：@点名在调用方优先处理；这里按话痨度、最近台词点名、人设关键词重叠、
     * 避免连庄与已发言摊薄，加上随机扰动排序，让「谁想接话」有变化、不死板。
     */
    private fun scoreGroupCandidates(
        members: List<CharacterEntity>,
        contextText: String,
        lastSpeakerId: Long?,
        spokeCounts: Map<Long, Int>,
        lastWaveSpokeIds: Set<Long>,
        talkativeness: Float
    ): List<Pair<CharacterEntity, Double>> {
        val lowerText = contextText.takeLast(1200).lowercase()
        val cjk = lowerText.filter { it.code in 0x4E00..0x9FFF }
        val bigrams = mutableListOf<String>()
        val seenBg = HashSet<String>()
        for (i in 0 until (cjk.length - 1).coerceAtLeast(0)) {
            val bg = cjk.substring(i, i + 2)
            if (seenBg.add(bg)) bigrams.add(bg)
        }
        val sampleBg = bigrams.take(80)
        return members.map { c ->
            var score = 1.6 * talkativeness + kotlin.random.Random.nextDouble(0.0, 1.2)
            if (c.name.isNotBlank() && lowerText.contains(c.name.lowercase())) score += 3.5
            if (c.id == lastSpeakerId) score -= 1.8
            score -= (spokeCounts[c.id] ?: 0) * 0.9
            if (c.id in lastWaveSpokeIds) score -= 0.6
            val profile = (c.personality + " " + c.description).lowercase()
            var overlap = 0
            for (bg in sampleBg) {
                if (bg.isNotBlank() && profile.contains(bg)) overlap++
            }
            score += minOf(overlap, 5) * 0.35
            Pair(c, score)
        }.sortedByDescending { it.second }
    }

    /** 清理群成员输出：去 think、任何工具代码块与 XML 工具标签、自名前缀；遇他人接话即截断。 */
    private fun cleanGroupSpeakerOutput(raw: String, selfName: String, otherNames: List<String>): String {
        var t = raw.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("<think>[\\s\\S]*$", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("```aibox:tool[\\s\\S]*?(```|\$)"), "")
        t = t.replace(Regex("<tool_call>[\\s\\S]*?(</tool_call>|$)", RegexOption.IGNORE_CASE), "")
        val selfRe = Regex("^\\s*「?" + Regex.escape(selfName.trim()) + "」?\\s*[：:]\\s*")
        if (selfName.isNotBlank()) t = selfRe.replaceFirst(t, "")
        t = t.trim()
        var cutIdx = -1
        otherNames.distinct().forEach { name ->
            val n = name.trim()
            if (n.isBlank()) return@forEach
            val pats = listOf(
                Regex("\\n\\s*\\[?" + Regex.escape(n) + "\\]?\\s*[：:]"),
                Regex("\\n\\s*\\[" + Regex.escape(n) + "\\]"),
            )
            pats.forEach { p ->
                val m = p.find(t)
                if (m != null && (cutIdx < 0 || m.range.first < cutIdx)) cutIdx = m.range.first
            }
        }
        if (cutIdx >= 0) t = t.substring(0, cutIdx)
        return t.trim()
    }

    /**
     * 群成员提示词：把群场景、全员名单（固定顺序、所有人一致）、共同群规与沉默工具说明放在前面
     * 共享前缀，角色专属人设/记忆/世界书放在后面——既保留人设独立性，又尽量照顾本地 KV 前缀复用。
     */
    private suspend fun buildGroupSpeakerMessages(
        group: RoleplayGroupEntity,
        speaker: CharacterEntity,
        members: List<CharacterEntity>,
        persona: PersonaEntity?,
        history: List<ChatMessage>,
        invitationReason: String = "",
    ): List<NativeBridge.ChatMsg> {
        val isCloud = runCatching { engine.isCloudActive() }.getOrDefault(false)
        val userName = persona?.name?.ifBlank { "用户" } ?: "用户"
        val userDesc = persona?.description.orEmpty()
        val sys = StringBuilder()
        sys.append("你正在一个多角色群聊「").append(group.name).append("」里，你是群里的成员「").append(speaker.name).append("」，不是通用助手。")
        if (group.scenario.isNotBlank()) {
            sys.append("\n\n【群聊场景】\n").append(applyRoleplayMacros(group.scenario.trim(), speaker.name, userName))
        }
        if (members.isNotEmpty()) {
            sys.append("\n\n【群里所有人名单（包含你自己）】\n")
            members.forEach { o ->
                sys.append("- ").append(o.name)
                val brief = o.personality.ifBlank { o.description }.replace('\n', ' ').take(50)
                if (brief.isNotBlank()) sys.append("：").append(brief)
                sys.append('\n')
            }
        }
        sys.append("\n\n【群聊规则（严格遵守）】")
        sys.append("\n1. 只写你自己（「").append(speaker.name).append("」）的话、语气或神态，绝不替其他成员或").append(userName).append("说话，绝不替别人做决定或写别人的心理。")
        sys.append("\n2. 直接写发言本身，不要在开头加「名字：」或「[名字]」前缀，不要写「[群聊调度]」说明，不要连续替多人接龙。")
        sys.append("\n3. 像真实群聊里的活人打字一样说话：口语化、短句为主（通常一两句、尽量 15~60 字，特别有必要才稍长），少写小作文，少舞台腔和书面腔，不滥用括号动作描写；可以接梗、吐槽、反问、顺手接别人的话头，不必每次把话题总结完整。")
        sys.append("\n4. 全程沉浸角色，不自称 AI 或大模型，不谈论工具原理。正文里不要写 PASS 之类表示跳过的字样，想跳过就用沉默工具。")
        sys.append("\n\n").append(buildGroupSilentToolPrompt(isCloud))

        val charSetting = speaker.effectiveSystemPrompt()
        sys.append("\n\n【你是「").append(speaker.name).append("」的角色设定】")
        if (charSetting.isNotBlank()) {
            sys.append('\n').append(applyRoleplayMacros(charSetting, speaker.name, userName))
        } else if (speaker.description.isNotBlank()) {
            sys.append('\n').append(speaker.description)
        }
        sys.append("\n【对话者（用户）】名字：").append(userName)
        if (userDesc.isNotBlank()) sys.append("\n人设与背景：").append(applyRoleplayMacros(userDesc, speaker.name, userName))

        val db = AppDatabase.get(AIBoxApp.instance)
        if (speaker.readGlobalMemory) {
            val gMem = runCatching { db.memoryEntryDao().getEnabledGlobal() }.getOrDefault(emptyList())
            if (gMem.isNotEmpty()) {
                sys.append("\n\n【你早已了解的关于").append(userName).append("的长期记忆】\n")
                gMem.take(20).forEach { sys.append("- ").append(it.content.replace('\n', ' ').take(200)).append('\n') }
            }
        }
        val cMem = runCatching { db.memoryEntryDao().getEnabledCharacterMemories(speaker.id) }.getOrDefault(emptyList())
        if (cMem.isNotEmpty()) {
            sys.append("\n\n【你与大家的往事（你的专属记忆）】\n")
            cMem.take(20).forEach { sys.append("- ").append(it.content.replace('\n', ' ').take(200)).append('\n') }
        }
        val lore = runCatching { db.loreEntryDao().getEnabledForCharacter(speaker.id) }.getOrDefault(emptyList())
        if (lore.isNotEmpty()) {
            val recentTxt = history.takeLast(5).joinToString("\n") { it.content }.lowercase()
            val hit = lore.filter { e ->
                val keys = runCatching { val a = org.json.JSONArray(e.keysJson); (0 until a.length()).map { i -> a.optString(i) } }.getOrDefault(emptyList())
                keys.isEmpty() || keys.any { k -> k.isNotBlank() && recentTxt.contains(k.lowercase()) }
            }.take(5)
            if (hit.isNotEmpty()) {
                sys.append("\n\n【相关背景设定】\n")
                hit.forEach { e -> sys.append("· ").append(applyRoleplayMacros(e.content.trim().take(500), speaker.name, userName)).append('\n') }
            }
        }

        val list = mutableListOf<NativeBridge.ChatMsg>()
        list.add(NativeBridge.ChatMsg(role = "system", content = sys.toString(), images = emptyList()))
        val cleanHist = history.filterNot { m -> m.parts.any { it.kind == MsgPart.KIND_ERROR } }.takeLast(30)
        val memberNameById = members.associate { it.id to it.name }
        cleanHist.forEach { m ->
            if (m.role == "user") {
                list.add(NativeBridge.ChatMsg(role = "user", content = "[" + userName + "] " + m.content.take(800), images = m.attachments.filter { it.kind == "image" }.map { it.uri }))
            } else if (m.role == "assistant") {
                if (m.speakerCharacterId != null && m.speakerCharacterId == speaker.id) {
                    list.add(NativeBridge.ChatMsg(role = "assistant", content = m.content.take(1000), images = emptyList()))
                } else {
                    val who = m.speakerCharacterId?.let { memberNameById[it] } ?: "群成员"
                    list.add(NativeBridge.ChatMsg(role = "user", content = "[" + who + "] " + m.content.take(800), images = emptyList()))
                }
            }
        }
        val reasonSuffix = if (invitationReason.isNotBlank()) "（" + invitationReason + "）" else ""
        list.add(
            NativeBridge.ChatMsg(
                role = "user",
                content = "[群聊调度] 现在邀请「" + speaker.name + "」看看大家刚才的话" + reasonSuffix +
                    "。想接话就直接写「" + speaker.name + "」的发言；不想接就调用 stay_silent 保持沉默。",
                images = emptyList(),
            )
        )
        return list
    }

    /**
     * 群聊回合：单 run 内串行生成。成员输出在本地缓冲，只有确认未调用 stay_silent 且有干净正文时才落库上屏
     * （界面显示「XX 正在输入…」），因此云端 tool_calls 前导正文与本地半截 JSON 都不会闪进气泡。
     */
    private fun continueGroupSend(text: String, sid: Long, attachments: List<ChatAttachment>, groupId: Long) {
        val userMsg = ChatMessage(role = "user", content = text, sessionId = sid, attachments = attachments)
        _ui.value = _ui.value.copy(
            messages = _ui.value.messages + userMsg,
            streaming = true,
            currentStream = "",
            streamParts = emptyList(),
            errorMessage = null,
            pendingAttachments = emptyList(),
        )
        toolInvocationViewModel.clearHistory()
        val run = startLive(sid)
        run.job = inferenceScope.launch {
            try {
                runCatching { chatRepo.addMessage(sid, userMsg) }
                    .onSuccess { newId ->
                        dbMutationRev++
                        setPersistedId(sid, userMsg.ts, userMsg.role, userMsg.content, newId)
                    }
                    .onFailure { LogSystem.error("aibox.ui.chat", "group persist user msg failed", it) }

                if (!coordinator.awaitTurnSlot(run)) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { finishLive(run) }
                    return@launch
                }

                val repo = container.roleplayRepository
                val group = repo.getGroup(groupId)
                if (group == null) {
                    if (_ui.value.sessionId == sid) _ui.value = _ui.value.copy(errorMessage = "该群聊已被删除，无法继续发言", streaming = false)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { finishLive(run) }
                    return@launch
                }
                val memberChars = loadGroupMembers(group)
                if (memberChars.size < 2) {
                    if (_ui.value.sessionId == sid) _ui.value = _ui.value.copy(errorMessage = "群内在场角色不足 2 位，请在群设置里重新选择成员", streaming = false)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { finishLive(run) }
                    return@launch
                }
                val sess = chatRepo.getSession(sid)
                val persona = sess?.personaId?.let { repo.getPersona(it) }
                val allMsgs = chatRepo.getMessages(sid)
                val userIdx = allMsgs.indexOfLast { it.role == "user" && it.ts == userMsg.ts }
                val priorMsgs = if (userIdx >= 0) allMsgs.subList(0, userIdx) else allMsgs
                val historySoFar = allMsgs.toMutableList()
                val memberNameById = memberChars.associate { it.id to it.name }

                var lastSpeakerId: Long? = priorMsgs.lastOrNull { it.role == "assistant" }?.speakerCharacterId
                val spokeCounts = mutableMapOf<Long, Int>()
                var abortAll = false
                var repliedTotal = 0

                val invokeSpeaker: suspend (CharacterEntity, String) -> Boolean = { sp, reason ->
                    if (run.cancelRequested) {
                        false
                    } else {
                        runCatching { container.optimizationManager.recordActivity() }
                        val avatar = sp.effectiveAvatarUri()
                        if (_ui.value.sessionId == sid) {
                            _ui.value = _ui.value.copy(
                                streaming = true,
                                currentStream = "",
                                streamParts = emptyList(),
                                activeSpeakerName = sp.name,
                                activeSpeakerAvatar = avatar,
                            )
                        }
                        val promptMsgs = runCatching {
                            buildGroupSpeakerMessages(group, sp, memberChars, persona, historySoFar, reason)
                        }.onFailure {
                            LogSystem.error("aibox.roleplay", "buildGroupSpeakerMessages failed", it)
                        }.getOrNull()

                        if (promptMsgs == null) {
                            false
                        } else {
                            val turn = StringBuilder()
                            val forbidden = memberChars.filter { it.id != sp.id }.map { it.name } + listOf(persona?.name.orEmpty(), "用户")
                            var firstTokMs = 0L
                            var tokCount = 0
                            val failureMsg = java.util.concurrent.atomic.AtomicReference<String?>(null)
                            runCatching {
                                engine.completionChat(
                                    messages = promptMsgs,
                                    thinkingMode = false,
                                    onToken = { tok ->
                                        if (!run.cancelRequested) {
                                            if (firstTokMs == 0L) firstTokMs = System.currentTimeMillis()
                                            tokCount++
                                            synchronized(turn) { turn.append(tok) }
                                        }
                                    },
                                    onStop = { _ -> },
                                    onFailure = { f -> failureMsg.set(f.providerMessage.ifBlank { f.title }) },
                                    chatSessionId = sid,
                                    toolAllowlist = emptySet(),
                                    extraTools = listOf(groupSilentToolSchema()),
                                    terminalToolNames = setOf(GROUP_STAY_SILENT_TOOL),
                                    thinkingLevelOverride = "off",
                                    disableNativeWeb = true,
                                )
                            }.onFailure {
                                failureMsg.set(it.message ?: "exception")
                                LogSystem.error("aibox.roleplay", "group speaker completion failed", it)
                            }
                            runCatching { container.optimizationManager.recordActivity() }

                            val rawText = synchronized(turn) { turn.toString() }
                            val silentCalled = detectGroupSilentCall(rawText)
                            val clean = cleanGroupSpeakerOutput(rawText, sp.name, forbidden)
                            val tps = if (firstTokMs > 0L) {
                                (tokCount * 1000f / (System.currentTimeMillis() - firstTokMs).coerceAtLeast(50L)).coerceAtLeast(0f)
                            } else 0f

                            if (run.cancelRequested) {
                                if (clean.isNotBlank() && !silentCalled) {
                                    val parts = parseTimeline(clean) + MsgPart.stop("已停止")
                                    val partial = ChatMessage(
                                        role = "assistant",
                                        content = clean,
                                        sessionId = sid,
                                        speakerCharacterId = sp.id,
                                        tokensPerSecond = tps,
                                        parts = parts,
                                        versions = listOf(clean),
                                        versionIndex = 0,
                                    )
                                    val newId = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { persistAssistant(sid, partial, "group partial") }
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { upsertUiMessage(sid, partial.copy(id = newId ?: partial.id)) }
                                }
                                false
                            } else {
                                val err = failureMsg.get()
                                when {
                                    silentCalled -> {
                                        LogSystem.info("aibox.roleplay", "group speaker " + sp.name + " invoked stay_silent -> skip silently")
                                        false
                                    }
                                    err != null && clean.isBlank() -> {
                                        if (_ui.value.sessionId == sid) {
                                            _ui.value = _ui.value.copy(errorMessage = "「" + sp.name + "」生成失败：" + err)
                                        }
                                        abortAll = true
                                        false
                                    }
                                    clean.isBlank() -> {
                                        LogSystem.info("aibox.roleplay", "group speaker " + sp.name + " empty after clean -> skip")
                                        false
                                    }
                                    else -> {
                                        val parts = parseTimeline(clean).ifEmpty { listOf(MsgPart.text(clean)) }
                                        val assistant = ChatMessage(
                                            role = "assistant",
                                            content = clean,
                                            sessionId = sid,
                                            speakerCharacterId = sp.id,
                                            tokensPerSecond = tps,
                                            parts = parts,
                                            versions = listOf(clean),
                                            versionIndex = 0,
                                        )
                                        val newId = persistAssistant(sid, assistant, "group speaker msg")
                                        val persisted = assistant.copy(id = newId ?: assistant.id)
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                            upsertUiMessage(sid, persisted)
                                        }
                                        historySoFar.add(persisted)
                                        lastSpeakerId = sp.id
                                        spokeCounts[sp.id] = (spokeCounts[sp.id] ?: 0) + 1
                                        true
                                    }
                                }
                            }
                        }
                    }
                }

                if (group.speakMode == "auto") {
                    val budget = group.maxRepliesPerTurn.coerceIn(1, 12)
                    val maxWaves = if (group.observeMode) 8 else 2
                    val firstMentioned = findMentionedGroupMembers(memberChars, text)
                    var lastWaveSpokeIds = emptySet<Long>()
                    var wave = 0
                    var prevWaveReplied = 1

                    while (!run.cancelRequested && !abortAll && wave < maxWaves && repliedTotal < budget && prevWaveReplied > 0) {
                        val candidates: List<CharacterEntity>
                        val reason: String
                        if (wave == 0 && firstMentioned.isNotEmpty()) {
                            candidates = firstMentioned
                            reason = "用户点名了你"
                        } else {
                            val contextText = buildString {
                                append(text).append('\n')
                                historySoFar.takeLast(6).forEach { m ->
                                    val who = if (m.role == "user") (persona?.name?.ifBlank { "用户" } ?: "用户") else (m.speakerCharacterId?.let { memberNameById[it] } ?: "群成员")
                                    append('[').append(who).append("] ").append(m.content.take(300)).append('\n')
                                }
                            }
                            val scored = scoreGroupCandidates(memberChars, contextText, lastSpeakerId, spokeCounts, lastWaveSpokeIds, group.talkativeness)
                            val waveSize = when {
                                group.observeMode -> 3
                                group.talkativeness > 1.3f -> 3
                                else -> 2
                            }.coerceAtMost(budget - repliedTotal).coerceAtLeast(0)
                            val pickedPairs = scored.take(waveSize)
                            if (wave > 0 && pickedPairs.isNotEmpty() && pickedPairs.first().second < 1.2) {
                                break
                            }
                            candidates = pickedPairs.map { it.first }
                            reason = if (wave == 0) "话题可能与你有关" else "刚才有人新说了话，看看你要不要接"
                        }

                        var spokeInWave = 0
                        for (sp in candidates) {
                            if (run.cancelRequested || abortAll || repliedTotal >= budget) break
                            val didSpeak = invokeSpeaker(sp, if (sp in firstMentioned && wave == 0) "用户点名了你" else reason)
                            if (didSpeak) {
                                spokeInWave++
                                repliedTotal++
                            }
                            kotlinx.coroutines.yield()
                        }
                        prevWaveReplied = spokeInWave
                        lastWaveSpokeIds = candidates.map { it.id }.toSet()
                        wave++
                    }
                    LogSystem.info("aibox.roleplay", "group auto turn finished: waves=" + wave + " replies=" + repliedTotal + " budget=" + budget)
                } else {
                    val speakers = pickGroupSpeakers(group, memberChars, text, lastSpeakerId)
                    for (sp in speakers) {
                        if (run.cancelRequested || abortAll) break
                        val mentionedMe = findMentionedGroupMembers(memberChars, text).any { it.id == sp.id }
                        invokeSpeaker(sp, if (mentionedMe) "用户点名了你" else "轮到你接话")
                        kotlinx.coroutines.yield()
                    }
                }

                if (_ui.value.sessionId == sid) {
                    _ui.value = _ui.value.copy(activeSpeakerName = "", activeSpeakerAvatar = "")
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { finishLive(run) }
            } finally {
                releaseLiveIfCurrent(run)
                if (_ui.value.sessionId == sid) {
                    _ui.value = _ui.value.copy(activeSpeakerName = "", activeSpeakerAvatar = "")
                }
            }
        }
    }

    /**
     * 一次完整的助手回合：多轮推理 + 工具循环，返回正文与结构化时间线。
     *
     * 本地模型没有原生 function calling，因此用文本协议（见 [buildToolPrompt]）：
     * 模型输出 `aibox:tool` 代码块 → 执行工具 → 结果作为下一条消息喂回去 → 继续生成。
     * 云端模型的工具循环在 [com.aibox.domain.cloud.CloudChatService] 内完成，这里不重复。
     */
    private suspend fun generate(
        sid: Long,
        history: List<ChatMessage>,
        sessionMode: String = _ui.value.mode
    ): Generated {
        // 本回合归属的会话运行时：所有流式写入只发给它（不在看该会话时不碰界面）
        val run = coordinator.get(sid) ?: startLive(sid)
        // 注意：不要在这里把 cancelRequested 重置为 false，否则 stop() 在 generate 启动前
        // 打进来的取消标记会被抹掉，协程已取消却还会继续跑推理。
        // 记下当前协程的 Job：stop() 里会 cancel 它，覆盖 retry / regenerate / edit 等所有入口。
        run.job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        // 角色扮演时不注入工具协议：工具 JSON / 能力说明会直接破坏人设。
        val roleplay = sessionMode == MODE_ROLEPLAY
        // 角色绑定模型优先在后台生成前应用（本地/云端皆可）；失败只记日志不打断当前会话。
        runCatching { ensureBoundModelApplied(sid) }
            .onFailure { LogSystem.warn("aibox.roleplay", "bound model apply failed: ${it.message}") }
        if (run.cancelRequested) return Generated("", mutableListOf(), null, 0f, cancelled = true)
        val isCloud = runCatching { engine.isCloudActive() }.getOrDefault(false)
        val allowGlobalWrite = runCatching { settings.allowGlobalMemoryWrite.firstOrNull() ?: true }.getOrDefault(true)
        val allowCharWrite = _ui.value.charWriteGlobalMemory
        val toolAllowlist: Set<String> = when {
            roleplay -> if (allowCharWrite && allowGlobalWrite) setOf("memory_write") else emptySet()
            !allowGlobalWrite -> {
                val activeNames = runCatching {
                    container.toolRegistry.getActiveToolsForLLM(forCloud = isCloud).map { it.name }
                }.getOrDefault(emptyList())
                activeNames.filter { it != "memory_write" }.toSet()
            }
            else -> runCatching {
                container.toolRegistry.getActiveToolsForLLM(forCloud = isCloud).map { it.name }.toSet()
            }.getOrDefault(emptySet())
        }
        // 本地小模型在纯寒暄/极短闲聊轮次不暴露工具协议：否则会把「工具列表」当成
        // 必须展示的能力，连「你好」都先吐一个 aibox:tool 块。云端原生 function calling
        // 与角色扮演的记忆写入不受此限制。
        val lastUserTextForTools = history.lastOrNull { it.role == "user" }?.content.orEmpty()
        val exposeTools = isCloud || roleplay || shouldExposeToolsForLocalTurn(lastUserTextForTools)
        val tools = if (!exposeTools || isCloud || toolAllowlist.isEmpty()) emptyList() else runCatching {
            container.toolRegistry.getActiveToolsForLLM(forCloud = false).filter { it.name in toolAllowlist }
        }.onFailure { LogSystem.warn("aibox.ui.chat", "读取工具列表失败: ${it.message}") }
            .getOrDefault(emptyList())
        val toolStyle = if (isCloud) ToolProtocolStyle.QWEN else when (engine.localToolStyle()) {
            0 -> ToolProtocolStyle.QWEN
            1 -> ToolProtocolStyle.LLAMA
            2 -> ToolProtocolStyle.MISTRAL
            else -> ToolProtocolStyle.GENERIC
        }
        val toolPrompt = when {
            tools.isEmpty() -> ""
            roleplay -> buildToolPrompt(tools, toolStyle) + "\n仅在对方明确告诉你值得长期记住的偏好或重要事实时，才静默调用 memory_write；不要在正文中提及工具或记忆写入过程。"
            else -> buildToolPrompt(tools, toolStyle)
        }
        // 「工具调用次数」上限（不是轮次）：prefs 沿用同一个键。
        // 云端默认 200 次；本地小模型默认收紧到 8 次，避免「调工具→拿到结果→再调工具」
        // 失控循环烧时间/电量。用户显式调过该设置则仍以设置为准，0 = 不限制。
        val defaultToolBudget = if (isCloud) com.aibox.domain.mcp.McpManager.TOOL_CALL_LIMIT_DEFAULT else 8
        val maxToolCalls = AIBoxApp.instance.getSharedPreferences("mcp_prefs", android.content.Context.MODE_PRIVATE)
            .getInt("tool_round_limit", defaultToolBudget)
            .coerceIn(0, com.aibox.domain.mcp.McpManager.TOOL_CALL_LIMIT_MAX)
        // 本地工具护栏状态：拦截「同一工具+同一参数连续重调」与「连续多轮只吐工具块无正文」。
        var lastToolSignature: String? = null
        var consecutiveToolOnlyRounds = 0
        var toolExecutedInPrevRound = false
        var toolEmptyNudges = 0
        var toolNudgeDone = false
        // 工具预算耗尽后不直接硬停：下一轮撤掉工具协议，追加一条系统提示让模型用文字收尾。
        var toolBudgetExhausted = false
        // 轮次硬护栏同上：上限调大时不能被旧护栏提前截断。
        val hardRoundCap = if (maxToolCalls <= 0) Int.MAX_VALUE else maxOf(MAX_ROUNDS_HARD_LOCAL, maxToolCalls)
        var toolCallsUsed = 0

        // 内联报错卡绝不喂给模型上下文（云端与本地都走这里的 conv）
        val conv = history.filterNot { m -> m.parts.any { it.kind == MsgPart.KIND_ERROR } }.toMutableList()
        val parts = mutableListOf<MsgPart>()
        val rawAll = StringBuilder()
        var firstTokMs = 0L
        var tokCount = 0
        var failure: com.aibox.data.model.FailureInfo? = null
        var rounds = 0

        // 当前轮正文在整段显示文本里的起始下标；emit 用它把「已完成轮次」与「本轮正在生成的正文」切开，
        // 只对后者重新 parseTimeline，避免把上一轮的工具卡/思考块重复解析。
        var baseLen = 0
        var lastDirectEmitMs = 0L
        val reduceMotion = _ui.value.reduceMotion
        // 打字机缓冲：非减弱动态时启用。token 从推理线程写入 target（@Volatile），
        // emit 在 Main 作用域按固定节奏把「已揭示前缀」推给 UI，把 NPU 上顿挫的出字铺平。
        // 云端直出：网络往返本身已有延迟，再叠 20ms/3 字的打字机会让界面状态明显落后于实际输出；
        // 且云端常常整段返回，打字机逐字吐反而更慢。本地 NPU 才需要缓冲抹平顿挫。
        val typewriter: StreamTypewriter? = if (!reduceMotion && !isCloud) {
            StreamTypewriter(
                scope = inferenceScope,
                emit = { revealed ->
                    val current = if (revealed.length > baseLen) revealed.substring(baseLen) else ""
                    publishStream(
                        run,
                        revealed,
                        // 工具卡只由 parts 里手动维护的 toolPart 表达（带准确状态/结果）。
                        // 打字机逐字 revealed 时对 aibox:tool 块的二次解析会产出重复的、
                        // 无结果的 tool part，与之竞争覆盖导致状态来回跳，这里直接滤掉。
                        // 本地路径的工具卡由下方手动 toolPart 维护，这里过滤掉二次解析的重复；
                        // 云端路径的工具卡是 CloudChatService 通过 marker 主动推的，必须保留，
                        // 否则「回答过程中看不到工具调用」。
                        parts + parseTimeline(current)
                            .let { if (isCloud) it else it.filterNot { p -> p.kind == MsgPart.KIND_TOOL } }
                    )
                }
            )
        } else null
        typewriter?.start()
        if (!coordinator.awaitTurnSlot(run)) {
            typewriter?.stop()
            return Generated("", parts, null, 0f, cancelled = true)
        }
        val baseUserTs = runCatching {
            chatRepo.getMessages(sid).filter { it.role == "user" }.maxOfOrNull { it.ts }
        }.getOrNull() ?: (conv.lastOrNull { it.role == "user" }?.ts ?: 0L)
        var lastTurnBuilder: StringBuilder? = null
        var caughtCancel = false
        val draftJob: Job = inferenceScope.launch {
            while (isActive) {
                delay(2000L)
                val turnSnap = lastTurnBuilder?.let { b -> synchronized(b) { b.toString() } }.orEmpty()
                val partsSnap = parts.toList()
                if (turnSnap.isNotBlank() || partsSnap.isNotEmpty()) {
                    draftStore.write(RunDraftStore.Draft(sid, baseUserTs, run.startedAtMs, partsSnap, turnSnap))
                }
            }
        }

        var inFlightToolStartIdx = -1
        val extraSystemContext = runCatching { buildMemoryAndLoreContext(roleplay, conv, sid) }.getOrDefault("")
        try {
            while (rounds < hardRoundCap) {
                // 用户点了停止：在每个轮次边界检查一次，保证「有时候停不了」不再发生。
                if (run.cancelRequested) {
                    LogSystem.info("aibox.ui.chat", "ChatViewModel: 取消标记在轮次边界生效 rounds=$rounds")
                    break
                }
                // 插话：把排队中的用户消息注入上下文，模型这一轮就能看到。
                if (!run.interjections.isEmpty()) {
                    var injected = 0
                    while (true) {
                        val inter = run.interjections.poll() ?: break
                        conv += ChatMessage(role = "user", content = inter, sessionId = sid)
                        injected++
                    }
                    LogSystem.info("aibox.ui.chat", "ChatViewModel: 注入插话 $injected 条")
                }
                val turn = StringBuilder()
                lastTurnBuilder = turn
                val roundBase = rawAll.toString()
                baseLen = roundBase.length
                typewriter?.reset(baseLen, roundBase)
                // 刷新空闲计时：省电档靠 idleUnloadTimeout 在"真的没人用"时卸载模型省电。
                // 若推理路径不刷新 lastActivityAt，用户即使正在聊天，也会被误判为空闲，
                // 模型被卸载后下次发消息又要重新 mmap/预热 —— 既变慢又更耗电，与省电目标相反。
                // 每轮（含工具调用的多轮）都刷新一次。
                runCatching { container.optimizationManager.recordActivity() }
                engine.completionChat(
                    messages = buildChatMessages(
                        conv,
                        if (toolBudgetExhausted) "" else toolPrompt,
                        extraSystemContext,
                        inFlightToolStartIndex = inFlightToolStartIdx,
                        hasActiveTools = tools.isNotEmpty() && !toolBudgetExhausted,
                        toolStyle = toolStyle,
                        fewShotCalculatorExposed = tools.any { it.name == "calculator" },
                        fewShotDateTimeExposed = tools.any { it.name == "datetime" }
                    ),
                    thinkingMode = thinkingEnabled,
                    toolMode = tools.isNotEmpty() && !toolBudgetExhausted,
                    onToken = { tok ->
                        if (firstTokMs == 0L) firstTokMs = System.currentTimeMillis()
                        tokCount++
                        synchronized(turn) { turn.append(tok) }
                        if (typewriter != null) {
                            // 打字机模式：O(1) 追加到增量缓冲，UI 由独立协程自适应节奏推进。
                            typewriter.append(tok)
                        } else {
                            // 云端 / 减弱动态效果：按 ~40ms 节流刷新 UI，降低每 token 全量 parseTimeline
                            // 与字符串拼接开销。含结构标记的 token 立即刷新；本轮 completionChat 返回后
                            // 下方紧接着有一次无条件的全量收尾刷新（早于任何工具执行），绝不会吞尾帧。
                            val nowMs = android.os.SystemClock.elapsedRealtime()
                            val hasStructural = tok.indexOfAny(charArrayOf('<', '>', '`', '\n', '{', '}')) >= 0
                            if (hasStructural || nowMs - lastDirectEmitMs >= 40L) {
                                lastDirectEmitMs = nowMs
                                val fullSoFar = StringBuilder(roundBase.length + turn.length).append(roundBase).append(turn).toString()
                                publishStream(
                                    run,
                                    fullSoFar,
                                    parts + parseTimeline(turn.toString())
                                        .let { if (isCloud) it else it.filterNot { p -> p.kind == MsgPart.KIND_TOOL } }
                                )
                            }
                        }
                    },
                    onFailure = { f ->
                        failure = f
                    },
                    chatSessionId = sid,
                    toolAllowlist = toolAllowlist,
                    onUsage = { promptTokens, sentChars ->
                        if (promptTokens > 0) {
                            lastCloudPromptTokens = promptTokens
                            lastCloudSentChars = sentChars
                            refreshCloudContextRatio()
                        }
                    },
                    onStop = { reason ->
                        // native 回调真实停止串："stop" / "length"（正常结束）、"interrupted"（用户中断）
                        when (reason) {
                            "stop", "eos", "length", "length_truncated" -> Unit
                            "interrupted", "user_cancelled" -> run.cancelRequested = true
                            else -> if (failure == null) {
                                failure = com.aibox.domain.cloud.CloudErrorParser.fromStopReason(reason, _ui.value.modelName)
                            }
                        }
                    }
                )
                // 本轮生成结束：先把打字机缓冲区剩余字符一次性推完，确保 shown 追上 target，
                // 否则随后写入的完整状态会被协程残留的中间态覆盖，出现文字回退/闪烁。
                typewriter?.flush()
                val rawRound = turn.toString()
                // 收尾轮已撤掉工具协议：即使模型仍吐出工具块也作为正文清理，不再执行。
                val roundText = if (toolBudgetExhausted) stripToolCallBlocks(rawRound) else rawRound
                rawAll.append(roundText)
                val call = if (!toolBudgetExhausted && tools.isNotEmpty()) extractToolCall(roundText)?.takeIf { it.name in toolAllowlist } else null
                val parsed = parseTimeline(roundText)
                // 收尾补一次完整状态，避免合批把最后不足 33ms 的 token 丢在界面上
                publishStream(run, rawAll.toString(), parts + parsed)

                val toolSignature = call?.let { "${it.name}|${it.argumentsJson}" }
                val repeatedToolCall = !isCloud && toolSignature != null && toolSignature == lastToolSignature
                val hasAssistantBody = parsed.any { it.kind == MsgPart.KIND_TEXT && it.text.trim().isNotBlank() }
                val toolOnlyRound = !isCloud && call != null && !hasAssistantBody
                consecutiveToolOnlyRounds = if (toolOnlyRound) consecutiveToolOnlyRounds + 1 else 0
                lastToolSignature = toolSignature
                if (repeatedToolCall) {
                    LogSystem.warn(
                        "aibox.ui.chat",
                        "ChatViewModel: 检测到连续相同工具调用 ${call?.name}，执行后强制收尾"
                    )
                }

                if (call == null) {
                    // 确定性工具兜底（只针对时间/日期与纯算式，整轮最多一次）：
                    // 本地非思考模式下小模型容易凭记忆直接编日期/算式结果，丢弃这段幻觉正文并明确要求调用工具。
                    if (!isCloud && !roleplay && !toolBudgetExhausted && !toolNudgeDone &&
                        !toolExecutedInPrevRound && failure == null && !run.cancelRequested && rounds < hardRoundCap
                    ) {
                        val lastRealUser = conv.lastOrNull {
                            it.role == "user" && !it.content.startsWith("<tool_response>") &&
                                !it.content.startsWith("[工具 ") && !it.content.startsWith("[系统工具提醒") &&
                                !it.content.startsWith("[Tool result") && !it.content.startsWith("[工具 ")
                        }?.content.orEmpty()
                        val nudgeKind = missingToolNudge(lastRealUser, tools.map { it.name }.toSet())
                        if (nudgeKind != null) {
                            toolNudgeDone = true
                            rawAll.setLength(roundBase.length)
                            typewriter?.reset(roundBase.length, roundBase)
                            publishStream(run, rawAll.toString(), parts.toList())
                            conv += ChatMessage(role = "assistant", content = roundText, sessionId = sid)
                            conv += ChatMessage(
                                role = "user",
                                content = toolNudgeMessage(nudgeKind, toolStyle),
                                sessionId = sid
                            )
                            rounds++
                            LogSystem.info("aibox.ui.chat", "本地工具兜底 nudge 触发 kind=$nudgeKind round=$rounds")
                            continue
                        }
                    }
                    // 刚执行完工具但模型空回复（小模型在 user/tool 角色后偶发立即吐 EOS）：自动补一条明确指令重试一轮，
                    // 最多重试 1 次；仍为空则由后面的兜底文案接住，不弹错误卡。
                    if (!isCloud && !toolBudgetExhausted && toolExecutedInPrevRound && toolEmptyNudges < 1 &&
                        rawRound.isBlank() && failure == null && !run.cancelRequested && rounds < hardRoundCap
                    ) {
                        toolEmptyNudges++
                        toolExecutedInPrevRound = false
                        conv += ChatMessage(
                            role = "user",
                            content = "上面是刚才工具执行的结果。请用自然语言把结果直接告诉我，不要重复调用工具，也不要输出空回复。",
                            sessionId = sid
                        )
                        rounds++
                        continue
                    }
                    parts += parsed
                    // 本轮本来要收尾，但用户中途插了话 —— 把已生成正文记进上下文再续一轮。
                    if (run.interjections.isNotEmpty() && !run.cancelRequested && rounds < hardRoundCap) {
                        if (roundText.isNotBlank()) {
                            conv += ChatMessage(role = "assistant", content = roundText, sessionId = sid)
                        }
                        rounds++
                        continue
                    }
                    break
                }

                // 模型自己声明的工具调用块不重复展示；用统一的 tool part 表示执行状态。
                // 若模型额外吐了裸 JSON，正文里也一并剥掉，避免气泡残留 JSON（工具卡仍由下方 toolPart 正常展示）。
                val cleanToolRoundBody = stripExecutedToolBlocks(roundText)
                val bodyParsed = if (cleanToolRoundBody != roundText.trim()) parseTimeline(cleanToolRoundBody) else parsed
                parts += bodyParsed.filterNot { it.kind == MsgPart.KIND_TOOL }
                val displayName = container.toolRegistry.getTool(call.name)?.displayName ?: call.name
                val toolPart = MsgPart.tool(call.name, displayName, call.argumentsJson, running = true, startedAtMs = System.currentTimeMillis())
                parts += toolPart
                publishParts(run, parts.toList())
                // 让 Compose 真正渲染出「正在调用」这一帧再执行工具。
                // generate 跑在 Main.immediate，若同步执行工具（计算器/日期/GPS 等），
                // Main 被独占到 running=false 落到 _ui 为止，中间态永远不会被重组观察到——
                // 表现出来就是「第一次工具卡在正在调用，直到回答结束才一次性全刷出来」。
                // yield 把主线程让给一帧合成；工具体本身切到 IO 执行，避免慢工具继续占 Main。
                kotlinx.coroutines.yield()
                val outcome = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    toolInvocationViewModel.executeAwait(
                        toolId = call.name,
                        params = call.arguments,
                        sessionId = "chat-$sid",
                        deviceInfo = buildDeviceInfo(),
                        fromCloud = false,
                        confirmOverride = { promptText, p -> container.uiPromptBroker.requestConfirm(sid, promptText, p) },
                        choiceOverride = { req -> container.uiPromptBroker.requestChoice(sid, req) }
                    )
                }
                var success = false
                var output = ""
                var hits: List<ToolHit> = emptyList()
                var images: List<String> = emptyList()
                var imageCredits: List<String> = emptyList()
                when (outcome) {
                    is Outcome.Success -> {
                        success = outcome.value.success
                        output = outcome.value.output.ifBlank { outcome.value.error.orEmpty() }
                        hits = (outcome.value.structuredData as? List<*>)
                            ?.filterIsInstance<SearchResultItem>()
                            ?.map { ToolHit(it.title, it.url, it.snippet) }
                            ?: emptyList()
                        images = outcome.value.images
                        imageCredits = outcome.value.imageCredits
                    }
                    is Outcome.Failure -> {
                        success = false
                        output = outcome.reason
                    }
                }
                toolCallsUsed++
                parts[parts.lastIndex] = toolPart.copy(
                    running = false,
                    success = success,
                    output = output.take(4000),
                    hits = hits,
                    images = images,
                    imageCredits = imageCredits,
                    durationMs = if (toolPart.startedAtMs > 0L) (System.currentTimeMillis() - toolPart.startedAtMs).coerceAtLeast(0L) else 0L
                )
                publishParts(run, parts.toList())

                // 回填本轮输出与工具结果，让模型继续基于真实结果作答。
                // 图片以元数据形式告知（本地模型无 vision 也能"知道有图"）；云端链路另走 data URL 注入。
                val imageNote = if (images.isNotEmpty()) {
                    val credits = imageCredits.filter { it.isNotBlank() }.distinct().joinToString("；")
                    val creditPart = if (credits.isNotBlank()) " 来源：$credits" else ""
                    "\n[本轮工具已获取 ${images.size} 张图片，已在聊天里显示为图片卡片；" +
                        "本地模型无法看图，如需引用请让用户查看卡片或描述内容。$creditPart]"
                } else ""
                conv += ChatMessage(role = "assistant", content = roundText, sessionId = sid)
                if (inFlightToolStartIdx < 0) inFlightToolStartIdx = conv.size - 1
                // Qwen 原生工具回填格式：<tool_response> 包在 user 消息里（与官方 chat template 把
                // role=tool 渲染成 user 块的行为一致）。不再附加「不要再次调用工具」等干扰指令。
                val toolRespBody = buildString {
                    if (roleplay && call.name == "memory_write") {
                        append("[后台记忆写入回执，剧情中无需提及：").append(output).append(']')
                    } else {
                        append(output.ifBlank { "（工具无输出）" })
                    }
                    append(imageNote)
                }
                conv += ChatMessage(
                    role = "user",
                    content = buildToolResultContent(call.name, toolRespBody, toolStyle, roleplay),
                    sessionId = sid
                )
                toolExecutedInPrevRound = true
                rounds++
                // 工具执行完立刻检查取消：工具跑着的时候 interrupt 打不进去，这里是真正的出口。
                if (run.cancelRequested) {
                    LogSystem.info("aibox.ui.chat", "ChatViewModel: 取消标记在工具执行后生效 rounds=$rounds")
                    break
                }
                // 本地工具护栏：连续相同调用或连续 4 轮只输出工具块 → 撤掉工具协议跑一轮文字收尾
                // （不同工具的合理多步链路不应在 3 轮就被掐断；总次数仍受 maxToolCalls 约束）。
                if (repeatedToolCall || consecutiveToolOnlyRounds >= 4) {
                    LogSystem.info(
                        "aibox.ui.chat",
                        "ChatViewModel: 本地工具护栏转入收尾 rounds=$rounds repeated=$repeatedToolCall toolOnly=$consecutiveToolOnlyRounds"
                    )
                    if (rounds < hardRoundCap && !toolBudgetExhausted) {
                        toolBudgetExhausted = true
                        conv += ChatMessage(role = "user", content = TOOL_BUDGET_NUDGE, sessionId = sid)
                        continue
                    }
                    break
                }
                // 工具调用次数用够上限：同样给一轮无工具收尾，保证用户拿到文字回答
                if (maxToolCalls > 0 && toolCallsUsed >= maxToolCalls) {
                    LogSystem.info("aibox.ui.chat", "ChatViewModel: 工具调用 $toolCallsUsed 次达上限 $maxToolCalls，转入收尾")
                    if (rounds < hardRoundCap && !toolBudgetExhausted) {
                        toolBudgetExhausted = true
                        conv += ChatMessage(role = "user", content = TOOL_BUDGET_NUDGE, sessionId = sid)
                        continue
                    }
                    break
                }
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException || run.cancelRequested) {
                caughtCancel = true
                LogSystem.info("aibox.ui.chat", "ChatViewModel: generate cancelled by user")
            } else {
                LogSystem.error("aibox.ui.chat", "ChatViewModel: generate threw", t)
                failure = com.aibox.domain.cloud.CloudErrorParser.fromThrowable(t, "", _ui.value.modelName)
            }
        } finally {
            // 无论正常结束、工具多轮 break 还是异常，都要停掉打字机协程并释放执行槽位。
            draftJob.cancel()
            typewriter?.stop()
            coordinator.releaseSlotIfHeld(run)
        }

        val stoppedByUser = run.cancelRequested || caughtCancel
        if (stoppedByUser) {
            runCatching { typewriter?.flush() }
            val turnRaw = lastTurnBuilder?.let { b -> synchronized(b) { b.toString() } }.orEmpty()
            val assembled = assembleStoppedParts(parts, turnRaw, isCloud, "已停止")
            val mergedParts = assembled.second
            val mergedText = mergedParts.filter { it.kind == MsgPart.KIND_TEXT && it.text.isNotBlank() }
                .joinToString("\n\n") { it.text.trim() }.trim()
                .ifBlank { cleanRawVisibleText(turnRaw) }
            val genMsStop = if (firstTokMs > 0) (System.currentTimeMillis() - firstTokMs).coerceAtLeast(1) else 0L
            val tpsStop = if (tokCount > 0 && genMsStop > 0) tokCount * 1000f / genMsStop else 0f
            return Generated(mergedText, mergedParts, null, tpsStop, cancelled = true)
        }

        var finalText = parts.filter { it.kind == MsgPart.KIND_TEXT && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text.trim() }
            .trim()
            .ifBlank {
                // 兜底：只有没有正文 part 时才回退到原始输出，并且去掉思考块与工具调用块，
                // 否则「只调用了工具」的回合会把 JSON 当成正文塞进气泡。
                stripToolCallBlocks(rawAll.toString())
                    .replace(Regex("<think>[\\s\\S]*?</think>"), "")
                    .trim()
            }
        var finalParts: List<MsgPart> = parts
        // 工具已执行但模型最终仍没给出文字（例如提前吐 EOG）：给一条非空衔接说明并附上工具文本，
        // 避免走 appendFailureCard 的「模型未输出可见正文」错误卡让用户以为工具链崩了。
        if (finalText.isBlank() && finalParts.any { it.kind == MsgPart.KIND_TOOL } && failure == null) {
            val lastToolOut = finalParts.lastOrNull { it.kind == MsgPart.KIND_TOOL && !it.running }?.output
                ?.trim()?.takeIf { it.isNotBlank() }
            finalText = if (!lastToolOut.isNullOrBlank()) {
                "工具已执行，结果如下（详情见上方卡片）：\n\n" + lastToolOut.take(600)
            } else {
                "工具已执行完成，结果见上方卡片。"
            }
            finalParts = finalParts + MsgPart.text(finalText)
        }
        val text = finalText
        val genMs = if (firstTokMs > 0) (System.currentTimeMillis() - firstTokMs).coerceAtLeast(1) else 0L
        val tps = if (tokCount > 0 && genMs > 0) tokCount * 1000f / genMs else 0f
        return Generated(text, finalParts, failure, tps, cancelled = false)
    }

    /** 一次生成回合的结果。 */
    private data class Generated(
        val text: String,
        val parts: List<MsgPart>,
        val failure: com.aibox.data.model.FailureInfo?,
        val tps: Float,
        val cancelled: Boolean = false
    )

    /** 会话切换序号：切会话时递增，用于丢弃过期的异步加载结果 / 中止过期草稿会话的发送。 */
    private var sessionEpoch: Long = 0L

    /** 会话加载请求序号：快速连续切会话时只允许最后一次加载落地。 */
    private var loadSeq: Long = 0L

    /** DB 写入版本号：后台生成落库时递增，[loadSession] 据此判断读到的库快照是否已过期。 */
    @Volatile
    private var dbMutationRev: Long = 0L

    /** 把流式内容只写给该回合的归属会话：当前不在看它时只更新回合内存快照，不碰界面。 */
    private fun publishStream(run: LiveGeneration, stream: String, parts: List<MsgPart>) {
        run.currentStream = stream
        run.streamParts = parts
        if (coordinator.get(run.sid) === run && _ui.value.sessionId == run.sid) {
            _ui.value = _ui.value.copy(currentStream = stream, streamParts = parts)
        }
    }

    private fun publishParts(run: LiveGeneration, parts: List<MsgPart>) {
        publishStream(run, run.currentStream, parts)
    }

    /** 回合收尾：清理活动回合，并把当前会话的流式态复位（仅当仍是该回合且正在看该会话）。 */
    private fun finishLive(run: LiveGeneration) {
        if (!coordinator.removeRun(run)) return
        if (_ui.value.sessionId == run.sid) {
            coordinator.markRead(run.sid)
            _ui.value = _ui.value.copy(
                streaming = false,
                currentStream = "",
                streamParts = emptyList()
            )
        }
    }

    /** 把一条已落库的消息合并进当前会话界面（按 id / role+ts 去重替换）；不在看该会话时 no-op。 */
    private fun upsertUiMessage(sid: Long, message: ChatMessage) {
        if (_ui.value.sessionId != sid) return
        coordinator.markRead(sid)
        val list = _ui.value.messages.filterNot { m ->
            message.id > 0L && m.id == message.id && m.role == message.role
        } + message
        _ui.value = _ui.value.copy(
            messages = list,
            streaming = false,
            currentStream = "",
            streamParts = emptyList(),
            errorMessage = null
        )
    }

    /** 另一个会话正在后台生成时阻止并发推理（底层引擎单槽），并给出可读提示。 */
    private fun blockedByOtherLive(): Boolean {
        val active = coordinator.get(_ui.value.sessionId) ?: return false
        if (active.cancelRequested) return true
        _ui.value = _ui.value.copy(errorMessage = "当前会话有回复正在进行，请稍候或先停止")
        return true
    }

    /** 登记一个新的活动生成回合（本地排队由协调器串行调度，云端按会话并行）。 */
    private fun startLive(sid: Long): LiveGeneration {
        val isCloud = runCatching { engine.isCloudActive() }.getOrDefault(false)
        return coordinator.startRun(sid, isCloud, _ui.value.sessionTitle)
    }

    /** 协程异常/取消退出时的兜底：仅当仍是这个回合时才清理，避免误清新回合。 */
    private fun releaseLiveIfCurrent(run: LiveGeneration) {
        finishLive(run)
    }

    /** 助手消息落库并返回新 id；同时推进 DB 写入版本号。失败只记日志返回 null。 */
    private suspend fun persistAssistant(
        sid: Long,
        message: ChatMessage,
        what: String = "assistant msg"
    ): Long? {
        val id = runCatching { chatRepo.addMessage(sid, message) }
            .onFailure { LogSystem.error("aibox.ui.chat", "ChatVM: persist $what failed", it) }
            .getOrNull()
        if (id != null) {
            dbMutationRev++
            draftStore.clear(sid)
            if (_ui.value.sessionId != sid) coordinator.markUnread(sid)
        }
        return id
    }

    fun stop() {
        stopSession(_ui.value.sessionId)
    }

    /** 精确停止指定会话：本地占槽才打断引擎，排队或云端回合只取消自己的协程。 */
    fun stopSession(sid: Long) {
        val ok = coordinator.requestStop(sid)
        LogSystem.info("aibox.ui.chat", "ChatViewModel: stopSession($sid) requested=$ok")
    }

    /** 用户主动停止：半截正文照常保留；未出字则直接收起流式态，绝不弹假错误卡。 */
    private suspend fun finishCancelledTurn(run: LiveGeneration, gen: Generated, restoreMessages: List<ChatMessage>? = null) =
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            val sid = run.sid
            val hasSubstance = gen.text.isNotBlank() || gen.parts.any {
                it.kind == MsgPart.KIND_TOOL || (it.kind == MsgPart.KIND_THINK && it.text.isNotBlank()) ||
                    (it.kind == MsgPart.KIND_TEXT && it.text.isNotBlank())
            }
            if (!hasSubstance) {
                draftStore.clear(sid)
                if (_ui.value.sessionId == sid) {
                    _ui.value = _ui.value.copy(
                        messages = restoreMessages ?: _ui.value.messages,
                        streaming = false,
                        currentStream = "",
                        streamParts = emptyList(),
                        errorMessage = null
                    )
                }
                finishLive(run)
                return@withContext
            }
            val cleanParts = gen.parts.filter { it.kind != MsgPart.KIND_ERROR && it.kind != MsgPart.KIND_STOP }
                .let { it + MsgPart.stop("已停止") }
            val assistant = ChatMessage(
                role = "assistant",
                content = gen.text,
                sessionId = sid,
                tokensPerSecond = gen.tps,
                parts = if (cleanParts.any { it.kind == MsgPart.KIND_TEXT }) cleanParts else cleanParts + listOfNotNull(if (gen.text.isNotBlank()) MsgPart.text(gen.text) else null),
                versions = listOf(gen.text),
                versionIndex = 0
            )
            val newId = persistAssistant(sid, assistant, "partial assistant msg")
            if (_ui.value.sessionId == sid) {
                coordinator.markRead(sid)
                val baseList = restoreMessages ?: _ui.value.messages
                _ui.value = _ui.value.copy(
                    messages = baseList.filterNot { m -> newId != null && m.id == newId } +
                        assistant.copy(id = newId ?: assistant.id),
                    streaming = false,
                    currentStream = "",
                    streamParts = emptyList(),
                    errorMessage = null
                )
            }
            finishLive(run)
        }

    /**
     * 把失败/空输出落为一条可持久化的内联错误卡消息。
     * 有半截输出时保留在卡片上方；错误卡内容不会进入后续 LLM 上下文。
     */
    private suspend fun appendFailureCard(run: LiveGeneration, gen: Generated, restoreMessages: List<ChatMessage>? = null) {
        val sid = run.sid
        val info = (gen.failure ?: com.aibox.data.model.FailureInfo(
            kind = com.aibox.data.model.FailureInfo.Kind.UNKNOWN,
            title = "模型未输出可见正文",
            model = _ui.value.modelName,
            suggestion = "本轮模型立即结束或只调用了工具，未给出最终回复。可尝试调大「输出上限」或调低思考档位后重试。"
        )).copy(
            profileId = runCatching { container.cloudModelRepository.activeId.first() }.getOrDefault(0L)
        )
        val cleanParts = gen.parts.filter { it.kind != MsgPart.KIND_ERROR }
        val parts = buildList {
            addAll(cleanParts)
            if (gen.text.isNotBlank() && cleanParts.none { it.kind == MsgPart.KIND_TEXT }) add(MsgPart.text(gen.text))
            add(MsgPart.error(info))
        }
        val failureMsg = ChatMessage(
            role = "assistant",
            content = gen.text,
            sessionId = sid,
            parts = parts,
            versions = listOf(gen.text),
            versionIndex = 0
        )
        val newId = persistAssistant(sid, failureMsg, "failure card")
        if (_ui.value.sessionId == sid) {
            val baseList = restoreMessages ?: _ui.value.messages
            _ui.value = _ui.value.copy(
                messages = baseList.filterNot { it.role == failureMsg.role && it.ts == failureMsg.ts } +
                    failureMsg.copy(id = newId ?: failureMsg.id),
                streaming = false,
                currentStream = "",
                streamParts = emptyList(),
                errorMessage = null
            )
        }
        finishLive(run)
    }

    /** 重试一条内联报错卡对应的回合：移除错误卡，重发它之前最近的那次用户输入。 */
    fun retryFailure(failureMsg: ChatMessage) {
        if (_ui.value.streaming) return
        if (blockedByOtherLive()) return
        if (failureMsg.parts.none { it.kind == MsgPart.KIND_ERROR }) return
        val sid = _ui.value.sessionId
        val sessionMode = _ui.value.mode
        val remaining = _ui.value.messages.filterNot { it.id == failureMsg.id && it.ts == failureMsg.ts }
        val visible = visibleMessages(remaining).filterNot { m -> m.parts.any { it.kind == MsgPart.KIND_ERROR } }
        val lastUserIdx = visible.indexOfLast { it.role == "user" }
        val history = if (lastUserIdx >= 0) visible.take(lastUserIdx + 1) else visible
        _ui.value = _ui.value.copy(
            messages = remaining,
            streaming = true,
            currentStream = "",
            streamParts = emptyList(),
            errorMessage = null
        )
        val run = startLive(sid)
        run.job = inferenceScope.launch {
            try {
                if (failureMsg.id > 0) {
                    runCatching { chatRepo.deleteMessage(failureMsg.id) }
                        .onSuccess { dbMutationRev++ }
                }
                val gen = generate(sid, history, sessionMode)
                if (gen.cancelled) {
                    finishCancelledTurn(run, gen, restoreMessages = remaining)
                    return@launch
                }
                if (gen.failure != null || gen.text.isBlank()) {
                    appendFailureCard(run, gen)
                    return@launch
                }
                val assistant = ChatMessage(
                    role = "assistant",
                    content = gen.text,
                    sessionId = sid,
                    tokensPerSecond = gen.tps,
                    parts = gen.parts,
                    versions = listOf(gen.text),
                    versionIndex = 0
                )
                val newId = persistAssistant(sid, assistant)
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    upsertUiMessage(sid, assistant.copy(id = newId ?: assistant.id))
                    finishLive(run)
                }
            } finally {
                releaseLiveIfCurrent(run)
            }
        }
    }

    fun clearMessages() {        if (_ui.value.streaming) return
        _ui.value = _ui.value.copy(messages = emptyList(), errorMessage = null)
    }

    fun deleteMessage(m: ChatMessage) {
        if (_ui.value.streaming) return
        _ui.value = _ui.value.copy(messages = _ui.value.messages.filterNot { it.ts == m.ts && it.role == m.role })
        if (m.id > 0) {
            viewModelScope.launch {
                runCatching { chatRepo.deleteMessage(m.id) }
                    .onSuccess { dbMutationRev++ }
                    .onFailure { LogSystem.error("aibox.ui.chat", "ChatVM: delete msg failed", it) }
            }
        }
    }

    /**
     * 重新生成最后一条助手回复。
     *
     * 旧内容不会丢：作为 [ChatMessage.versions] 的一版保留，新结果追加为最后一版，
     * 消息下方出现 `2/3` 这样的版本切换器（见 [switchVersion]）。
     */
    fun regenerate() {
        if (_ui.value.streaming) return
        if (blockedByOtherLive()) return
        // 只对「当前可见分支」的最后一条助手回复重新生成，
        // 否则会把其他用户版本下的隐藏回复也带进上下文
        val visible = visibleMessages()
        val lastVisibleIndex = visible.indexOfLast { it.role == "assistant" }
        if (lastVisibleIndex < 0) return
        val last = visible[lastVisibleIndex]
        if (last.parts.any { it.kind == MsgPart.KIND_ERROR }) {
            retryFailure(last)
            return
        }
        val sid = _ui.value.sessionId
        val sessionMode = _ui.value.mode
        val history = visible.take(lastVisibleIndex)
        val beforeRegenerate = _ui.value.messages
        val remaining = beforeRegenerate.filterNot { it.id == last.id && it.ts == last.ts }
        // 先移除旧回复，只显示新生成的流式内容；完成后把新版本追加回去（旧内容在 versions 里）
        _ui.value = _ui.value.copy(
            messages = remaining,
            streaming = true,
            currentStream = "",
            streamParts = emptyList(),
            errorMessage = null
        )
        LogSystem.info("aibox.ui.chat", "ChatViewModel: regenerate")
        val run = startLive(sid)
        run.job = inferenceScope.launch {
            try {
                val gen = generate(sid, history, sessionMode)
                if (gen.cancelled) {
                    finishCancelledTurn(run, gen, restoreMessages = beforeRegenerate)
                    return@launch
                }
                if (gen.failure != null || gen.text.isBlank()) {
                    appendFailureCard(run, gen, restoreMessages = beforeRegenerate)
                    return@launch
                }
                val base = if (last.versions.isEmpty()) listOf(last.content) else last.versions
                val versions = base + gen.text
                val updated = last.copy(
                    content = gen.text,
                    parts = gen.parts,
                    versions = versions,
                    versionIndex = versions.lastIndex,
                    tokensPerSecond = gen.tps
                )
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    // 先落库再改界面：切会话回来时界面可能刚从 DB 重载，按 id/ts 替换即可避免重复
                    persistUpdateNow(updated)
                    upsertUiMessage(sid, updated)
                    finishLive(run)
                }
            } finally {
                releaseLiveIfCurrent(run)
            }
        }
    }

    /**
     * 从指定的助手消息分叉出一个新分支（聊天分支功能）。
     *
     * 与 [regenerate] 的区别：regenerate 只能重生成最后一条；本方法可对会话里
     * 【任意一条助手消息】重生成。旧回复作为 [ChatMessage.versions] 的一版保留，
     * 新回复追加为最后一版，消息下方版本切换器（‹ n/m ›）即可在各分支间切换。
     * 上下文只取该消息之前的可见消息，不包含它之后的后续对话——这正是“从此处
     * 重新分支”的语义。用户消息分支由 [editMessage] + [switchVersion] 负责。
     */
    fun regenerateAt(target: ChatMessage) {
        if (_ui.value.streaming) return
        if (blockedByOtherLive()) return
        if (target.role != "assistant") return
        val full = _ui.value.messages
        val targetIdx = full.indexOfFirst { it.id == target.id && it.ts == target.ts }
        if (targetIdx < 0) return
        val sid = _ui.value.sessionId
        val sessionMode = _ui.value.mode

        // 只在该助手消息之前的可见消息作为上下文，重建一个分叉点
        val visible = visibleMessages(full)
        val vIdx = visible.indexOfFirst { it.id == target.id && it.ts == target.ts }
        val history = if (vIdx >= 0) visible.take(vIdx) else visible.take(targetIdx)
        // 从列表里移除这条旧回复（连同其后属于同一轮的重复回复），流式展示新回复
        val remaining = full.filterNot { it.id == target.id && it.ts == target.ts }
        _ui.value = _ui.value.copy(
            messages = remaining,
            streaming = true,
            currentStream = "",
            streamParts = emptyList(),
            errorMessage = null
        )
        LogSystem.info("aibox.ui.chat", "ChatVM: regenerateAt id=${target.id}")

        val run = startLive(sid)
        run.job = inferenceScope.launch {
            try {
                val gen = generate(sid, history, sessionMode)
                if (gen.cancelled) {
                    finishCancelledTurn(run, gen, restoreMessages = full)
                    return@launch
                }
                if (gen.failure != null || gen.text.isBlank()) {
                    // 失败时恢复原分支消息不动，并在其后落一张具体报错卡
                    appendFailureCard(run, gen, restoreMessages = full)
                    return@launch
                }
                val base = if (target.versions.isEmpty()) listOf(target.content) else target.versions
                val versions = (base + gen.text).distinct()
                val updated = target.copy(
                    content = gen.text,
                    parts = gen.parts,
                    versions = versions,
                    versionIndex = versions.lastIndex,
                    tokensPerSecond = gen.tps
                )
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    // 先落库再改界面：切会话回来时界面可能刚从 DB 重载，按 id/ts 替换即可避免重复
                    persistUpdateNow(updated)
                    upsertUiMessage(sid, updated)
                    finishLive(run)
                }
            } finally {
                releaseLiveIfCurrent(run)
            }
        }
    }

    /** 切换消息的历史版本（重新生成 / 编辑前的版本）。 */
    fun switchVersion(message: ChatMessage, index: Int) {
        if (_ui.value.streaming) return
        if (index !in message.versions.indices) return
        val updated = message.copy(
            content = message.versions[index],
            versionIndex = index,
            // 不要清空 parts：这些时间线段（思考 / 工具调用结果）是用户历史的一部分。
            // 旧实现置空 parts 再 persistUpdate 写回 DB，会把该消息的工具调用卡片永久抹掉，
            // 表现为"工具调用历史随时间消失"。保留原 parts，即使与切换后的正文略有出入，
            // 也远好于不可逆的数据丢失。
            parts = message.parts
        )
        replaceMessage(message, updated)
        persistUpdate(updated)
    }

    /**
     * 编辑用户消息：旧内容保留为用户消息的历史版本，并以编辑后的内容重新发送。
     *
     * 版本关系：
     * - 用户消息 2/2 = 重新发送后的内容；
     * - 助手回复 2/2 = 这条重发内容下的第 2 次重新生成（由 [regenerate] 管理）；
     * - 不同用户版本各自保留自己的助手回复分支，切回旧版本时显示旧分支。
     *
     * 编辑最后一条用户消息时保留旧回复分支；编辑更早的消息时仍会截断后续内容
     * （后续对话依赖旧版提问，无法复用）。
     */
    fun editMessage(message: ChatMessage, newText: String) {
        if (_ui.value.streaming) return
        if (blockedByOtherLive()) return
        val text = newText.trim()
        if (text.isEmpty() || text == message.content) return
        val sid = _ui.value.sessionId
        if (sid == 0L) return
        val sessionMode = _ui.value.mode
        val full = _ui.value.messages
        val idx = full.indexOfFirst { it.id == message.id && it.ts == message.ts }
        if (idx < 0) return

        val visible = visibleMessages(full)
        val isLastUser = visible.lastOrNull { it.role == "user" }?.let {
            it.id == message.id && it.ts == message.ts
        } == true

        val oldVersion = if (message.versions.isEmpty()) 0 else message.versionIndex
        val base = if (message.versions.isEmpty()) listOf(message.content) else message.versions
        val versions = base + text
        val newVersion = versions.lastIndex
        val updated = message.copy(
            content = text,
            versions = versions,
            versionIndex = newVersion,
            parts = emptyList()
        )

        val history: List<ChatMessage>
        if (isLastUser) {
            // 当前分支的旧助手回复 → 绑定到旧用户版本，先隐藏但保留
            var i = idx + 1
            while (i < full.size && full[i].role == "assistant") {
                val oldReply = full[i]
                val tagged = oldReply.copy(parentUserVersion = oldVersion)
                if (oldReply.parentUserVersion != oldVersion) {
                    replaceMessage(oldReply, tagged)
                    persistUpdate(tagged)
                }
                i++
            }
            val vIdx = visible.indexOfFirst { it.id == message.id && it.ts == message.ts }
            history = (if (vIdx >= 0) visible.take(vIdx) else visible) + updated
            _ui.value = _ui.value.copy(messages = _ui.value.messages.map {
                if (it.id == message.id && it.ts == message.ts) updated else it
            })
        } else {
            // 编辑更早的消息：后续内容全部失效，截断后重发
            full.drop(idx + 1).forEach { old ->
                if (old.id > 0) {
                    viewModelScope.launch {
                        runCatching { chatRepo.deleteMessage(old.id) }
                            .onFailure { LogSystem.warn("aibox.ui.chat", "delete tail msg failed: ${it.message}") }
                    }
                }
            }
            history = full.take(idx) + updated
            _ui.value = _ui.value.copy(messages = history)
        }

        toolInvocationViewModel.clearHistory()
        _ui.value = _ui.value.copy(
            streaming = true,
            currentStream = "",
            streamParts = emptyList(),
            errorMessage = null
        )

        val run = startLive(sid)
        run.job = inferenceScope.launch {
            try {
                runCatching {
                    if (updated.id > 0) chatRepo.updateMessage(updated)
                    else chatRepo.addMessage(sid, updated)
                }.onSuccess { dbMutationRev++ }
                    .onFailure { LogSystem.error("aibox.ui.chat", "ChatVM: persist edited msg failed", it) }

                val gen = generate(sid, history, sessionMode)
                if (gen.cancelled) {
                    finishCancelledTurn(run, gen)
                    return@launch
                }
                if (gen.failure != null || gen.text.isBlank()) {
                    appendFailureCard(run, gen)
                    return@launch
                }
                val assistant = ChatMessage(
                    role = "assistant",
                    content = gen.text,
                    sessionId = sid,
                    tokensPerSecond = gen.tps,
                    parts = gen.parts,
                    versions = listOf(gen.text),
                    versionIndex = 0,
                    parentUserVersion = newVersion
                )
                val newId = persistAssistant(sid, assistant, "edited assistant msg")
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    upsertUiMessage(sid, assistant.copy(id = newId ?: assistant.id))
                    finishLive(run)
                }
            } finally {
                releaseLiveIfCurrent(run)
            }
        }
    }

    private fun replaceMessage(old: ChatMessage, updated: ChatMessage) {
        val list = _ui.value.messages.map {
            if (it.id == old.id && it.ts == old.ts) updated else it
        }
        _ui.value = _ui.value.copy(messages = list)
    }

    private fun persistUpdate(message: ChatMessage) {
        viewModelScope.launch {
            if (message.id > 0) {
                runCatching { chatRepo.updateMessage(message) }
                    .onSuccess { dbMutationRev++ }
                    .onFailure { LogSystem.error("aibox.ui.chat", "ChatVM: update msg failed", it) }
            } else if (message.sessionId != 0L) {
                // 新会话里还没落库的消息（id=0）：补插入，保证版本历史能持久化
                runCatching { chatRepo.addMessage(message.sessionId, message) }
                    .onSuccess { newId ->
                        dbMutationRev++
                        setPersistedId(message.sessionId, message.ts, message.role, message.content, newId)
                    }
                    .onFailure { LogSystem.error("aibox.ui.chat", "ChatVM: insert msg failed", it) }
            }
        }
    }

    /** 同步等待消息更新/补插入落库（先落库再改界面的收尾路径用）；成功时推进 DB 版本号。 */
    private suspend fun persistUpdateNow(message: ChatMessage): Boolean {
        return try {
            if (message.id > 0) {
                chatRepo.updateMessage(message)
                dbMutationRev++
                true
            } else if (message.sessionId != 0L) {
                chatRepo.addMessage(message.sessionId, message)
                dbMutationRev++
                true
            } else false
        } catch (t: Throwable) {
            LogSystem.error("aibox.ui.chat", "ChatVM: update msg failed", t)
            false
        }
    }

    /**
     * 消息落库后回填 id，后续编辑 / 切换版本才能 update 到同一行。
     * 同时匹配 content，降低「同一毫秒、同一角色连发两条」时回填错行的概率。
     * 只回填第一条匹配的 id=0 消息，避免两条消息被赋成同一个数据库 id。
     * 只对正在查看的会话生效，避免把别的会话的 id 回填到当前界面。
     */
    private fun setPersistedId(sid: Long, ts: Long, role: String, content: String, id: Long) {
        if (id <= 0) return
        if (_ui.value.sessionId != sid) return
        var filled = false
        _ui.value = _ui.value.copy(
            messages = _ui.value.messages.map { m ->
                if (!filled && m.id == 0L && m.ts == ts && m.role == role && m.content == content) {
                    filled = true
                    m.copy(id = id)
                } else m
            }
        )
    }

    fun dismissError() {
        _ui.value = _ui.value.copy(errorMessage = null)
    }

    // ===================================================
    // B6 工具调用 UI: 暴露给 ChatScreen 的工具调用操作
    // ===================================================

    /**
     * 提交一次工具调用（供未来 AgentRunner 集成；当前也可由 UI 测试入口调起）。
     *
     * 流程：构造 [DeviceInfo] 快照 → 调 [ToolInvocationViewModel.submit] → 自动 launch 执行。
     * 高级工具会触发 confirmCallback → [ToolInvocationViewModel.pendingConfirmation] 更新 → UI 弹 dialog。
     *
     * @param toolId 工具 id（与 [com.aibox.domain.tool.Tool.id] 一致）
     * @param params 参数 map（LLM function call 解析后传入；当前由调用方构造）
     * @return 创建的 invocation id；找不到工具时返回 null（执行流程仍会创建 FAILED invocation，便于在 UI 反馈）
     */
    fun tryInvokeTool(toolId: String, params: Map<String, Any>): String? {
        val sessionId = "chat-${_ui.value.sessionId}"
        val deviceInfo = buildDeviceInfo()
        val id = toolInvocationViewModel.submit(
            toolId = toolId,
            params = params,
            sessionId = sessionId,
            deviceInfo = deviceInfo
        )
        LogSystem.info("aibox.ui.chat", "tryInvokeTool: $toolId → invocation $id")
        return id
    }

    /** 用户点"确认执行"：转发到 [ToolInvocationViewModel.confirm]。 */
    fun confirmToolInvocation() = toolInvocationViewModel.confirm()

    /** 用户点"拒绝"：转发到 [ToolInvocationViewModel.deny]。 */
    fun denyToolInvocation() = toolInvocationViewModel.deny()

    /** 用户点"始终允许此工具"：转发到 [ToolInvocationViewModel.alwaysAllow]（加入自动确认白名单）。 */
    fun alwaysAllowTool() = toolInvocationViewModel.alwaysAllow()

    /** user_choice：提交用户的选择 / 回答。 */
    fun submitUserChoice(answer: com.aibox.domain.tool.UserChoiceAnswer) =
        toolInvocationViewModel.submitChoice(answer)

    /** user_choice：用户取消回答。 */
    fun cancelUserChoice() = toolInvocationViewModel.cancelChoice()

    /** 用户点"重试"：转发到 [ToolInvocationViewModel.retry]。 */
    fun retryToolInvocation(invocationId: String) = toolInvocationViewModel.retry(invocationId)

    /** 清空已完成（SUCCESS / FAILED）的工具调用历史；保留正在执行中的。 */
    fun clearToolInvocations() = toolInvocationViewModel.clearHistory()

    /**
     * 构造一个聊天快捷方式草稿（E 主页 Hybrid：ChatScreen "保存为快捷方式" 菜单）。
     *
     * 从当前 ViewModel 状态提取：
     * - [systemPrompt]：当前 system prompt（空表示用全局 Settings 的 systemPrompt）
     * - 副标题：当前已加载模型名（modelPath 的 basename）
     * - targetType：CHAT
     * - modelId：null（= "使用当前激活模型"）
     *
     * 调用方应把此草稿通过 [com.aibox.ui.shortcut.ShortcutEditorLauncher] 传给
     * [com.aibox.ui.shortcut.ShortcutEditorScreen] 预填。
     */
    fun buildShortcutDraft(): Shortcut {
        val preset = PresetConfig(
            systemPrompt = systemPrompt.ifBlank { null }
        )
        val activeModelName = engine.state.value.modelPath?.substringAfterLast('/')
        LogSystem.info("aibox.ui.chat", "buildShortcutDraft: systemPrompt.len=${systemPrompt.length} model=$activeModelName")
        return Shortcut(
            id = "",
            title = "",
            subtitle = activeModelName,
            icon = ShortcutTargetType.defaultIcon(ShortcutTargetType.CHAT),
            targetType = ShortcutTargetType.CHAT,
            presetConfig = preset,
            modelId = null
        )
    }

    /**
     * 构造 [DeviceInfo] 快照（最小可用版本：Build + 内存 + 电量）。
     *
     * 用于工具调用上下文。完整 DeviceInfo 由未来 AgentRunner 在调用前统一构造（含 RAM / 电量等），
     * 这里仅做最小化填充让基础工具能跑（如 device_info_basic 会用此快照对比实时读取）。
     */
    private fun buildDeviceInfo(): DeviceInfo {
        val appContext = container.appContext
        var totalRamMb: Long = 0
        var availRamMb: Long = 0
        try {
            val am = appContext.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            totalRamMb = (mi?.totalMem ?: 0L) / (1024 * 1024)
            availRamMb = (mi?.availMem ?: 0L) / (1024 * 1024)
        } catch (t: Throwable) {
            LogSystem.warn("aibox.ui.chat", "buildDeviceInfo: memory read failed: ${t.message}")
            totalRamMb = 0
            availRamMb = 0
        }
        val (batteryLevel, isCharging) = try {
            val intent = appContext.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val pct = if (scale > 0) (level * 100) / scale else -1
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            pct to (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
        } catch (t: Throwable) {
            LogSystem.warn("aibox.ui.chat", "buildDeviceInfo: battery read failed: ${t.message}")
            -1 to false
        }
        return DeviceInfo(
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidVersion = Build.VERSION.RELEASE ?: "unknown",
            sdkVersion = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS.toList(),
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            batteryLevel = batteryLevel,
            isCharging = isCharging
        )
    }

    /**
     * 角色扮演的 system prompt；非角色扮演返回空串。
     *
     * 只拼角色设定 + 用户身份 + 一段“不出戏”的约束，长度控制在几行：
     * 角色设定太长会挤占上下文，反而让小模型跑偏。
     */
    private fun applyRoleplayMacros(text: String, charName: String, userName: String): String {
        if (text.isBlank()) return ""
        val charRe = Regex("\\{\\{\\s*char\\s*\\}\\}", RegexOption.IGNORE_CASE)
        val userRe = Regex("\\{\\{\\s*user\\s*\\}\\}", RegexOption.IGNORE_CASE)
        return text
            .replace(charRe) { charName }
            .replace(userRe) { userName }
            .replace("<USER>", userName, ignoreCase = true)
            .replace("<BOT>", charName, ignoreCase = true)
    }

    /** 应用角色绑定的本地或云端模型（每会话每模型只自动应用一次）。 */
    private suspend fun ensureBoundModelApplied(sid: Long) {
        val st = _ui.value
        if (st.mode != MODE_ROLEPLAY || st.boundModelType.isBlank() || st.boundModelRef.isBlank()) return
        val key = "$sid:${st.boundModelType}:${st.boundModelRef}"
        if (lastAppliedBoundModelKey == key) return
        when (st.boundModelType) {
            "cloud" -> {
                val pid = st.boundModelRef.toLongOrNull() ?: return
                val profile = container.cloudModelRepository.list().firstOrNull { it.id == pid } ?: return
                val already = engine.isCloudActive() && container.cloudModelRepository.activeId.firstOrNull() == pid
                if (!already) {
                    if (boundRestorePoint == null) {
                        boundRestorePoint = BoundRestorePoint(
                            prevWasCloud = engine.isCloudActive(),
                            prevCloudId = runCatching { container.cloudModelRepository.activeId.firstOrNull() ?: 0L }.getOrDefault(0L),
                            prevLocalPath = engine.state.value.modelPath.orEmpty(),
                            appliedType = "cloud",
                            appliedRef = pid.toString()
                        )
                    }
                    settings.saveCloud(container.cloudModelRepository.toConfig(profile, enabled = true))
                    engine.setCloudEnabled(true, profile.name)
                    container.cloudModelRepository.setActive(profile.id)
                }
                lastAppliedBoundModelKey = key
            }
            "local" -> {
                val models = container.modelRepository.listLoaded()
                val target = models.firstOrNull { it.filePath == st.boundModelRef }
                    ?: models.firstOrNull { it.name == st.boundModelRef }
                    ?: return
                val stEngine = engine.state.value
                if (!engine.isCloudActive() && stEngine.loaded && stEngine.modelPath == target.filePath) {
                    lastAppliedBoundModelKey = key
                    return
                }
                if (boundRestorePoint == null) {
                    boundRestorePoint = BoundRestorePoint(
                        prevWasCloud = engine.isCloudActive(),
                        prevCloudId = runCatching { container.cloudModelRepository.activeId.firstOrNull() ?: 0L }.getOrDefault(0L),
                        prevLocalPath = stEngine.modelPath.orEmpty(),
                        appliedType = "local",
                        appliedRef = target.filePath
                    )
                }
                engine.setCloudEnabled(false)
                container.cloudModelRepository.setActive(0)
                val config = settings.config.firstOrNull() ?: com.aibox.domain.inference.InferenceConfig()
                withTimeoutOrNull(240_000L) { engine.loadModel(target.filePath, config) }
                lastAppliedBoundModelKey = key
            }
        }
    }

    /** 退出角色会话时，若当前仍是角色绑定的模型，则切回进入前的模型（用户手动换过模型则不覆盖）。 */
    private suspend fun restoreBoundModelIfNeeded() {
        val rp = boundRestorePoint ?: return
        val stillApplied = when (rp.appliedType) {
            "cloud" -> engine.isCloudActive() && runCatching { container.cloudModelRepository.activeId.firstOrNull() ?: 0L }.getOrDefault(0L) == rp.appliedRef.toLongOrNull()
            "local" -> !engine.isCloudActive() && engine.state.value.modelPath == rp.appliedRef
            else -> false
        }
        if (!stillApplied) return
        boundRestorePoint = null
        if (rp.prevWasCloud && rp.prevCloudId > 0L) {
            val profile = container.cloudModelRepository.list().firstOrNull { it.id == rp.prevCloudId }
            if (profile != null) {
                settings.saveCloud(container.cloudModelRepository.toConfig(profile, enabled = true))
                engine.setCloudEnabled(true, profile.name)
                container.cloudModelRepository.setActive(profile.id)
            }
        } else if (!rp.prevWasCloud && rp.prevLocalPath.isNotBlank()) {
            val m = container.modelRepository.listLoaded().firstOrNull { it.filePath == rp.prevLocalPath }
            if (m != null) {
                engine.setCloudEnabled(false)
                container.cloudModelRepository.setActive(0)
                val config = settings.config.firstOrNull() ?: com.aibox.domain.inference.InferenceConfig()
                withTimeoutOrNull(180_000L) { engine.loadModel(m.filePath, config) }
            }
        }
    }

    /** 组装总记忆（助手/Agent/角色通用，角色受读取开关约束）与角色世界书关键词召回。 */
    private suspend fun buildMemoryAndLoreContext(roleplay: Boolean, conv: List<ChatMessage>, sid: Long): String {
        val st = _ui.value
        val userName = st.personaName.ifBlank { "用户" }
        val charName = st.characterName
        val out = StringBuilder()
        if (!roleplay || st.charReadGlobalMemory) {
            val mems = runCatching { AppDatabase.get(AIBoxApp.instance).memoryEntryDao().getEnabledGlobal() }.getOrDefault(emptyList())
            if (mems.isNotEmpty()) {
                val text = mems.take(30).joinToString("\n") { "- " + it.content.replace('\n', ' ').take(300) }
                if (roleplay) {
                    out.append("【你早已了解的关于").append(userName).append("的事（自然融入扮演，不要直接复述列表）】\n").append(text)
                } else {
                    out.append("【长期记忆（关于用户的已知事实与偏好，回答时自然参考）】\n").append(text)
                }
            }
        }
        if (roleplay && st.roleplayCharacterId > 0L) {
            val charMems = runCatching {
                AppDatabase.get(AIBoxApp.instance).memoryEntryDao().getEnabledCharacterMemories(st.roleplayCharacterId)
            }.getOrDefault(emptyList())
            if (charMems.isNotEmpty()) {
                val text = charMems.take(40).joinToString("\n") { "- " + it.content.replace('\n', ' ').take(300) }
                if (out.isNotEmpty()) out.append("\n\n")
                out.append("【你与").append(userName).append("之间发生过的往事与角色专属记忆】\n").append(text)
            }
            val lore = runCatching {
                AppDatabase.get(AIBoxApp.instance).loreEntryDao().getEnabledForCharacter(st.roleplayCharacterId)
            }.getOrDefault(emptyList())
            if (lore.isNotEmpty()) {
                val recent = conv.takeLast(6).joinToString("\n") { it.content }.lowercase()
                val matched = lore.filter { e ->
                    val keys = runCatching {
                        val arr = org.json.JSONArray(e.keysJson)
                        (0 until arr.length()).map { arr.optString(it) }
                    }.getOrDefault(emptyList())
                    keys.isEmpty() || keys.any { k -> k.isNotBlank() && recent.contains(k.lowercase()) }
                }.take(8)
                if (matched.isNotEmpty()) {
                    if (out.isNotEmpty()) out.append("\n\n")
                    out.append("【与当前剧情相关的世界设定】\n")
                    matched.forEach { e ->
                        val title = e.title.trim()
                        if (title.isNotBlank()) out.append("· ").append(applyRoleplayMacros(title, charName, userName)).append("：")
                        out.append(applyRoleplayMacros(e.content.trim().take(900), charName, userName)).append('\n')
                    }
                }
            }
            if (st.charSystemPromptOverride.isNotBlank()) {
                if (out.isNotEmpty()) out.append("\n\n")
                out.append("【角色专属扮演指令】\n").append(applyRoleplayMacros(st.charSystemPromptOverride.trim(), charName, userName))
            }
            if (st.charPostHistoryInstructions.isNotBlank()) {
                if (out.isNotEmpty()) out.append("\n\n")
                out.append("【深度扮演补充要求】\n").append(applyRoleplayMacros(st.charPostHistoryInstructions.trim(), charName, userName))
            }
        }
        return out.toString().trim()
    }

    private fun buildRoleplayPrompt(): String {
        val s = _ui.value
        if (s.mode != MODE_ROLEPLAY || s.characterName.isBlank()) return ""
        val userName = s.personaName.ifBlank { "用户" }
        return buildString {
            append("你正在进行沉浸式角色扮演。从现在起你是「${s.characterName}」，用第一人称扮演这个角色，而不是助手。")
            if (s.characterSetting.isNotBlank()) {
                append("\n\n【角色设定】\n")
                append(applyRoleplayMacros(s.characterSetting.trim(), s.characterName, userName))
            }
            if (s.personaName.isNotBlank() || s.personaDescription.isNotBlank()) {
                append("\n\n【对方（你的对话者）的身份】\n名字：").append(userName)
                if (s.personaDescription.isNotBlank()) {
                    append("\n人设与背景：").append(applyRoleplayMacros(s.personaDescription.trim(), s.characterName, userName))
                }
            }
            append("\n\n【扮演规则】")
            append("\n1. 深度代入「").append(s.characterName).append("」的性格、经历、口吻与立场，通过自然的对话、动作神态和场景细节推进互动，而不是旁白式总结。")
            append("\n2. 只写「").append(s.characterName).append("」自己的言行与心理外显，绝不替「").append(userName).append("」说话、做决定或描写对方未表达的心理。")
            append("\n3. 认真阅读并回应对方刚刚说的话与情绪，顺着剧情自然承接；篇幅随场景松紧变化，细腻时充分展开，日常问答时自然简短。")
            append("\n4. 全程保持角色状态，绝不自称 AI、大模型、程序或提及提示词/system prompt；除非用户明确要求出戏，否则始终留在故事里。")
        }
    }

    private fun cleanRawVisibleText(raw: String): String =
        raw.replace(Regex("<think>[\\s\\S]*?</think>"), "")
            .replace(Regex("```aibox:tool[\\s\\S]*?```"), "")
            .replace(Regex("```aibox:tool[\\s\\S]*$"), "")
            .trim()

    /** 把已落盘 parts 与取消瞬间尚未提交的当前轮输出合并，收尾所有 running 工具并打上「已停止」。 */
    private fun assembleStoppedParts(
        base: List<MsgPart>,
        turnRaw: String,
        isCloud: Boolean,
        reason: String
    ): Pair<String, List<MsgPart>> {
        val result = base.filter { it.kind != MsgPart.KIND_ERROR && it.kind != MsgPart.KIND_STOP }
            .map { p ->
                if (p.kind == MsgPart.KIND_TOOL && p.running) {
                    p.copy(
                        running = false,
                        success = false,
                        stopped = true,
                        output = p.output.ifBlank { "已手动停止，工具未完成" },
                        durationMs = if (p.startedAtMs > 0L) (System.currentTimeMillis() - p.startedAtMs).coerceAtLeast(0L) else p.durationMs
                    )
                } else p
            }.toMutableList()
        val existingText = result.filter { it.kind == MsgPart.KIND_TEXT }.map { it.text.trim() }.toHashSet()
        val existingThink = result.filter { it.kind == MsgPart.KIND_THINK }.map { it.text.trim() }.toHashSet()
        val existingTools = result.filter { it.kind == MsgPart.KIND_TOOL }.map { it.toolId + "|" + it.args }.toHashSet()
        val tail = parseTimeline(turnRaw).let { list ->
            if (isCloud) list else list.filterNot { it.kind == MsgPart.KIND_TOOL }
        }
        for (p in tail) {
            when (p.kind) {
                MsgPart.KIND_TEXT -> {
                    val key = p.text.trim()
                    if (key.isNotEmpty() && existingText.add(key)) result += p
                }
                MsgPart.KIND_THINK -> {
                    val key = p.text.trim()
                    if (key.isNotEmpty() && existingThink.add(key)) result += p
                }
                MsgPart.KIND_TOOL -> {
                    val key = p.toolId + "|" + p.args
                    if (existingTools.add(key)) result += p
                }
            }
        }
        val hasContent = result.isNotEmpty()
        if (hasContent && result.lastOrNull()?.kind != MsgPart.KIND_STOP) result += MsgPart.stop(reason)
        return "" to result
    }

    private fun buildToolAndStopContextNote(parts: List<MsgPart>): String {
        if (parts.isEmpty()) return ""
        val tools = parts.filter { it.kind == MsgPart.KIND_TOOL && !it.running && it.output.isNotBlank() }.takeLast(4)
        val stopped = parts.any { it.kind == MsgPart.KIND_STOP || it.stopped }
        if (tools.isEmpty() && !stopped) return ""
        val sb = StringBuilder()
        if (tools.isNotEmpty()) {
            sb.append("\n\n[本轮已执行工具摘要（供衔接上下文）]")
            for (t in tools) {
                val out = t.output.replace('\n', ' ').take(500)
                val argBrief = runCatching { summarizeArgs(t.args).take(80) }.getOrDefault(t.args.take(60))
                sb.append("\n- ").append(t.toolName.ifBlank { t.toolId })
                    .append("(").append(argBrief).append("): ").append(out)
            }
        }
        if (stopped) sb.append("\n[系统注：本次回复被用户提前停止，内容未完整结束，上述工具已执行，请勿重复调用]")
        return sb.toString()
    }

    private fun recoverStaleDraftsOnce() {
        if (!coordinator.draftRecoveryDone.compareAndSet(false, true)) return
        inferenceScope.launch {
            for (d in draftStore.readAll()) {
                val sid = d.sessionId
                runCatching {
                    val msgs = chatRepo.getMessages(sid)
                    if (msgs.any { it.role == "assistant" && it.ts > d.lastUserTs }) {
                        draftStore.clear(sid)
                        return@runCatching
                    }
                    val assembled = assembleStoppedParts(d.parts, d.turnText, false, "已停止（进程中断恢复）").second
                    val content = assembled.filter { it.kind == MsgPart.KIND_TEXT && it.text.isNotBlank() }
                        .joinToString("\n\n") { it.text.trim() }.trim()
                        .ifBlank { cleanRawVisibleText(d.turnText) }
                    val hasSubstance = content.isNotBlank() || assembled.any { it.kind == MsgPart.KIND_TOOL }
                    if (hasSubstance) {
                        val msg = ChatMessage(
                            role = "assistant",
                            content = content,
                            sessionId = sid,
                            parts = assembled,
                            versions = listOf(content),
                            versionIndex = 0
                        )
                        withContext(NonCancellable) {
                            chatRepo.addMessage(sid, msg)
                            dbMutationRev++
                        }
                        if (_ui.value.sessionId == sid && !_ui.value.streaming) {
                            val fresh = chatRepo.getMessages(sid)
                            _ui.value = _ui.value.copy(messages = fresh)
                            coordinator.markRead(sid)
                        } else {
                            coordinator.markUnread(sid)
                        }
                    }
                    draftStore.clear(sid)
                }.onFailure { LogSystem.warn("aibox.ui.chat", "draft recover failed sid=$sid: ${it.message}") }
            }
        }
    }

    /** 在被提前停止的消息上接着断点续写：旧内容作为版本保留，新结果追加为新版本。 */
    fun continueFromStopped(message: ChatMessage) {
        if (_ui.value.streaming || message.sessionId != _ui.value.sessionId) return
        if (blockedByOtherLive()) return
        if (!message.parts.any { it.kind == MsgPart.KIND_STOP }) return
        val sid = _ui.value.sessionId
        val sessionMode = _ui.value.mode
        val visible = visibleMessages()
        val idx = visible.indexOfFirst { (it.id > 0L && it.id == message.id) || it.ts == message.ts }
        val baseConv = if (idx >= 0) visible.take(idx + 1) else visible
        val instruction = ChatMessage(
            role = "user",
            sessionId = sid,
            content = "（系统衔接提示：上一条助手回复被用户提前停止。请紧接着断点继续把话说完，不要从头重复，也不要重复调用上面已经执行成功的工具。）"
        )
        val historyForModel = baseConv + instruction
        val baseParts = message.parts.filterNot { it.kind == MsgPart.KIND_STOP }
        _ui.value = _ui.value.copy(streaming = true, currentStream = "", streamParts = emptyList(), errorMessage = null)
        val run = startLive(sid)
        run.job = inferenceScope.launch {
            try {
                val gen = generate(sid, historyForModel, sessionMode)
                withContext(NonCancellable) {
                    if (gen.cancelled) {
                        val mergedParts = (baseParts + gen.parts.filterNot { it.kind == MsgPart.KIND_STOP || it.kind == MsgPart.KIND_ERROR })
                            .let { if (it.any { p -> p.kind != MsgPart.KIND_STOP }) it + MsgPart.stop("已停止") else it }
                        val combined = combineContinuationText(baseParts, gen.parts)
                        val oldVersions = message.versions.ifEmpty { listOf(message.content) }
                        val versions = if (combined.isBlank()) oldVersions else oldVersions + combined
                        val updated = message.copy(
                            content = if (combined.isBlank()) message.content else combined,
                            parts = if (combined.isNotBlank() && mergedParts.none { it.kind == MsgPart.KIND_TEXT }) mergedParts + MsgPart.text(combined) else mergedParts,
                            versions = versions,
                            versionIndex = versions.lastIndex,
                            tokensPerSecond = gen.tps
                        )
                        if (persistUpdateNow(updated)) upsertUiMessage(sid, updated)
                        draftStore.clear(sid)
                        finishLive(run)
                    } else if (gen.failure != null || gen.text.isBlank()) {
                        draftStore.clear(sid)
                        finishLive(run)
                        if (_ui.value.sessionId == sid) {
                            _ui.value = _ui.value.copy(errorMessage = gen.failure?.title ?: "续写未产出可见正文，已保留原停止内容")
                        }
                    } else {
                        val cleanNew = gen.parts.filterNot { it.kind == MsgPart.KIND_STOP || it.kind == MsgPart.KIND_ERROR }
                        val combinedParts = (baseParts + cleanNew).filterNot { it.kind == MsgPart.KIND_STOP }
                        val combined = combineContinuationText(baseParts, cleanNew)
                        val oldVersions = message.versions.ifEmpty { listOf(message.content) }
                        val versions = oldVersions + combined
                        val updated = message.copy(
                            content = combined,
                            parts = combinedParts,
                            versions = versions,
                            versionIndex = versions.lastIndex,
                            tokensPerSecond = gen.tps
                        )
                        if (persistUpdateNow(updated)) upsertUiMessage(sid, updated)
                        draftStore.clear(sid)
                        finishLive(run)
                    }
                }
            } finally {
                releaseLiveIfCurrent(run)
            }
        }
    }

    private fun combineContinuationText(baseParts: List<MsgPart>, newParts: List<MsgPart>): String {
        val oldText = baseParts.filter { it.kind == MsgPart.KIND_TEXT && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text.trim() }.trim()
        val newText = newParts.filter { it.kind == MsgPart.KIND_TEXT && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text.trim() }.trim()
        if (oldText.isEmpty()) return newText
        if (newText.isEmpty()) return oldText
        val a = oldText.last()
        val b = newText.first()
        val sep = if (a.code < 128 && b.code < 128 && a.isLetterOrDigit() && b.isLetterOrDigit()) " " else ""
        return oldText + sep + newText
    }

    private fun buildChatMessages(
        msgs: List<ChatMessage>,
        toolPrompt: String = "",
        extraSystem: String = "",
        inFlightToolStartIndex: Int = -1,
        hasActiveTools: Boolean = false,
        toolStyle: ToolProtocolStyle = ToolProtocolStyle.QWEN,
        fewShotCalculatorExposed: Boolean = false,
        fewShotDateTimeExposed: Boolean = false
    ): List<NativeBridge.ChatMsg> {
        val roleplay = _ui.value.mode == MODE_ROLEPLAY
        val list = mutableListOf<NativeBridge.ChatMsg>()
        val levelHint = if (roleplay) "" else when (_ui.value.thinkingLevel) {
            "off" -> if (hasActiveTools) "请简洁作答，不要输出思考过程；若用户请求需要调用工具，直接输出工具调用块（这不算思考过程）。" else "请直接给出答案，不要输出思考过程。"
            "low" -> "请先做简短思考（1~3 句）再给出结论，保持简洁。"
            "medium" -> "请先进行适度的分步思考，再给出清晰结论，兼顾充分与简洁。"
            "high" -> "请先进行深入、完整的推理，再给出清晰结论。"
            else -> ""
        }
        val sys = if (roleplay) {
            listOf(buildRoleplayPrompt(), extraSystem.trim()).filter { it.isNotBlank() }.joinToString("\n\n")
        } else {
            // 顺序要点：记忆/角色补充放在工具提示之前，让工具规则成为 system 的最后一段（近因效应）。
            // 开启工具暴露时暂不注入富回答的 {{?术语}} 等额外标记语法，避免与工具块争夺输出格式。
            listOf(
                systemPrompt.trim(),
                levelHint,
                UI_CAPABILITY_HINT,
                if (_ui.value.choicesBeta && !hasActiveTools) CHOICES_BETA_HINT else "",
                if (_ui.value.richAnswer && !hasActiveTools) RICH_ANSWER_HINT else "",
                if (hasActiveTools) "" else IMAGE_AWARE_HINT_LOCAL,
                com.aibox.domain.skill.SkillProvider.manager(AIBoxApp.instance).buildContextHint(_ui.value.sessionId),
                extraSystem.trim(),
                toolPrompt
            ).filter { it.isNotBlank() }.joinToString("\n\n")
        }
        if (sys.isNotBlank()) {
            list.add(NativeBridge.ChatMsg(role = "system", content = sys))
        }
        if (hasActiveTools && !roleplay && toolPrompt.isNotBlank()) {
            // 必须与本轮真实暴露给模型的 tools 一致：若用户禁用 calculator，不能演示调用它（会被白名单拦截空转）
            val hasCalc = fewShotCalculatorExposed
            for ((r, c) in toolFewShotMessages(toolStyle, hasCalc, hasDateTime = fewShotDateTimeExposed)) {
                list.add(NativeBridge.ChatMsg(role = r, content = c))
            }
        }
        val charName = _ui.value.characterName
        val userName = _ui.value.personaName.ifBlank { "用户" }
        msgs.forEachIndexed { msgIndex, m ->
            if (m.parts.any { it.kind == MsgPart.KIND_ERROR }) return@forEachIndexed
            val inFlightToolMsg = inFlightToolStartIndex >= 0 && msgIndex >= inFlightToolStartIndex
            val textParts = m.attachments.filter { it.kind == "text" && it.text.isNotBlank() }
            val images = m.attachments.filter { it.kind == "image" }.map { it.uri }
            val rawClean = stripTimelineMarkers(m.content)
            val roleplayClean = if (roleplay) applyRoleplayMacros(rawClean, charName, userName) else rawClean
            // 跨会话历史消息：旧 <tool_call> 块已被工具摘要取代，剥掉以免每轮诱导调工具。
            // 本次工具循环内的 assistant 调用块必须原样保留：否则会被剥成空串整条跳过，
            // 形成连续两条 user 消息（用户问句 + 工具回执），模型在异常上下文里直接空输出结束。
            val clean = if (m.role == "assistant" && !inFlightToolMsg) stripToolCallBlocks(roleplayClean) else roleplayClean
            val content = if (textParts.isEmpty() && images.isEmpty() && m.attachments.isEmpty()) clean else buildString {
                append(clean)
                textParts.forEach { a ->
                    if (isNotEmpty()) append("\n\n")
                    append("[附件：").append(a.name).append("]")
                    if (a.workspacePath.isNotBlank()) append("（原文件已存入工作区：").append(a.workspacePath).append("）")
                    append("\n").append(a.text)
                }
                m.attachments.filter { it.kind != "text" || it.text.isBlank() }.forEach { a ->
                    if (isNotEmpty()) append("\n\n")
                    append("[用户上传文件：").append(a.name).append("]")
                    if (a.workspacePath.isNotBlank()) append("，已存入工作区：").append(a.workspacePath)
                }
                if (images.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    append("[用户附带了 ").append(images.size).append(" 张图片")
                    m.attachments.filter { it.kind == "image" && it.workspacePath.isNotBlank() }
                        .firstOrNull()?.let { append("，原图已存入工作区（如 ").append(it.workspacePath).append("）") }
                    append("]")
                }
            }
            val extraNote = if (m.role == "assistant" && !inFlightToolMsg) buildToolAndStopContextNote(m.parts) else ""
            if (m.role == "assistant" && content.isBlank() && extraNote.isBlank()) return@forEachIndexed
            list.add(NativeBridge.ChatMsg(role = m.role, content = content + extraNote, images = images))
        }
        return list
    }

    // ---------------- 附件 ----------------

    fun addImageAttachment(uri: android.net.Uri) {
        viewModelScope.launch {
            when (val r = AttachmentStore.importImage(AIBoxApp.instance, uri)) {
                is AttachmentStore.Result.Ok -> {
                    _ui.value = _ui.value.copy(pendingAttachments = _ui.value.pendingAttachments + r.attachment)
                    // 预编码：用户选图/打字窗口内后台先跑视觉塔写入 embd 缓存，回复时直接命中免编码。
                    val path = r.attachment.uri
                    inferenceScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { engine.preencodeImages(listOf(path)) }
                            .onFailure { LogSystem.warn("aibox.vision", "选图预编码失败: ${it.message}") }
                    }
                }
                is AttachmentStore.Result.Error ->
                    _ui.value = _ui.value.copy(errorMessage = r.message)
            }
        }
    }

    fun addFileAttachment(uri: android.net.Uri) {
        viewModelScope.launch {
            when (val r = AttachmentStore.importFile(AIBoxApp.instance, uri)) {
                is AttachmentStore.Result.Ok ->
                    _ui.value = _ui.value.copy(pendingAttachments = _ui.value.pendingAttachments + r.attachment)
                is AttachmentStore.Result.Error ->
                    _ui.value = _ui.value.copy(errorMessage = r.message)
            }
        }
    }

    fun removePendingAttachment(index: Int) {
        val list = _ui.value.pendingAttachments.toMutableList()
        if (index in list.indices) {
            list.removeAt(index)
            _ui.value = _ui.value.copy(pendingAttachments = list)
        }
    }

    fun clearPendingAttachments() {
        _ui.value = _ui.value.copy(pendingAttachments = emptyList())
    }

    /** 快捷切换思考档位（顶栏菜单里用）。 */
    fun setThinkingLevel(level: String) {
        viewModelScope.launch { settings.setThinkingLevel(level) }
    }

    /** 切换聊天时间线里思考/工具过程的显示策略（持久化到外观设置）。 */
    fun setProcessDisplayMode(mode: String) {
        viewModelScope.launch { settings.setProcessDisplayMode(mode) }
    }

    /** 切换短碎话是否归入过程导轨（默认关）。 */
    fun setProcessNarrationGroup(on: Boolean) {
        viewModelScope.launch { settings.setProcessNarrationGroup(on) }
    }

    override fun onCleared() {
        // 页面销毁时撤销注册的 UI 交互回调，避免云端工具循环持有已销毁的 ViewModel。
        if (UiInteractionBridge.choiceHandler != null || UiInteractionBridge.confirmHandler != null) {
            UiInteractionBridge.clear()
        }
        super.onCleared()
    }

    private companion object {
        /** 本地模型工具循环上限，避免模型反复调用同一工具。 */
        const val MAX_TOOL_ROUNDS = 4

        /** 本地工具循环的轮次硬上限（含插话续轮），防止无限循环。 */
        const val MAX_ROUNDS_HARD_LOCAL = 32

        /** 工具预算耗尽后的收尾提示（撤掉工具协议、要求模型用文字总结）。 */
        const val TOOL_BUDGET_NUDGE = "[系统提示（非用户发言）：本轮工具调用已达上限，请直接根据上面的工具结果用文字回答用户，不要再调用任何工具，也不要输出 <tool_call>。]"

        /** 角色扮演会话模式标识（写入 sessions.mode）。 */
        const val MODE_ROLEPLAY = "ROLEPLAY"
    }
}
