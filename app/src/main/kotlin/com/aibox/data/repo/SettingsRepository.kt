package com.aibox.data.repo

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aibox.domain.cloud.CloudConfig
import com.aibox.domain.inference.BackendType
import com.aibox.domain.inference.InferenceConfig
import com.aibox.util.log.LogSystem
import com.aibox.util.security.CloudKeyCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.dataStore by preferencesDataStore("settings")

class SettingsRepository(private val context: Context) {

    private val cloudKeyCipher = CloudKeyCipher(context.applicationContext)

    private object Keys {
        val BACKEND         = stringPreferencesKey("backend")
        val N_GPU_LAYERS    = intPreferencesKey("n_gpu_layers")
        val CPU_THREADS     = intPreferencesKey("cpu_threads")
        val ANTI_ROLLBACK   = booleanPreferencesKey("anti_rollback")
        val PHYSICAL_BATCH  = intPreferencesKey("physical_batch")
        val BATCH           = intPreferencesKey("batch")
        val KV_QUANT        = stringPreferencesKey("kv_quant")
        val CONTEXT_LEN     = intPreferencesKey("context_len")
        val TEMPERATURE     = stringPreferencesKey("temperature")
        val TOP_K           = intPreferencesKey("top_k")
        val TOP_P           = stringPreferencesKey("top_p")
        val MIN_P           = stringPreferencesKey("min_p")
        val REPEAT_PENALTY  = stringPreferencesKey("repeat_penalty")
        val REPEAT_LAST_N   = intPreferencesKey("repeat_last_n")
        val FLASH_ATTENTION = booleanPreferencesKey("flash_attention")
        val GPU_USE_VULKAN  = booleanPreferencesKey("gpu_use_vulkan")
        // 注：AUTO_LOAD key 已删除（G-settings-fix）
        // "模型预加载" 开关归 OptimizationSettings.preloadModel 统一管理
        // 详见 docs/ARCHITECTURE.md §配置分层
        val SYSTEM_PROMPT   = stringPreferencesKey("system_prompt")
        val DEFAULT_PERSONA_ID = longPreferencesKey("default_persona_id")
        val ALLOW_GLOBAL_MEM_WRITE = booleanPreferencesKey("allow_global_memory_write")
        val CHUB_API_BASE = stringPreferencesKey("chub_api_base")
        val DOWNLOAD_SOURCE = stringPreferencesKey("dl_source")
        // HF-Mirror.com 下载失败时回退到 hf-mirror.net
        val HF_MIRROR_FALLBACK = booleanPreferencesKey("hf_mirror_fallback")
        val LANGUAGE        = stringPreferencesKey("lang")
        val LAST_MODEL_ID   = intPreferencesKey("last_model_id")
        // 外观 & 日志
        val DYNAMIC_COLOR   = booleanPreferencesKey("dynamic_color")
        val HOME_BG_PATH    = stringPreferencesKey("home_bg_path")
        val DARK_THEME      = stringPreferencesKey("dark_theme") // "system" / "light" / "dark"
        // 中性/黑白主题：纯灰阶底色 + 彩色点缀，强制忽略动态取色
        val NEUTRAL_THEME   = booleanPreferencesKey("neutral_theme")
        val LOGGING_ENABLED = booleanPreferencesKey("logging_enabled")
        // 自定义主色（"dynamic" = 跟随系统壁纸；其余为 #RRGGBB）
        val ACCENT_COLOR    = stringPreferencesKey("accent_color")
        // 全局圆角倍率（0.5 = 更方正，1.0 = 默认，1.6 = 更圆润）
        val CORNER_SCALE    = stringPreferencesKey("corner_scale")
        // 磨砂玻璃档位：0=关闭 / 1=标准（默认）/ 2=通透，仅作用于顶栏与浮层
        val GLASS_MODE      = intPreferencesKey("glass_mode")
        // 四档配色单选：paper 纸感微彩（默认）/ monet 莫奈微染 / mono 黑白极简 / custom 自选主色
        val COLOR_MODE      = stringPreferencesKey("color_mode")
        // 字体样式：system 系统默认（默认）/ serif 衬线字体
        val FONT_STYLE      = stringPreferencesKey("font_style")
        // 思考强度："off" / "low" / "medium" / "high"
        val THINKING_LEVEL  = stringPreferencesKey("thinking_level")
        // 思考模式开关（旧字段，保留兼容：thinking_level 非 off 时视为 true）
        val THINKING_MODE   = booleanPreferencesKey("thinking_mode")
        // 云端输出上限 max_tokens：0 = 自动（按思考档位给官方默认），>0 = 用户自定义（1024~393216）
        val CLOUD_MAX_TOKENS = intPreferencesKey("cloud_max_tokens")
        // B3 WebSearchTool：第三方搜索引擎 API key（用户在 Settings 配；空表示未配）
        val TAVILY_API_KEY  = stringPreferencesKey("tavily_api_key")
        val EXA_API_KEY     = stringPreferencesKey("exa_api_key")
        // 聊天消息呈现：true = 文档流（助手无气泡），false = 双方气泡
        val CHAT_DOC_STYLE  = booleanPreferencesKey("chat_doc_style")
        val PROCESS_DISPLAY_MODE = stringPreferencesKey("process_display_mode")
        val PROCESS_NARRATION_GROUP = booleanPreferencesKey("process_narration_group")
        // 输入框回车行为：true = 回车发送，false = 回车换行（默认）
        val ENTER_TO_SEND   = booleanPreferencesKey("enter_to_send")
        // 云端模型（OpenAI 兼容协议）
        val CLOUD_ENABLED   = booleanPreferencesKey("cloud_enabled")
        val CLOUD_BASE_URL  = stringPreferencesKey("cloud_base_url")
        val CLOUD_API_KEY   = stringPreferencesKey("cloud_api_key")
        val CLOUD_API_KEY_ENC = stringPreferencesKey("cloud_api_key_enc")
        val CLOUD_MODEL     = stringPreferencesKey("cloud_model")
        // 接口格式：openai_chat / openai_responses / anthropic_messages / ollama_native
        val CLOUD_PROTOCOL  = stringPreferencesKey("cloud_protocol")
        val CLOUD_VISION    = booleanPreferencesKey("cloud_supports_vision")
        val CLOUD_AUDIO     = booleanPreferencesKey("cloud_supports_audio")
        val CLOUD_WEB       = booleanPreferencesKey("cloud_builtin_web_search")
        val CLOUD_URL       = booleanPreferencesKey("cloud_builtin_url_reader")
        val CLOUD_WEB_DIALECT = stringPreferencesKey("cloud_web_search_dialect")
        // 低电量提示：两级都可被用户永久关闭（默认开启）
        val WARN_LOW_BATTERY      = booleanPreferencesKey("warn_low_battery")
        val WARN_CRITICAL_BATTERY = booleanPreferencesKey("warn_critical_battery")
        // 首次启动欢迎页是否已完成
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        // Beta：aibox:choices 选项卡片（离线小模型下容易滥用，默认关闭）
        val CHOICES_BETA = booleanPreferencesKey("choices_beta")
        // Beta：直观表达（引导模型用结构卡/释义卡/思维导图，默认关闭）
        val RICH_ANSWER = booleanPreferencesKey("rich_answer")
        // 减弱动态效果：关掉打字机缓冲/呼吸光标/高度过渡/平滑滚动/跳跳点，默认关闭
        val REDUCE_MOTION = booleanPreferencesKey("reduce_motion")
        val TEXT_SELECT_ASK = booleanPreferencesKey("text_select_ask")
        val TEXT_SELECT_TRANSLATE = booleanPreferencesKey("text_select_translate")
        // 云端模型首次建会话时自动生成标题（默认开启，失败降级，不覆盖用户已命名标题）
        val AI_AUTO_TITLE = booleanPreferencesKey("ai_auto_title")
        // 节日与个性化问候/建议（默认开启；关闭后主页与聊天空态退回基础时段问候 + 通用建议）
        val GREETING_PERSONALIZATION = booleanPreferencesKey("greeting_personalization")
        // 聊天里 ```html 围栏的即时 WebView 预览（默认关闭，避免误触/性能顾虑）
        val HTML_PREVIEW = booleanPreferencesKey("html_preview")
    }

    val config: Flow<InferenceConfig> = context.dataStore.data.map { p ->
        InferenceConfig(
            backend = BackendType.fromId(p[Keys.BACKEND]),
            nGpuLayers = p[Keys.N_GPU_LAYERS] ?: 0,
            cpuThreads = p[Keys.CPU_THREADS] ?: 0,
            antiRollback = p[Keys.ANTI_ROLLBACK] ?: false,
            physicalBatch = p[Keys.PHYSICAL_BATCH] ?: 1024,
            batch = p[Keys.BATCH] ?: 4096,
            kvQuant = p[Keys.KV_QUANT] ?: "q8_0",
            contextLength = p[Keys.CONTEXT_LEN] ?: 4096,
            temperature = (p[Keys.TEMPERATURE] ?: "0.8").toFloat(),
            topK = p[Keys.TOP_K] ?: 40,
            topP = (p[Keys.TOP_P] ?: "0.95").toFloat(),
            minP = (p[Keys.MIN_P] ?: "0.05").toFloat().coerceIn(0f, 1f),
            repeatPenalty = (p[Keys.REPEAT_PENALTY] ?: "1.1").toFloat(),
            repeatLastN = (p[Keys.REPEAT_LAST_N] ?: 256).coerceIn(32, 2048),
            flashAttention = p[Keys.FLASH_ATTENTION] ?: true,
            gpuUseVulkan = p[Keys.GPU_USE_VULKAN] ?: true,
            systemPrompt = p[Keys.SYSTEM_PROMPT] ?: ""
        )
    }

    val downloadSource: Flow<String> = context.dataStore.data.map { it[Keys.DOWNLOAD_SOURCE] ?: "hf_mirror" }

    /** HF-Mirror.com 失败时是否自动改用 hf-mirror.net。 */
    val hfMirrorFallback: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.HF_MIRROR_FALLBACK] ?: true }
    val language: Flow<String> = context.dataStore.data.map { it[Keys.LANGUAGE] ?: "zh" }
    val lastModelId: Flow<Long> = context.dataStore.data.map { (it[Keys.LAST_MODEL_ID] ?: -1L).toLong() }
    /** 思考强度："off" / "low" / "medium" / "high"。旧数据回退到 thinking_mode 开关。 */
    val thinkingLevel: Flow<String> = context.dataStore.data.map { p ->
        p[Keys.THINKING_LEVEL] ?: if (p[Keys.THINKING_MODE] == false) "off" else "low"
    }
    val thinkingMode: Flow<Boolean> = thinkingLevel.map { it != "off" }

    /**
     * 云端输出上限 max_tokens。0 = 自动（按思考档位给官方默认：思考 64K / max 档 128K）；
     * >0 = 用户自定义，限制在 1024~393216（DeepSeek 当前 API 硬上限 384K）。
     */
    val cloudMaxTokens: Flow<Int> = context.dataStore.data.map { p ->
        (p[Keys.CLOUD_MAX_TOKENS] ?: 0).coerceIn(0, 393216)
    }

    /** 自定义主色："dynamic" 表示跟随系统壁纸，其余为 #RRGGBB。 */
    val accentColor: Flow<String> = context.dataStore.data.map { it[Keys.ACCENT_COLOR] ?: "dynamic" }
    /** 磨砂玻璃档位：0=关闭 / 1=标准（默认）/ 2=通透。 */
    val glassMode: Flow<Int> = context.dataStore.data.map {
        (it[Keys.GLASS_MODE] ?: 1).coerceIn(0, 2)
    }

    /** 全局圆角倍率（0.5 ~ 1.6），默认 1.0。 */
    val cornerScale: Flow<Float> = context.dataStore.data.map {
        (it[Keys.CORNER_SCALE] ?: "1.0").toFloatOrNull()?.coerceIn(0.5f, 1.6f) ?: 1.0f
    }

    /** 聊天消息呈现：true = 文档流（助手无气泡），false = 双方气泡 */
    val chatDocStyle: Flow<Boolean> = context.dataStore.data.map { it[Keys.CHAT_DOC_STYLE] ?: true }

    /** 思考与工具过程显示策略："auto"（完成后收起）/ "expanded"（保持展开）/ "minimal"（仅显示结果）。 */
    val processDisplayMode: Flow<String> = context.dataStore.data.map {
        (it[Keys.PROCESS_DISPLAY_MODE] ?: "auto").let { m -> if (m in setOf("auto", "expanded", "minimal")) m else "auto" } }

    /** 短碎话归入过程导轨（singleBlock narration）：默认关，保持过渡碎话留在正文流。 */
    val processNarrationGroup: Flow<Boolean> = context.dataStore.data.map { it[Keys.PROCESS_NARRATION_GROUP] ?: false }


    /** 输入框回车行为：true = 回车发送，false = 回车换行（默认，发送走按钮）。 */
    val enterToSend: Flow<Boolean> = context.dataStore.data.map { it[Keys.ENTER_TO_SEND] ?: false }

    /** 减弱动态效果：关闭打字机缓冲/光标/过渡动画，token 直出。默认关闭。 */
    val reduceMotion: Flow<Boolean> = context.dataStore.data.map { it[Keys.REDUCE_MOTION] ?: false }
    /** 文本选择菜单：是否显示「通过 AIBox 提问」（AIBox 内选取文字面板与系统选择菜单同步）。 */
    val textSelectAsk: Flow<Boolean> = context.dataStore.data.map { it[Keys.TEXT_SELECT_ASK] ?: true }
    /** 文本选择菜单：是否显示「通过 AIBox 翻译」。 */
    val textSelectTranslate: Flow<Boolean> = context.dataStore.data.map { it[Keys.TEXT_SELECT_TRANSLATE] ?: true }

    /** 云端模型首次建会话时自动生成标题。默认开启；失败降级，不覆盖用户已命名标题。 */
    val aiAutoTitle: Flow<Boolean> = context.dataStore.data.map { it[Keys.AI_AUTO_TITLE] ?: true }

    /** 节日与个性化问候/建议（基于节假日、周末、最近会话与本地使用统计）。默认开启。 */
    val greetingPersonalization: Flow<Boolean> = context.dataStore.data.map { it[Keys.GREETING_PERSONALIZATION] ?: true }

    /** 角色扮演默认「我的身份」id（0 = 未指定，取第一个身份）。 */
    val defaultPersonaId: Flow<Long> = context.dataStore.data.map { it[Keys.DEFAULT_PERSONA_ID] ?: 0L }
    suspend fun setDefaultPersonaId(id: Long) {
        context.dataStore.edit { it[Keys.DEFAULT_PERSONA_ID] = id }
    }

    /** 普通助手 / Agent 是否允许自动写入总记忆（角色还需满足角色自身 writeGlobalMemory 开关）。 */
    val allowGlobalMemoryWrite: Flow<Boolean> = context.dataStore.data.map { it[Keys.ALLOW_GLOBAL_MEM_WRITE] ?: true }
    suspend fun setAllowGlobalMemoryWrite(on: Boolean) {
        context.dataStore.edit { it[Keys.ALLOW_GLOBAL_MEM_WRITE] = on }
    }

    /** Chub API 基础地址（默认官方，允许用户自定义反代/镜像前缀）。 */
    val chubApiBase: Flow<String> = context.dataStore.data.map { it[Keys.CHUB_API_BASE] ?: "https://api.chub.ai" }
    suspend fun setChubApiBase(url: String) {
        context.dataStore.edit { it[Keys.CHUB_API_BASE] = url.trim().trimEnd('/').ifBlank { "https://api.chub.ai" } }
    }

    /** Material You 取色 */
    val dynamicColor: Flow<Boolean> = context.dataStore.data.map { it[Keys.DYNAMIC_COLOR] ?: true }
    /** "system" / "light" / "dark" */
    val darkTheme: Flow<String> = context.dataStore.data.map { it[Keys.DARK_THEME] ?: "system" }
    /** 中性/黑白主题：纯灰阶底色 + 彩色点缀（默认关闭）。 */
    val neutralTheme: Flow<Boolean> = context.dataStore.data.map { it[Keys.NEUTRAL_THEME] ?: false }

    /** 四档配色单选。未显式设置过新键时，旧黑白开关映射 mono、旧自选 hex 主色映射 custom，其余默认纸感微彩 paper。 */
    val colorMode: Flow<String> = context.dataStore.data.map { p ->
        p[Keys.COLOR_MODE] ?: when {
            p[Keys.NEUTRAL_THEME] == true -> "mono"
            p[Keys.ACCENT_COLOR]?.let { it != "dynamic" && it.isNotBlank() } == true -> "custom"
            else -> "paper"
        }
    }

    /** 字体样式："system" 系统默认 / "serif" 衬线字体。 */
    val fontStyle: Flow<String> = context.dataStore.data.map {
        if (it[Keys.FONT_STYLE] == "serif") "serif" else "system"
    }
    /** 日志开关 */
    val loggingEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.LOGGING_ENABLED] ?: true }

    /** 云端模型配置（OpenAI 兼容：OpenAI / DeepSeek / Moonshot / Ollama / vLLM）。 */
    val cloudConfig: Flow<CloudConfig> = context.dataStore.data.map { p ->
        CloudConfig(
            enabled = p[Keys.CLOUD_ENABLED] ?: false,
            baseUrl = p[Keys.CLOUD_BASE_URL] ?: CloudConfig.DEFAULT_BASE_URL,
            apiKey = readCloudApiKey(p),
            model = p[Keys.CLOUD_MODEL] ?: CloudConfig.DEFAULT_MODEL,
            protocol = com.aibox.domain.cloud.CloudProtocol.fromId(p[Keys.CLOUD_PROTOCOL]),
            supportsVision = p[Keys.CLOUD_VISION] ?: false,
            supportsAudio = p[Keys.CLOUD_AUDIO] ?: false,
            builtinWebSearch = p[Keys.CLOUD_WEB] ?: false,
            builtinUrlReader = p[Keys.CLOUD_URL] ?: false,
            webSearchDialect = p[Keys.CLOUD_WEB_DIALECT] ?: "auto"
        )
    }

    /** 优先读加密字段；仅存在旧明文时做一次性迁移，失败回退空串。 */
    private suspend fun readCloudApiKey(p: Preferences): String {
        val encrypted = p[Keys.CLOUD_API_KEY_ENC]
        if (!encrypted.isNullOrBlank()) {
            return withContext(Dispatchers.IO) { cloudKeyCipher.decrypt(encrypted) }
        }
        val legacy = p[Keys.CLOUD_API_KEY]
        if (legacy.isNullOrBlank()) return ""
        val migrated = withContext(Dispatchers.IO) { cloudKeyCipher.encrypt(legacy) }
        if (migrated.isNotBlank()) {
            context.dataStore.edit { prefs ->
                prefs[Keys.CLOUD_API_KEY_ENC] = migrated
                prefs.remove(Keys.CLOUD_API_KEY)
            }
            LogSystem.info(TAG, "cloud api key migrated to encrypted storage")
        }
        return legacy
    }

    suspend fun saveCloud(c: CloudConfig) {
        val encrypted = if (c.apiKey.isBlank()) {
            ""
        } else {
            withContext(Dispatchers.IO) { cloudKeyCipher.encrypt(c.apiKey) }
        }
        if (c.apiKey.isNotBlank() && encrypted.isBlank()) {
            LogSystem.error(TAG, "cloud api key encryption failed, key not persisted")
        }
        context.dataStore.edit { p ->
            p[Keys.CLOUD_ENABLED] = c.enabled
            p[Keys.CLOUD_BASE_URL] = c.baseUrl
            p[Keys.CLOUD_MODEL] = c.model
            p[Keys.CLOUD_PROTOCOL] = c.protocol.id
            p[Keys.CLOUD_VISION] = c.supportsVision
            p[Keys.CLOUD_AUDIO] = c.supportsAudio
            p[Keys.CLOUD_WEB] = c.builtinWebSearch
            p[Keys.CLOUD_URL] = c.builtinUrlReader
            p[Keys.CLOUD_WEB_DIALECT] = c.webSearchDialect
            // 明文一律不落盘
            p.remove(Keys.CLOUD_API_KEY)
            if (encrypted.isNotBlank()) {
                p[Keys.CLOUD_API_KEY_ENC] = encrypted
            } else {
                p.remove(Keys.CLOUD_API_KEY_ENC)
            }
        }
    }

    suspend fun save(c: InferenceConfig) {
        context.dataStore.edit { p ->
            p[Keys.BACKEND] = c.backend.id
            p[Keys.N_GPU_LAYERS] = c.nGpuLayers
            p[Keys.CPU_THREADS] = c.cpuThreads
            p[Keys.ANTI_ROLLBACK] = c.antiRollback
            p[Keys.PHYSICAL_BATCH] = c.physicalBatch
            p[Keys.BATCH] = c.batch
            p[Keys.KV_QUANT] = c.kvQuant
            p[Keys.CONTEXT_LEN] = c.contextLength
            p[Keys.TEMPERATURE] = c.temperature.toString()
            p[Keys.TOP_K] = c.topK
            p[Keys.TOP_P] = c.topP.toString()
            p[Keys.MIN_P] = c.minP.toString()
            p[Keys.REPEAT_PENALTY] = c.repeatPenalty.toString()
            p[Keys.REPEAT_LAST_N] = c.repeatLastN
            p[Keys.FLASH_ATTENTION] = c.flashAttention
            p[Keys.GPU_USE_VULKAN] = c.gpuUseVulkan
            p[Keys.SYSTEM_PROMPT] = c.systemPrompt
        }
    }

    suspend fun setDownloadSource(src: String) =
        context.dataStore.edit { it[Keys.DOWNLOAD_SOURCE] = src }

    suspend fun setHfMirrorFallback(on: Boolean) =
        context.dataStore.edit { it[Keys.HF_MIRROR_FALLBACK] = on }

    suspend fun setLanguage(lang: String) =
        context.dataStore.edit { it[Keys.LANGUAGE] = lang }

    suspend fun setLastModel(id: Long) =
        context.dataStore.edit { it[Keys.LAST_MODEL_ID] = id.toInt() }

    suspend fun setDynamicColor(on: Boolean) =
        context.dataStore.edit { it[Keys.DYNAMIC_COLOR] = on }

    suspend fun setDarkTheme(mode: String) =
        context.dataStore.edit { it[Keys.DARK_THEME] = mode }

    suspend fun setNeutralTheme(on: Boolean) =
        context.dataStore.edit { it[Keys.NEUTRAL_THEME] = on }

    /** 设置四档配色，并同步旧字段（neutralTheme / dynamicColor / accentColor）防止外部读取自相矛盾。 */
    suspend fun setColorMode(mode: String) = context.dataStore.edit { p ->
        val valid = when (mode) {
            "monet", "mono", "custom" -> mode
            else -> "paper"
        }
        p[Keys.COLOR_MODE] = valid
        p[Keys.NEUTRAL_THEME] = valid == "mono"
        when (valid) {
            "monet" -> {
                p[Keys.DYNAMIC_COLOR] = true
                p[Keys.ACCENT_COLOR] = "dynamic"
            }
            "mono", "paper" -> {
                p[Keys.DYNAMIC_COLOR] = false
            }
            "custom" -> {
                p[Keys.DYNAMIC_COLOR] = false
                val cur = p[Keys.ACCENT_COLOR]
                if (cur.isNullOrBlank() || cur == "dynamic") p[Keys.ACCENT_COLOR] = "#B84A32"
            }
        }
    }

    /** 主页自定义背景图路径（空字符串 = 默认程序化纸感壁纸）。 */
    val homeBackgroundPath: Flow<String> = context.dataStore.data.map { it[Keys.HOME_BG_PATH] ?: "" }

    suspend fun setHomeBackgroundPath(path: String) = context.dataStore.edit {
        if (path.isBlank()) it.remove(Keys.HOME_BG_PATH) else it[Keys.HOME_BG_PATH] = path
    }

    suspend fun setFontStyle(style: String) = context.dataStore.edit {
        it[Keys.FONT_STYLE] = if (style == "serif") "serif" else "system"
    }

    suspend fun setLoggingEnabled(on: Boolean) =
        context.dataStore.edit { it[Keys.LOGGING_ENABLED] = on }

    suspend fun setThinkingMode(on: Boolean) =
        context.dataStore.edit {
            it[Keys.THINKING_MODE] = on
            it[Keys.THINKING_LEVEL] = if (on) "medium" else "off"
        }

    /** 设置思考档位："off" / "low" / "medium" / "high"。 */
    suspend fun setThinkingLevel(level: String) =
        context.dataStore.edit {
            it[Keys.THINKING_LEVEL] = level
            it[Keys.THINKING_MODE] = level != "off"
        }

    /** 设置云端输出上限 max_tokens：0=自动，其余夹到 1024~393216。 */
    suspend fun setCloudMaxTokens(value: Int) =
        context.dataStore.edit {
            it[Keys.CLOUD_MAX_TOKENS] = if (value <= 0) 0 else value.coerceIn(1024, 393216)
        }

    suspend fun setAccentColor(hexOrDynamic: String) =
        context.dataStore.edit { it[Keys.ACCENT_COLOR] = hexOrDynamic }

    suspend fun setCornerScale(scale: Float) =
        context.dataStore.edit { it[Keys.CORNER_SCALE] = scale.coerceIn(0.5f, 1.6f).toString() }

    suspend fun setGlassMode(mode: Int) =
        context.dataStore.edit { it[Keys.GLASS_MODE] = mode.coerceIn(0, 2) }

    suspend fun setChatDocStyle(on: Boolean) =
        context.dataStore.edit { it[Keys.CHAT_DOC_STYLE] = on }

    suspend fun setProcessDisplayMode(mode: String) =
        context.dataStore.edit { it[Keys.PROCESS_DISPLAY_MODE] = if (mode in setOf("auto", "expanded", "minimal")) mode else "auto" }

    suspend fun setProcessNarrationGroup(on: Boolean) =
        context.dataStore.edit { it[Keys.PROCESS_NARRATION_GROUP] = on }

    suspend fun setEnterToSend(on: Boolean) =
        context.dataStore.edit { it[Keys.ENTER_TO_SEND] = on }

    suspend fun setReduceMotion(on: Boolean) =
        context.dataStore.edit { it[Keys.REDUCE_MOTION] = on }

    suspend fun setTextSelectAsk(on: Boolean) =
        context.dataStore.edit { it[Keys.TEXT_SELECT_ASK] = on }

    suspend fun setTextSelectTranslate(on: Boolean) =
        context.dataStore.edit { it[Keys.TEXT_SELECT_TRANSLATE] = on }

    suspend fun setAiAutoTitle(on: Boolean) =
        context.dataStore.edit { it[Keys.AI_AUTO_TITLE] = on }

    suspend fun setGreetingPersonalization(on: Boolean) =
        context.dataStore.edit { it[Keys.GREETING_PERSONALIZATION] = on }

    // ===================================================
    // B3 WebSearchTool：第三方搜索引擎 API key
    // 用户在 Settings 中配置；空字符串表示未配置（此时调用对应引擎会返回失败提示）
    // 默认搜索引擎 DuckDuckGo 不需要 API key（HTML 兜底解析）
    // ===================================================

    /** Tavily API key（用户在 Settings 配；空表示未配置）。 */
    val tavilyApiKey: Flow<String> = context.dataStore.data.map { it[Keys.TAVILY_API_KEY] ?: "" }

    /** Exa API key（用户在 Settings 配；空表示未配置）。 */
    val exaApiKey: Flow<String> = context.dataStore.data.map { it[Keys.EXA_API_KEY] ?: "" }

    suspend fun setTavilyApiKey(key: String) =
        context.dataStore.edit { it[Keys.TAVILY_API_KEY] = key }

    suspend fun setExaApiKey(key: String) =
        context.dataStore.edit { it[Keys.EXA_API_KEY] = key }

    // ===================================================
    // 低电量提示开关（两级，默认都开；用户可永久关闭）
    // ===================================================

    /** 低电量（阈值附近）提示是否允许显示。 */
    val warnLowBattery: Flow<Boolean> = context.dataStore.data.map { it[Keys.WARN_LOW_BATTERY] ?: true }

    /** 极低电量（≤5%）警告是否允许显示。 */
    val warnCriticalBattery: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.WARN_CRITICAL_BATTERY] ?: true }

    suspend fun setWarnLowBattery(on: Boolean) =
        context.dataStore.edit { it[Keys.WARN_LOW_BATTERY] = on }

    suspend fun setWarnCriticalBattery(on: Boolean) =
        context.dataStore.edit { it[Keys.WARN_CRITICAL_BATTERY] = on }

    // ===================================================
    // 欢迎页
    // ===================================================

    /**
     * 是否已完成首次启动欢迎页。
     *
     * 缺省推断：DataStore 里已有任何设置 → 视为老用户，不再弹欢迎页；
     * 全新安装（DataStore 为空）→ false，展示欢迎页。
     */
    val onboardingDone: Flow<Boolean> = context.dataStore.data.map { p ->
        p[Keys.ONBOARDING_DONE] ?: p.asMap().isNotEmpty()
    }

    suspend fun setOnboardingDone(done: Boolean) =
        context.dataStore.edit { it[Keys.ONBOARDING_DONE] = done }

    /**
     * Beta：是否启用 `aibox:choices` 选项卡片。
     *
     * 默认关闭：离线小模型容易把工具参数、选项列表当正文输出，
     * 表现就是每轮都弹一堆 A/B/C 按钮。
     */
    val choicesBeta: Flow<Boolean> = context.dataStore.data.map { it[Keys.CHOICES_BETA] ?: false }

    suspend fun setChoicesBeta(on: Boolean) =
        context.dataStore.edit { it[Keys.CHOICES_BETA] = on }

    /**
     * 直观表达 Beta：开启后在 system prompt 引导模型多用思维导图 / 结构卡 / 就地释义卡，
     * 默认关闭（离线小模型滥用风险高，与 choicesBeta 同样的克制策略）。
     */
    val richAnswer: Flow<Boolean> = context.dataStore.data.map { it[Keys.RICH_ANSWER] ?: false }

    suspend fun setRichAnswer(on: Boolean) =
        context.dataStore.edit { it[Keys.RICH_ANSWER] = on }

    /** ```html 围栏即时预览开关，默认关闭。 */
    val htmlPreview: Flow<Boolean> = context.dataStore.data.map { it[Keys.HTML_PREVIEW] ?: false }

    suspend fun setHtmlPreview(on: Boolean) =
        context.dataStore.edit { it[Keys.HTML_PREVIEW] = on }

    // ===================================================
    // 数据导出 / 导入（通用按值类型编解码，自动覆盖新增 key）
    // ===================================================

    /**
     * 导出本 DataStore 全部设置为可序列化的字符串映射。
     * 按 Preferences 值的实际类型加标记（b/i/l/f/s/ss），导入时据此还原，
     * 这样以后新增 key 无需改这里。敏感项（各类 API Key）一律不导出。
     */
    suspend fun exportAll(): Map<String, com.aibox.data.backup.SettingValue> =
        context.dataStore.data.map { prefs ->
            prefs.asMap().mapNotNull { (key, value) ->
                if (key.name in SENSITIVE_KEY_NAMES) return@mapNotNull null
                val encoded = when (value) {
                    is Boolean -> "b" to value.toString()
                    is Int -> "i" to value.toString()
                    is Long -> "l" to value.toString()
                    is Float -> "f" to value.toString()
                    is String -> "s" to value
                    is Set<*> -> "ss" to value.joinToString("\u0001")
                    else -> return@mapNotNull null
                }
                key.name to com.aibox.data.backup.SettingValue(encoded.first, encoded.second)
            }.toMap()
        }.first()

    /**
     * 导入设置：逐项按类型写回，只覆盖备份中出现的 key，不影响其余设置（追加式，不 clear）。
     */
    suspend fun importFrom(values: Map<String, com.aibox.data.backup.SettingValue>) {
        context.dataStore.edit { p ->
            values.forEach { (name, sv) ->
                if (name in SENSITIVE_KEY_NAMES) return@forEach
                runCatching {
                    when (sv.type) {
                        "b" -> p[booleanPreferencesKey(name)] = sv.value.toBoolean()
                        "i" -> p[intPreferencesKey(name)] = sv.value.toInt()
                        "l" -> p[longPreferencesKey(name)] = sv.value.toLong()
                        "f" -> p[floatPreferencesKey(name)] = sv.value.toFloat()
                        "s" -> p[stringPreferencesKey(name)] = sv.value
                        "ss" -> p[stringSetPreferencesKey(name)] =
                            if (sv.value.isEmpty()) emptySet()
                            else sv.value.split("\u0001").toSet()
                    }
                }
            }
        }
        LogSystem.info(TAG, "importFrom done: ${values.size} keys")
    }

    // ===================================================
    // 重置（按分类 / 全部）
    // ===================================================

    /** 只重置推理相关参数：后端、批大小、KV、上下文、采样、系统提示词。 */
    suspend fun resetInference() = context.dataStore.edit { p ->
        listOf(
            Keys.BACKEND, Keys.N_GPU_LAYERS, Keys.CPU_THREADS, Keys.ANTI_ROLLBACK,
            Keys.PHYSICAL_BATCH, Keys.BATCH, Keys.KV_QUANT, Keys.CONTEXT_LEN,
            Keys.TEMPERATURE, Keys.TOP_K, Keys.TOP_P, Keys.MIN_P,
            Keys.REPEAT_PENALTY, Keys.REPEAT_LAST_N, Keys.SYSTEM_PROMPT,
            Keys.FLASH_ATTENTION, Keys.GPU_USE_VULKAN
        ).forEach { p.remove(it) }
        LogSystem.info("aibox.settings", "resetInference done")
    }

    /** 只重置外观：取色 / 主题 / 主色 / 中性主题 / 圆角 / 消息呈现。 */
    suspend fun resetAppearance() = context.dataStore.edit { p ->
        listOf(
            Keys.DYNAMIC_COLOR, Keys.DARK_THEME, Keys.NEUTRAL_THEME, Keys.ACCENT_COLOR,
            Keys.CORNER_SCALE, Keys.CHAT_DOC_STYLE, Keys.PROCESS_DISPLAY_MODE, Keys.PROCESS_NARRATION_GROUP, Keys.COLOR_MODE, Keys.FONT_STYLE
        ).forEach { p.remove(it) }
        LogSystem.info("aibox.settings", "resetAppearance done")
    }

    /** 只重置云端模型配置。 */
    suspend fun resetCloud() = context.dataStore.edit { p ->
        listOf(
            Keys.CLOUD_ENABLED, Keys.CLOUD_BASE_URL, Keys.CLOUD_API_KEY, Keys.CLOUD_MODEL,
            Keys.CLOUD_VISION, Keys.CLOUD_AUDIO, Keys.CLOUD_WEB, Keys.CLOUD_URL, Keys.CLOUD_WEB_DIALECT,
            Keys.CLOUD_MAX_TOKENS
        ).forEach { p.remove(it) }
        LogSystem.info("aibox.settings", "resetCloud done")
    }

    /** 只重置下载源 / 语言 / 思考档位 / 日志开关 / 搜索 API key。 */
    suspend fun resetBehavior() = context.dataStore.edit { p ->
        listOf(
            Keys.DOWNLOAD_SOURCE, Keys.LANGUAGE, Keys.THINKING_LEVEL, Keys.THINKING_MODE,
            Keys.LOGGING_ENABLED, Keys.TAVILY_API_KEY, Keys.EXA_API_KEY
        ).forEach { p.remove(it) }
        LogSystem.info("aibox.settings", "resetBehavior done")
    }

    /**
     * 重置本 DataStore 的全部设置。
     *
     * 保留 [Keys.ONBOARDING_DONE]（避免重置后又被欢迎页拦住）与
     * [Keys.LAST_MODEL_ID]（模型文件还在，保留上次选择更符合预期）。
     */
    suspend fun resetAllSettings() = context.dataStore.edit { p ->
        p.clear()
        // 重置后不再弹欢迎页（用户已经在用了），也保留上次选择的模型 id
        p[Keys.ONBOARDING_DONE] = true
        LogSystem.info("aibox.settings", "resetAllSettings done")
    }

    private companion object {
        const val TAG = "aibox.settings"

        /** 导出时排除的敏感 key（API Key 明文/密文一律不进备份文件）。 */
        val SENSITIVE_KEY_NAMES = setOf(
            "cloud_api_key", "cloud_api_key_enc", "tavily_api_key", "exa_api_key"
        )
    }
}
