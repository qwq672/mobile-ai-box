package com.aibox.domain.cloud

/**
 * 已接通运行时链路的供应商原生联网能力判定。
 *
 * 假徽章红线：只有这里明确返回非 null 的厂商 + 域名 + 模型族，UI 才允许显示「模型自带联网」开关/徽章。
 * Agnes、阶跃等未接通官方原生搜索参数的供应商一律返回 null（继续走 App 的 web_search 工具）。
 * DeepSeek：官方 2026-11 开放全家桶应用 API，deepseek-flash（V4.1-Flash）支持服务端
 * deepseek_web_search（联网/深度思考搜索）与 deepseek_read_url（阅读链接）。
 * 注意 DeepSeek 官方硬限制：原生工具不能与其他自定义 function 工具在同一请求混用（否则 400）。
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
        "Kimi 内置联网工具",
        "由 Moonshot 服务端执行搜索，按官方规则计费"
    ),
    DASHSCOPE(
        "通义原生联网",
        "通义 DashScope 原生联网（enable_search）",
        "按百炼搜索策略计费（默认 turbo），仅在对话内服务端执行"
    ),
    ZHIPU(
        "智谱原生联网",
        "智谱原生联网（web_search 工具）",
        "按智谱 web_search 工具定价计费，由服务端直接融合进回答"
    ),
    DEEPSEEK(
        "DeepSeek 官方联网",
        "DeepSeek 官方联网搜索与阅读链接（deepseek_web_search / deepseek_read_url）",
        "由 DeepSeek 服务端执行搜索与抓取（官方当前服务端工具搜索/抓取不计工具费，仅收模型 token，以官方账单页为准）；官方限制开启时请求不混用本地自定义工具"
    )
}

object NativeWebSearch {
    fun detect(baseUrl: String, model: String): NativeWebKind? {
        val b = baseUrl.lowercase()
        val m = model.lowercase().trim()
        if (b.isBlank() || m.isBlank()) return null
        val moonshotHost = b.contains("api.moonshot.cn") || b.contains("api.moonshot.ai")
        if (moonshotHost && (m.startsWith("kimi-") || m.startsWith("moonshot-"))) {
            return if (m.contains("k3") || m.contains("kimi-latest")) NativeWebKind.KIMI_FORMULA else NativeWebKind.KIMI_LEGACY
        }
        if (b.contains("dashscope.aliyuncs.com") && (m.startsWith("qwen") || m.startsWith("qwq"))) {
            return NativeWebKind.DASHSCOPE
        }
        if ((b.contains("open.bigmodel.cn") || b.contains("api.z.ai")) && m.startsWith("glm")) {
            return NativeWebKind.ZHIPU
        }
        // DeepSeek 原生联网/阅读工具官方当前指定 deepseek-flash 模型
        if (isDeepSeekOfficialHost(b) && m.startsWith("deepseek-flash")) {
            return NativeWebKind.DEEPSEEK
        }
        return null
    }

    fun isDeepSeekOfficialHost(baseUrl: String): Boolean = baseUrl.lowercase().contains("api.deepseek.com")

    /** 编辑页保存组时，用任一已填模型匹配（运行时每次请求还会按实际激活 model 再判一次）。 */
    fun detectAny(baseUrl: String, models: List<String>): NativeWebKind? =
        models.map { it.trim() }.firstNotNullOfOrNull { detect(baseUrl, it) }

    /** 模型列表还没输入完时按 Base URL 给一个候选通道（仅用于编辑页开关占位；运行时再按真实 model 精确判定）。 */
    fun detectForHostHint(baseUrl: String): NativeWebKind? {
        val b = baseUrl.lowercase()
        return when {
            b.contains("api.moonshot.cn") || b.contains("api.moonshot.ai") -> NativeWebKind.KIMI_FORMULA
            b.contains("dashscope.aliyuncs.com") -> NativeWebKind.DASHSCOPE
            b.contains("open.bigmodel.cn") || b.contains("api.z.ai") -> NativeWebKind.ZHIPU
            isDeepSeekOfficialHost(b) -> NativeWebKind.DEEPSEEK
            else -> null
        }
    }

    /** 模型列表还没输入时，按 Base URL 判断供应商家族是否属于已接通范围。 */
    fun isKnownNativeHost(baseUrl: String): Boolean {
        val b = baseUrl.lowercase()
        return b.contains("api.moonshot.cn") || b.contains("api.moonshot.ai") ||
            b.contains("dashscope.aliyuncs.com") || b.contains("open.bigmodel.cn") ||
            b.contains("api.z.ai") || isDeepSeekOfficialHost(b)
    }

    /** 对具体配置是否实际生效原生联网（含 DeepSeek「仅原生阅读链接」模式：builtinWebSearch=false 但 builtinUrlReader=true）。 */
    fun activeKind(config: CloudConfig): NativeWebKind? {
        if (!config.enabled) return null
        val kind = detect(config.baseUrl, config.model) ?: return null
        if (config.builtinWebSearch) return kind
        if (kind == NativeWebKind.DEEPSEEK && config.builtinUrlReader) return kind
        return null
    }

    fun isActive(config: CloudConfig): Boolean = activeKind(config) != null
}
