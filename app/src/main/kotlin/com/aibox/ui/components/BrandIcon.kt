package com.aibox.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aibox.R

/**
 * 单色品牌图标识别与渲染。
 *
 * 识别顺序：手动 iconKey → 协议 → providerId → baseUrl host → providerName/model 关键字 → null（回退 Cloud 细线图标）。
 * 所有 VectorDrawable 的 fillColor 统一为白色，由 Compose [Icon] 的 tint 单色染色，深浅色模式均清晰。
 */
object BrandIconResolver {

    /** 全部支持手动指定的品牌 key 与中文说明。 */
    val selectable: List<Pair<String, String>> = listOf(
        "deepseek" to "DeepSeek",
        "openai" to "OpenAI",
        "kimi" to "Kimi（月之暗面）",
        "zai" to "智谱 GLM（Z.ai）",
        "qwen" to "通义千问 Qwen",
        "openrouter" to "OpenRouter",
        "siliconcloud" to "硅基流动",
        "anthropic" to "Anthropic",
        "ollama" to "Ollama",
        "agnes" to "Agnes AI",
        "stepfun" to "阶跃 StepFun",
        "gemini" to "Google Gemini",
        "grok" to "xAI Grok",
        "minimax" to "MiniMax",
        "doubao" to "豆包 / 火山方舟",
        "hunyuan" to "腾讯混元",
        "spark" to "讯飞星火",
        "baidu" to "文心 / 百度千帆",
        "modelscope" to "魔搭 ModelScope",
        "groq" to "Groq",
        "together" to "Together AI",
        "lmstudio" to "LM Studio",
        "cerebras" to "Cerebras",
        "fireworks" to "Fireworks AI",
        "internlm" to "书生·浦语 InternLM",
        "opencode" to "OpenCode",
        "moonshot" to "Moonshot 圆球标（Kimi 备选）",
        "xai" to "xAI 公司标（Grok 备选）",
        "zhipu" to "智谱星点球标（GLM 备选）"
    )

    fun isKnown(key: String): Boolean = resId(key) != null

    fun resolve(
        providerId: String = "",
        protocol: String = "",
        baseUrl: String = "",
        providerName: String = "",
        model: String = "",
        iconKey: String = ""
    ): String? {
        if (iconKey.isNotBlank()) {
            return if (iconKey == "cloud") null else iconKey.takeIf { resId(it) != null }
        }
        // 1. 协议
        when (protocol) {
            "anthropic_messages" -> return "anthropic"
            "ollama_native" -> return "ollama"
        }
        // 2. 预设 providerId
        val pid = providerId.trim().lowercase()
        providerIdMap[pid]?.let { return it }

        // 3. baseUrl host
        val host = extractHost(baseUrl)
        hostMap.forEach { (needle, key) ->
            if (host == needle || host.endsWith(".$needle") || host.contains(needle)) return key
        }
        if (":11434" in baseUrl || host.startsWith("ollama")) return "ollama"

        // 4. 名称 / 模型名关键字兜底
        val hay = "$providerName $model".lowercase()
        keywordRules.forEach { (kw, key) ->
            if (hay.contains(kw)) return key
        }
        return null
    }

    private fun extractHost(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return ""
        val u = runCatching { java.net.URI(if (trimmed.startsWith("http")) trimmed else "http://$trimmed") }.getOrNull()
        return (u?.host ?: "").lowercase()
    }

    private val providerIdMap = mapOf(
        "deepseek" to "deepseek",
        "openai" to "openai",
        "moonshot" to "kimi",
        "kimi" to "kimi",
        "zhipu" to "zai",
        "zai" to "zai",
        "dashscope" to "qwen",
        "qwen" to "qwen",
        "openrouter" to "openrouter",
        "siliconflow" to "siliconcloud",
        "siliconcloud" to "siliconcloud",
        "anthropic" to "anthropic",
        "ollama" to "ollama",
        "agnes" to "agnes",
        "stepfun" to "stepfun",
        "gemini" to "gemini",
        "grok" to "grok",
        "xai" to "grok",
        "minimax" to "minimax",
        "doubao" to "doubao",
        "volces" to "doubao",
        "hunyuan" to "hunyuan",
        "spark" to "spark",
        "baidu" to "baidu",
        "ernie" to "baidu",
        "modelscope" to "modelscope",
        "groq" to "groq",
        "together" to "together",
        "lmstudio" to "lmstudio",
        "cerebras" to "cerebras",
        "fireworks" to "fireworks",
        "internlm" to "internlm",
        "opencode" to "opencode"
    )

    private val hostMap = listOf(
        "deepseek.com" to "deepseek",
        "moonshot.cn" to "kimi",
        "moonshot.ai" to "kimi",
        "bigmodel.cn" to "zai",
        "z.ai" to "zai",
        "aliyuncs.com" to "qwen",
        "openrouter.ai" to "openrouter",
        "siliconflow.cn" to "siliconcloud",
        "siliconflow.com" to "siliconcloud",
        "openai.com" to "openai",
        "anthropic.com" to "anthropic",
        "stepfun.com" to "stepfun",
        "stepfun.ai" to "stepfun",
        "agnes-ai.com" to "agnes",
        "agnes-ai.cn" to "agnes",
        "volces.com" to "doubao",
        "minimaxi.com" to "minimax",
        "minimax.io" to "minimax",
        "generativelanguage.googleapis.com" to "gemini",
        "api.x.ai" to "grok",
        "groq.com" to "groq",
        "together.xyz" to "together",
        "lmstudio.ai" to "lmstudio",
        "cerebras.ai" to "cerebras",
        "fireworks.ai" to "fireworks",
        "modelscope.cn" to "modelscope",
        "xf-yun.com" to "spark",
        "baidubce.com" to "baidu",
        "intern-ai.org.cn" to "internlm"
    )

    private val keywordRules = listOf(
        "agnes" to "agnes",
        "stepfun" to "stepfun",
        "阶跃" to "stepfun",
        "step-" to "stepfun",
        "deepseek" to "deepseek",
        "moonshot" to "kimi",
        "kimi" to "kimi",
        "zhipu" to "zai",
        "智谱" to "zai",
        "glm" to "zai",
        "qwen" to "qwen",
        "通义" to "qwen",
        "claude" to "anthropic",
        "anthropic" to "anthropic",
        "openrouter" to "openrouter",
        "硅基" to "siliconcloud",
        "siliconflow" to "siliconcloud",
        "ollama" to "ollama",
        "gemini" to "gemini",
        "grok" to "grok",
        "minimax" to "minimax",
        "doubao" to "doubao",
        "豆包" to "doubao",
        "hunyuan" to "hunyuan",
        "混元" to "hunyuan",
        "spark" to "spark",
        "星火" to "spark",
        "ernie" to "baidu",
        "文心" to "baidu",
        "modelscope" to "modelscope",
        "魔搭" to "modelscope",
        "groq" to "groq",
        "together" to "together",
        "lmstudio" to "lmstudio",
        "cerebras" to "cerebras",
        "fireworks" to "fireworks",
        "gpt-" to "openai",
        "chatgpt" to "openai",
        "o1-" to "openai",
        "o3-" to "openai",
        "duckduckgo" to "duckduckgo",
        "tavily" to "tavily",
        "exa" to "exa",
        "brave" to "brave",
        "internlm" to "internlm",
        "opencode" to "opencode",
        "internvl" to "internlm",
        "intern-s" to "internlm",
        "intern-latest" to "internlm",
        "书生" to "internlm",
        "浦语" to "internlm"
    )

    @DrawableRes
    fun resId(key: String?): Int? = when (key) {
        "deepseek" -> R.drawable.ic_brand_deepseek
        "openai" -> R.drawable.ic_brand_openai
        "kimi" -> R.drawable.ic_brand_kimi
        "zai" -> R.drawable.ic_brand_zai
        "qwen" -> R.drawable.ic_brand_qwen
        "openrouter" -> R.drawable.ic_brand_openrouter
        "siliconcloud" -> R.drawable.ic_brand_siliconcloud
        "anthropic" -> R.drawable.ic_brand_anthropic
        "ollama" -> R.drawable.ic_brand_ollama
        "agnes" -> R.drawable.ic_brand_agnes
        "stepfun" -> R.drawable.ic_brand_stepfun
        "gemini" -> R.drawable.ic_brand_gemini
        "grok" -> R.drawable.ic_brand_grok
        "minimax" -> R.drawable.ic_brand_minimax
        "doubao" -> R.drawable.ic_brand_doubao
        "hunyuan" -> R.drawable.ic_brand_hunyuan
        "spark" -> R.drawable.ic_brand_spark
        "baidu" -> R.drawable.ic_brand_baidu
        "modelscope" -> R.drawable.ic_brand_modelscope
        "groq" -> R.drawable.ic_brand_groq
        "together" -> R.drawable.ic_brand_together
        "lmstudio" -> R.drawable.ic_brand_lmstudio
        "cerebras" -> R.drawable.ic_brand_cerebras
        "fireworks" -> R.drawable.ic_brand_fireworks
        "duckduckgo" -> R.drawable.ic_brand_duckduckgo
        "tavily" -> R.drawable.ic_brand_tavily
        "exa" -> R.drawable.ic_brand_exa
        "brave" -> R.drawable.ic_brand_brave
        "internlm" -> R.drawable.ic_brand_internlm
        "opencode" -> R.drawable.ic_brand_opencode
        "moonshot" -> R.drawable.ic_brand_moonshot
        "xai" -> R.drawable.ic_brand_xai
        "zhipu" -> R.drawable.ic_brand_zhipu
        else -> null
    }
}

@Composable
fun BrandIcon(
    brandKey: String?,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    tint: Color? = null,
    fallbackTint: Color? = null
) {
    val res = BrandIconResolver.resId(brandKey)
    if (res != null) {
        Icon(
            painter = painterResource(id = res),
            contentDescription = null,
            tint = tint ?: androidx.compose.material3.LocalContentColor.current,
            modifier = modifier.size(size)
        )
    } else {
        Icon(
            imageVector = Icons.Outlined.Cloud,
            contentDescription = null,
            tint = fallbackTint ?: tint ?: androidx.compose.material3.LocalContentColor.current,
            modifier = modifier.size(size)
        )
    }
}
