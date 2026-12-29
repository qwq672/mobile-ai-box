package com.aibox.data.model

import kotlinx.serialization.Serializable

/**
 * 一条助手消息内部的时间线段。
 *
 * 一条回复可以交错包含多个段：思考 → 工具调用 → 正文 → 再思考 → 正文……
 * 用 [kind] 区分类型，避免 sealed class 在 JSON 持久化时需要多态配置。
 *
 * - [KIND_TEXT]：正文（Markdown）
 * - [KIND_THINK]：思考过程（可折叠）
 * - [KIND_TOOL]：一次工具调用（含参数 / 输出 / 搜索结果）
 */
@Serializable
data class MsgPart(
    val kind: String,
    val text: String = "",
    val toolId: String = "",
    val toolName: String = "",
    val args: String = "",
    val running: Boolean = false,
    val success: Boolean = true,
    val output: String = "",
    val hits: List<ToolHit> = emptyList(),
    /** 工具抓到并落盘的图片本地路径（filesDir/images/），UI 据此渲染缩略图网格。默认空，兼容历史会话。 */
    val images: List<String> = emptyList(),
    /** 与 [images] 一一对应的来源/许可署名（CC-BY 等），缩略图下弱化小字展示。默认空，兼容历史会话。 */
    val imageCredits: List<String> = emptyList(),
    /** [KIND_ERROR] 类型段携带的具体报错详情（不落 LLM 上下文，仅供界面展示与持久化）。 */
    val failure: FailureInfo? = null,
    /** 可选：该段开始的 Unix 毫秒时间戳（0 表示未知，历史消息不补假时间）。 */
    val startedAtMs: Long = 0L,
    /** 可选：该段实际耗时毫秒（0 表示未知）。 */
    val durationMs: Long = 0L,
    /** 工具或回合是否被用户手动停止（区别于工具自身报错）。 */
    val stopped: Boolean = false
) {
    companion object {
        const val KIND_TEXT = "text"
        const val KIND_THINK = "think"
        const val KIND_TOOL = "tool"
        const val KIND_ERROR = "error"
        const val KIND_STOP = "stop"

        fun error(info: FailureInfo) = MsgPart(KIND_ERROR, failure = info)
        fun stop(reason: String = "已停止") = MsgPart(KIND_STOP, text = reason)

        fun text(value: String) = MsgPart(KIND_TEXT, text = value)
        fun think(value: String) = MsgPart(KIND_THINK, text = value)
        fun tool(
            toolId: String,
            toolName: String,
            args: String,
            running: Boolean = false,
            success: Boolean = true,
            output: String = "",
            hits: List<ToolHit> = emptyList(),
            images: List<String> = emptyList(),
            imageCredits: List<String> = emptyList(),
            startedAtMs: Long = 0L,
            durationMs: Long = 0L
        ) = MsgPart(
            kind = KIND_TOOL,
            toolId = toolId,
            toolName = toolName.ifBlank { toolId },
            args = args,
            running = running,
            success = success,
            output = output,
            hits = hits,
            images = images,
            imageCredits = imageCredits,
            startedAtMs = startedAtMs,
            durationMs = durationMs
        )
    }
}

/** 工具返回的一条搜索结果（联网搜索 / URL 阅读等）。 */
@Serializable
data class ToolHit(
    val title: String,
    val url: String,
    val snippet: String = ""
)
