package com.aibox.domain.cloud

/**
 * 云端模型配置。
 *
 * 走 OpenAI 兼容协议（`POST {baseUrl}/chat/completions`），
 * 因此一套实现可以覆盖 OpenAI / DeepSeek / Moonshot / Ollama / vLLM / LM Studio。
 * baseUrl 允许自定义，本地局域网里的推理服务也能直接接。
 */
/**
 * 云端接口格式。
 *
 * 目前只有 [OPENAI_CHAT] 有完整实现（流式、工具调用、多模态）。
 * 其余格式先占位，UI 中标记「即将支持」，避免用户选中后请求直接失败。
 */
enum class CloudProtocol(
    val id: String,
    val label: String,
    val supported: Boolean = true
) {
    OPENAI_CHAT("openai_chat", "OpenAI Chat Completions"),
    OPENAI_RESPONSES("openai_responses", "OpenAI Responses（即将支持）", supported = false),
    ANTHROPIC_MESSAGES("anthropic_messages", "Anthropic Messages（即将支持）", supported = false),
    OLLAMA_NATIVE("ollama_native", "Ollama 原生（即将支持）", supported = false);

    companion object {
        fun fromId(id: String?): CloudProtocol =
            entries.firstOrNull { it.id == id } ?: OPENAI_CHAT
    }
}

data class CloudConfig(
    val enabled: Boolean = false,
    val baseUrl: String = DEFAULT_BASE_URL,
    val apiKey: String = "",
    val model: String = DEFAULT_MODEL,
    /** 接口格式；决定请求/流式/工具调用用哪套实现。 */
    val protocol: CloudProtocol = CloudProtocol.OPENAI_CHAT,
    val temperature: Float = 0.7f,
    val maxTokens: Int = 2048,
    /** 供应商/模型是否支持图片输入（多模态）。 */
    val supportsVision: Boolean = false,
    /** 是否支持音频输入。 */
    val supportsAudio: Boolean = false,
    /** 供应商自带联网搜索（无需本地 web_search 工具）。 */
    val builtinWebSearch: Boolean = false,
    /** 供应商自带 URL 阅读（无需本地 url_reader 工具）。 */
    val builtinUrlReader: Boolean = false,
    /** 供应商联网搜索参数方言（auto / enable_search / web_search_options / openrouter / zhipu / kimi / deepseek）。 */
    val webSearchDialect: String = WebSearchDialects.AUTO
) {
    /** 配置是否可用于发起请求。 */
    val usable: Boolean
        get() = enabled && baseUrl.isNotBlank() && model.isNotBlank() && protocol.supported

    /** UI 上展示的短名，如 `deepseek-chat`。 */
    val label: String
        get() = model.ifBlank { "cloud" }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.deepseek.com/v1"
        const val DEFAULT_MODEL = "deepseek-flash"
    }
}

/** 云端对话消息（内部使用，比 ChatMsg 多带 tool_calls / tool_call_id / 多模态图片）。 */
data class CloudMsg(
    val role: String,
    val content: String,
    val toolCalls: List<CloudToolCall> = emptyList(),
    val toolCallId: String? = null,
    /** data URL（data:image/png;base64,...）列表，供多模态模型使用。 */
    val images: List<String> = emptyList(),
    /** DeepSeek 原生服务端工具调用块（server_tool_calls JSON 字符串），单次会话内原样回传以保留已读网页上下文。 */
    val serverToolCallsJson: String? = null
)

/** 模型返回的一次工具调用（type 通常为 function；Moonshot 旧版内置工具可能为 builtin_function）。 */
data class CloudToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String,
    val type: String = "function"
)

/** 一轮流式请求的汇总结果。 */
data class CloudTurn(
    val content: String,
    val toolCalls: List<CloudToolCall>,
    val finishReason: String,
    /** 上游返回的真实输入 token 数（stream_options.include_usage 或供应商默认下发）；未返回为 0。 */
    val promptTokens: Int = 0,
    /** 原生服务端工具执行卡片（如 DeepSeek 搜索/阅读链接过程与来源），由上层渲染到时间线。 */
    val nativeToolCards: List<NativeToolCard> = emptyList(),
    /** DeepSeek 原生工具调用块原始 JSON（供多轮同会话回传）。 */
    val serverToolCallsJson: String? = null
)

/** 供应商服务端原生联网步骤摘要（客户端不执行工具，仅展示过程与引用来源）。 */
data class NativeToolCard(
    val title: String,
    val argsPreview: String,
    val success: Boolean,
    val output: String,
    val links: List<Pair<String, String>> = emptyList() // (title, url)
)

/**
 * 常见 provider 预设（供应商级），用于「添加模型供应商」页一键填充。
 *
 * [balancePath] 为相对 baseUrl 的余额查询路径（`""` 表示该供应商暂时没有可用的余额端点）；
 * 余额查询由 [CloudBalance] 统一处理，失败静默降级，不阻塞保存与对话。
 */
data class CloudPreset(
    val id: String,
    val label: String,
    val baseUrl: String,
    val model: String,
    val needsKey: Boolean = true,
    /** 余额端点相对路径；deepseek=/user/balance（跨域去掉 /v1），openrouter=/auth/key。 */
    val balancePath: String = "",
    /** 供应商自带联网搜索（用于默认勾选能力开关）。 */
    val builtinWeb: Boolean = false,
    /** 默认是否声明支持视觉（保存到 profile.supportsVision，走真实图片输入链路）。 */
    val supportsVision: Boolean = false,
    /** 上下文窗口（tokens），0 表示不自动开启上下文提醒。 */
    val contextWindowTokens: Int = 0,
    /** 副标题一句能力摘要。 */
    val summary: String = "",
    /** 获取 Key 的控制台地址。 */
    val keyPortalUrl: String = ""
)

object CloudPresets {
    const val AGNES_CN_URL = "https://apihub.agnes-ai.cn/v1"
    const val AGNES_INTL_URL = "https://apihub.agnes-ai.com/v1"

    val all: List<CloudPreset> = listOf(
        CloudPreset("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-flash",
            supportsVision = true,
            balancePath = "/user/balance",
            contextWindowTokens = 1000000,
            summary = "V4.1 多模态 · 深度思考 · 官方余额监控与低额提醒",
            keyPortalUrl = "https://platform.deepseek.com/api_keys"),
        CloudPreset("moonshot", "Kimi（Moonshot）", "https://api.moonshot.cn/v1", "kimi-k3",
            supportsVision = true,
            contextWindowTokens = 1000000,
            summary = "K3 原生视觉 · 1M 长上下文 · 工具调用与余额查询",
            keyPortalUrl = "https://platform.moonshot.cn/console/api-keys"),
        CloudPreset("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini",
            supportsVision = true,
            contextWindowTokens = 128000,
            summary = "多模态看图 · 原生工具调用 · 思考档位",
            keyPortalUrl = "https://platform.openai.com/api-keys"),
        CloudPreset("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct",
            contextWindowTokens = 32768,
            summary = "多开源模型聚合 · 原生工具 · 官方余额查询",
            keyPortalUrl = "https://cloud.siliconflow.cn/account/ak"),
        CloudPreset("agnes", "Agnes AI", AGNES_CN_URL, "agnes-3.0-flash",
            supportsVision = true,
            contextWindowTokens = 524288,
            summary = "限时免费多模态 · 原生工具 · 512K 长上下文",
            keyPortalUrl = "https://platform.agnes-ai.cn"),
        CloudPreset("dashscope", "通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus",
            supportsVision = false,
            contextWindowTokens = 131072,
            summary = "Qwen 全系列 · 工具调用 · 思考开关",
            keyPortalUrl = "https://bailian.console.aliyun.com/?apiKey=1#/api-key"),
        CloudPreset("zhipu", "智谱 GLM（Z.ai）", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash",
            contextWindowTokens = 131072,
            summary = "GLM 系列 · 工具调用 · OpenAI 兼容",
            keyPortalUrl = "https://open.bigmodel.cn/usercenter/proj-mgmt/apikeys"),
        CloudPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini",
            balancePath = "/auth/key",
            supportsVision = true,
            summary = "全球模型聚合 · 额度查询 · 原生工具",
            keyPortalUrl = "https://openrouter.ai/keys"),
        CloudPreset("ollama", "Ollama（本机）", "http://127.0.0.1:11434/v1", "qwen2.5:7b",
            needsKey = false,
            contextWindowTokens = 32768,
            summary = "本机/局域网免 Key · 隐私本地推理",
            keyPortalUrl = ""),
        CloudPreset("stepfun", "阶跃 StepFun", "https://api.stepfun.com/v1", "step-3.7-flash",
            supportsVision = true,
            contextWindowTokens = 262144,
            summary = "原生多模态推理 · 工具调用 · 256K 上下文",
            keyPortalUrl = "https://platform.stepfun.com/"),
        CloudPreset("internlm", "书生·浦语 InternLM", "https://chat.intern-ai.org.cn/api/v1", "intern-latest",
            supportsVision = false,
            contextWindowTokens = 0,
            summary = "官方 ChatAPI · thinking_mode 思考（限定型号）· 工具模式自动切非流式兼容",
            keyPortalUrl = "https://internlm.intern-ai.org.cn/api/tokens")
    )

    fun byId(id: String): CloudPreset? = all.firstOrNull { it.id == id }
}
