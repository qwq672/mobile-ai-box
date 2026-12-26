package com.aibox.domain.cloud

/**
 * 供应商 API 原生联网能力判定。
 *
 * 已解除「只有 DeepSeek / Kimi 等白名单才能开 API 联网」的限制：
 * 只要模型供应商是云端 OpenAI 兼容接口，用户开启「供应商联网搜索」后就会真实下发对应搜索参数；
 * `webSearchDialect` 默认 auto 按 host 智能识别，也可手动指定参数方言。
 * 与「APP 联网搜索」（本地 function calling 工具 web_search/url_reader）是两条独立通道。
 */
enum class NativeWebKind(
    val shortLabel: String,
    val detailLabel: String,
    val billingNote: String
) {
    KIMI_FORMULA(
        "Kimi 官方联网",
        "Kimi Formula 官方联网（web-search 服务端工具）",
        "由 Moonshot 服务端执行搜索，按官方工具调用次数计费"
    ),
    KIMI_LEGACY(
        "Kimi 官方联网",
        "Kimi 内置联网工具（\$web_search）",
        "由 Moonshot 服务端执行搜索，按官方规则计费"
    ),
    DASHSCOPE(
        "通义原生联网",
        "enable_search=true（通义 / 百炼兼容）",
        "由供应商服务端执行搜索，按供应商规则计费"
    ),
    ZHIPU(
        "智谱原生联网",
        "web_search 工具（智谱 GLM）",
        "按智谱 web_search 工具定价计费，由服务端直接融合进回答"
    ),
    DEEPSEEK(
        "DeepSeek 官方联网",
        "deepseek_web_search / deepseek_read_url",
        "由 DeepSeek 服务端执行搜索与抓取；官方限制开启时请求不混用本地自定义工具"
    ),
    OPENAI_WEB_OPTIONS(
        "OpenAI 原生联网",
        "web_search_options（OpenAI Chat 原生参数）",
        "由 OpenAI 兼容服务端执行搜索，按供应商规则计费"
    ),
    OPENROUTER_PLUGIN(
        "OpenRouter 联网",
        "plugins: [{\"id\":\"web\"}]（OpenRouter 插件通道）",
        "由 OpenRouter 统一搜索插件执行，费用计入 OpenRouter 账单"
    ),
    GENERIC_ENABLE_SEARCH(
        "通用 API 联网",
        "通用 enable_search=true 参数",
        "由供应商服务端执行搜索（需供应商后端支持 enable_search 参数）"
    )
}

object WebSearchDialects {
    const val AUTO = "auto"
    val options: List<Pair<String, String>> = listOf(
        "auto" to "自动识别（按 Base URL 匹配，未识别用通用 enable_search）",
        "enable_search" to "通用 enable_search=true",
        "web_search_options" to "OpenAI web_search_options",
        "openrouter" to "OpenRouter plugins web",
        "zhipu" to "智谱 tools web_search",
        "kimi" to "Kimi builtin_function \$web_search",
        "deepseek" to "DeepSeek deepseek_web_search / read_url"
    )

    fun label(id: String): String = options.firstOrNull { it.first == id }?.second ?: options.first().second
}

object NativeWebSearch {
    fun detect(baseUrl: String, model: String, dialect: String = WebSearchDialects.AUTO): NativeWebKind? {
        val b = baseUrl.lowercase()
        val m = model.lowercase().trim()
        if (b.isBlank()) return null

        when (dialect) {
            "enable_search" -> return NativeWebKind.GENERIC_ENABLE_SEARCH
            "web_search_options" -> return NativeWebKind.OPENAI_WEB_OPTIONS
            "openrouter" -> return NativeWebKind.OPENROUTER_PLUGIN
            "zhipu" -> return NativeWebKind.ZHIPU
            "kimi" -> return NativeWebKind.KIMI_LEGACY
            "deepseek" -> return NativeWebKind.DEEPSEEK
        }

        val moonshotHost = b.contains("api.moonshot.cn") || b.contains("api.moonshot.ai")
        if (moonshotHost) {
            return if (m.contains("k3") || m.contains("kimi-latest")) NativeWebKind.KIMI_FORMULA else NativeWebKind.KIMI_LEGACY
        }
        if (b.contains("dashscope.aliyuncs.com")) return NativeWebKind.DASHSCOPE
        if (b.contains("open.bigmodel.cn") || b.contains("api.z.ai")) return NativeWebKind.ZHIPU
        if (b.contains("openrouter.ai")) return NativeWebKind.OPENROUTER_PLUGIN
        if (b.contains("api.openai.com")) return NativeWebKind.OPENAI_WEB_OPTIONS
        if (isDeepSeekOfficialHost(b)) {
            return if (m.startsWith("deepseek-flash") || m.isBlank()) NativeWebKind.DEEPSEEK
            else NativeWebKind.GENERIC_ENABLE_SEARCH
        }
        // 任意其他供应商：开启后默认可用通用 enable_search 参数（服务端支持即生效）
        return NativeWebKind.GENERIC_ENABLE_SEARCH
    }

    fun isDeepSeekOfficialHost(baseUrl: String): Boolean = baseUrl.lowercase().contains("api.deepseek.com")

    fun detectAny(baseUrl: String, models: List<String>, dialect: String = WebSearchDialects.AUTO): NativeWebKind? =
        detect(baseUrl, models.map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty(), dialect)

    fun detectForHostHint(baseUrl: String, dialect: String = WebSearchDialects.AUTO): NativeWebKind? =
        detect(baseUrl, "", dialect)

    fun isKnownNativeHost(baseUrl: String): Boolean = baseUrl.isNotBlank()

    /** 对具体配置是否实际生效原生联网（含 DeepSeek「仅原生阅读链接」模式）。 */
    fun activeKind(config: CloudConfig): NativeWebKind? {
        if (!config.enabled || config.baseUrl.isBlank()) return null
        val kind = detect(config.baseUrl, config.model, config.webSearchDialect) ?: return null
        if (config.builtinWebSearch) return kind
        if (kind == NativeWebKind.DEEPSEEK && config.builtinUrlReader) return kind
        return null
    }

    fun isActive(config: CloudConfig): Boolean = activeKind(config) != null
}
