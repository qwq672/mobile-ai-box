package com.aibox.data.model

import kotlinx.serialization.Serializable

/**
 * 一次推理/请求失败的可展示、可持久化详情。
 *
 * 挂在 [MsgPart] 的 `failure` 字段上随消息一起落库，重进会话仍可看到具体报错。
 * 所有字段均带默认值，保证旧 JSON 反序列化与备份导入兼容。
 */
@Serializable
data class FailureInfo(
    /** 错误类别，取 [Kind] 常量之一。 */
    val kind: String,
    /** 人话结论（卡片标题），如「API Key 无效或鉴权失败」。 */
    val title: String,
    val httpCode: Int = 0,
    val providerCode: String = "",
    val providerMessage: String = "",
    val requestId: String = "",
    val host: String = "",
    val urlPath: String = "",
    val model: String = "",
    val retryAfterSec: Long = 0L,
    val suggestion: String = "",
    /** 原始响应片段或底层异常摘要（已脱敏 Key，用于「详情 / 复制报错」）。 */
    val rawDetail: String = "",
    val occurredAt: Long = System.currentTimeMillis(),
    /** 出错时使用的云端供应商 profile id（0 表示未知/本地模型），用于「去检查 Key」直达编辑页。 */
    val profileId: Long = 0L
) {
    object Kind {
        const val AUTH = "AUTH"
        const val QUOTA_BALANCE = "QUOTA_BALANCE"
        const val FORBIDDEN = "FORBIDDEN"
        const val RATE_LIMIT = "RATE_LIMIT"
        const val NOT_FOUND = "NOT_FOUND"
        const val CONTEXT_TOO_LONG = "CONTEXT_TOO_LONG"
        const val BAD_REQUEST = "BAD_REQUEST"
        const val SERVER_ERROR = "SERVER_ERROR"
        const val TIMEOUT = "TIMEOUT"
        const val NO_NETWORK = "NO_NETWORK"
        const val TLS = "TLS"
        const val STREAM_INTERRUPTED = "STREAM_INTERRUPTED"
        const val NO_MODEL = "NO_MODEL"
        const val NOT_CONFIGURED = "NOT_CONFIGURED"
        const val UNKNOWN = "UNKNOWN"
    }

    /** 一行标题摘要，例如 `API Key 无效或鉴权失败 · HTTP 401`。 */
    fun headline(): String = if (httpCode > 0) "$title · HTTP $httpCode" else title

    /** 一键复制的完整诊断文本（不含明文 Key）。 */
    fun diagnosticText(): String = buildString {
        appendLine("【AIBox 报错诊断】")
        appendLine("结论：${headline()}")
        if (providerCode.isNotBlank()) appendLine("错误码：$providerCode")
        if (providerMessage.isNotBlank()) appendLine("供应商信息：$providerMessage")
        if (model.isNotBlank()) appendLine("模型：$model")
        if (host.isNotBlank()) appendLine("接口：$host$urlPath")
        if (requestId.isNotBlank()) appendLine("Request ID：$requestId")
        if (retryAfterSec > 0L) appendLine("Retry-After：${retryAfterSec}s")
        appendLine("时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(occurredAt))}")
        if (suggestion.isNotBlank()) appendLine("建议：$suggestion")
        if (rawDetail.isNotBlank()) appendLine("原始细节：$rawDetail")
    }.trim()
}
