package com.aibox.ui.chat

import android.util.Base64
import com.aibox.data.model.MsgPart
import com.aibox.domain.tool.ToolFunctionSchema
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 助手消息的时间线解析。
 *
 * 一条回复可能交错出现多段内容（这也是「先思考、再调工具、再回答」的基础）：
 * - `<!--think-->…<!--/think-->`：云端 reasoning_content（由客户端注入）
 * - `<think>…</think>` / `Thinking Process:`：本地模型的原生思考块
 * - `<!--tool:BASE64-->`：客户端 / 云端工具调用与结果（Base64 包 JSON，避免与正文冲突）
 * - ```aibox:tool 代码块 / `<tool_call>`：本地模型按提示词输出的工具调用
 *
 * 解析结果直接用于渲染，因此流式过程中反复调用也不会崩（未闭合的块按「进行中」处理）。
 */
fun parseTimeline(raw: String): List<MsgPart> {
    if (raw.isEmpty()) return emptyList()
    val out = mutableListOf<MsgPart>()
    val buf = StringBuilder()

    fun flushText() {
        val s = buf.toString().trim()
        if (s.isNotEmpty()) out.add(MsgPart.text(s))
        buf.setLength(0)
    }

    // 没有显式标记时，兼容本地模型开头的 "Thinking Process:" / " Thinking"
    val leading = raw.trimStart()
    if (!raw.contains("<!--think-->") && !raw.contains("<think>")) {
        if (leading.startsWith("Thinking Process:") || leading.startsWith(" Thinking")) {
            val isProcess = leading.startsWith("Thinking Process:")
            val prefixLen = if (isProcess) "Thinking Process:".length else " Thinking".length
            val start = raw.indexOf(leading) + prefixLen
            val found = findThinkEnd(raw, start)
            if (found != null) {
                val think = raw.substring(start, found.first).trim()
                val body = raw.substring(found.first + found.second).trim()
                return buildList {
                    if (think.isNotEmpty()) add(MsgPart.think(think))
                    if (body.isNotEmpty()) add(MsgPart.text(body))
                }
            }
            // "Thinking Process:" 却没有结束标记时，别把整篇正文当思考
            if (isProcess) return listOf(MsgPart.text(leading.removePrefix("Thinking Process:").trim()))
            return listOf(MsgPart.think(raw.substring(start).trim()))
        }
    }

    var i = 0
    while (i < raw.length) {
        when {
            raw.startsWith("<!--tool:", i) -> {
                val end = raw.indexOf("-->", i)
                if (end < 0) {
                    i = raw.length
                } else {
                    flushText()
                    decodeToolMarker(raw.substring(i + 8, end))?.let { addTool(out, it) }
                    i = end + 3
                }
            }

            raw.startsWith(CLOUD_THINK_OPEN, i) -> {
                flushText()
                val end = raw.indexOf(CLOUD_THINK_CLOSE, i + CLOUD_THINK_OPEN.length)
                val body = if (end < 0) raw.substring(i + CLOUD_THINK_OPEN.length)
                else raw.substring(i + CLOUD_THINK_OPEN.length, end)
                out.add(MsgPart.think(body.trim()))
                i = if (end < 0) raw.length else end + CLOUD_THINK_CLOSE.length
            }

            raw.startsWith(CLOUD_THINK_CLOSE, i) -> i += CLOUD_THINK_CLOSE.length

            raw.startsWith("<think>", i) -> {
                flushText()
                val found = findThinkEnd(raw, i + 7)
                val body = if (found == null) raw.substring(i + 7) else raw.substring(i + 7, found.first)
                out.add(MsgPart.think(body.trim()))
                i = if (found == null) raw.length else found.first + found.second
            }

            raw.startsWith("</think>", i) -> i += 8

            raw.startsWith("<tool_call>", i) -> {
                val end = raw.indexOf("</tool_call>", i)
                val body = if (end < 0) raw.substring(i + 11) else raw.substring(i + 11, end)
                flushText()
                decodeToolCall(body)?.let {
                    addTool(
                        out,
                        MsgPart.tool(
                            toolId = it.name,
                            toolName = it.name,
                            args = it.argumentsJson,
                            running = end < 0
                        )
                    )
                }
                i = if (end < 0) raw.length else end + 12
            }

            raw.startsWith(TOOL_FENCE, i) -> {
                val end = raw.indexOf("```", i + TOOL_FENCE.length)
                val body = if (end < 0) raw.substring(i + TOOL_FENCE.length) else raw.substring(i + TOOL_FENCE.length, end)
                flushText()
                decodeToolCall(body)?.let {
                    addTool(
                        out,
                        MsgPart.tool(
                            toolId = it.name,
                            toolName = it.name,
                            args = it.argumentsJson,
                            running = end < 0
                        )
                    )
                }
                i = if (end < 0) raw.length else end + 3
            }

            else -> {
                buf.append(raw[i])
                i++
            }
        }
    }
    flushText()
    return out
}

/**
 * 去掉 assistant 文本里的工具调用块（模型原生 `<tool_call>` 与旧 `aibox:tool` 围栏都剥）。
 * 回填上下文时用：工具块已经被单独执行过，重复喂回会强化「每轮都调工具」的 few-shot，
 * 还会让同一段前缀重复渲染、破坏 LCP 前缀复用。未闭合的尾块也一并清掉（截断场景）。
 */
fun stripToolCallBlocks(raw: String): String {
    if (raw.isEmpty()) return raw
    var s = raw
    s = Regex("```aibox:tool[\\s\\S]*?```").replace(s, "")
    s = Regex("<tool_call>[\\s\\S]*?</tool_call>").replace(s, "")
    s = Regex("```aibox:tool[\\s\\S]*$").replace(s, "")
    s = Regex("<tool_call>[\\s\\S]*$").replace(s, "")
    return s.trim()
}

/** 从模型输出里取出第一个工具调用（本地模型文本协议）。没有则返回 null。 */
fun extractToolCall(raw: String): ToolCall? {
    val fence = raw.indexOf(TOOL_FENCE)
    if (fence >= 0) {
        val end = raw.indexOf("```", fence + TOOL_FENCE.length)
        val body = if (end < 0) raw.substring(fence + TOOL_FENCE.length) else raw.substring(fence + TOOL_FENCE.length, end)
        decodeToolCall(body)?.let { return it }
    }
    val tag = raw.indexOf("<tool_call>")
    if (tag >= 0) {
        val end = raw.indexOf("</tool_call>", tag)
        val body = if (end < 0) raw.substring(tag + 11) else raw.substring(tag + 11, end)
        decodeToolCall(body)?.let { return it }
    }
    return null
}

/** 工具调用（名称 + 参数）。 */
data class ToolCall(
    val name: String,
    val argumentsJson: String,
    val arguments: Map<String, Any>
)

/**
 * 把消息里的客户端标记去掉，用于回传给模型的对话历史。
 * 模型不需要看到 `<!--think-->` / `<!--tool:...-->` 这类内部标记。
 */
fun stripTimelineMarkers(content: String): String =
    content.replace(TIMELINE_MARKER_REGEX, "").trim()

/** 云端 / 工具结果共用的标记编码（Base64 避免正文里出现 `-->` 冲突）。 */
fun encodeToolPartMarker(part: MsgPart): String {
    val json = markerJson.encodeToString(part)
    val b64 = Base64.encodeToString(json.toByteArray(), Base64.NO_WRAP)
    return "<!--tool:$b64-->"
}

/**
 * 给本地模型注入工具说明（云端走原生 function calling，不需要这段）。
 *
 * 每个工具只占一行（名称 + 参数键 + 截断后的说明），不再内联完整 JSON Schema：
 * 小模型上下文有限，长 schema 会显著提高复读与胡编工具参数的概率。
 */
fun buildToolPrompt(tools: List<ToolFunctionSchema>): String {
    if (tools.isEmpty()) return ""
    val lines = tools.joinToString("\n") { t ->
        val params = parameterSummary(t.parameters)
        val desc = t.description.lineSequence().firstOrNull()?.trim()?.take(60).orEmpty()
        if (params.isBlank()) "- ${t.name}：$desc" else "- ${t.name}（$params）：$desc"
    }
    return """# 工具使用规则（严格遵守）
本轮允许调用的工具共 ${tools.size} 个：
$lines

【默认不调用】
- 日常聊天、问候寒暄、闲聊、情绪陪伴、常识问答、解释概念、翻译、写作、续写、总结已知信息：一律不调用工具，直接用文字回答。
- 用户没有明确要求执行某个具体动作，也不需要实时信息或精确计算时：不调用工具。
- 只是提到某个工具/功能名称，或想展示自己会用什么工具：不调用工具。
- 拿不准该不该调用：不调用，直接回答。

【仅在以下情况调用】
- 用户明确要求执行动作（搜索/查资料、算数、看时间日期或设备信息、读写文件、发邮件、拨号等），且上方确实有对应工具。
- 一次回复最多调用一个工具；输出工具块后立刻停止本轮，等待「工具执行结果」，再基于真实结果用文字回答。不要连续调用工具，不要编造执行结果。
- 缺少必填参数时先向用户提问，不要猜测工具名或参数。

【调用格式】
确实要调用时，整条回复只能是下面这一段，前后一个字都不要写，也不要用代码块或自定义标记：
<tool_call>
{"name":"工具名","arguments":{...}}
</tool_call>
工具名必须与上方列表完全一致，参数类型必须符合声明。
不调用工具时直接输出正常回答，绝对不要输出 <tool_call>、工具示例或任何 JSON。"""
}

/**
 * 本地的小模型容易把「工具列表」当成必须展示的能力，连「你好」都要调一次工具。
 * 纯寒暄 / 极短闲聊轮次直接不向模型暴露工具协议，从源头杜绝误调用；
 * 一旦用户消息里出现明确动作或实时信息诉求，仍按完整工具集处理。
 */
private val LOCAL_CHATTER_RE = Regex(
    "^(你好|您好|嗨|哈喽|hi|hello|hey|在吗|在不在|谢谢|多谢|感谢|再见|拜拜|晚安|早安|早上好|中午好|下午好|晚上好|" +
        "你是谁|你叫什么|介绍一下自己|哈哈|呵呵|嗯嗯|哦|好呀|好的|可以|没问题|挺好|我也是|真的吗|为什么|怎么了|" +
        "最近有啥事|随便聊聊|聊会儿天)[!！?？。.,，\\s~～]*$",
    RegexOption.IGNORE_CASE
)

private val LOCAL_ACTION_SINGLE_CHARS = charArrayOf(
    '查', '搜', '算', '找', '读', '写', '发', '打', '拨', '开', '关', '设', '画'
)

private val LOCAL_ACTION_KEYWORDS = listOf(
    "运行", "执行", "生成", "文件", "邮件", "短信", "电话", "地图", "定位", "天气",
    "时间", "日期", "电量", "设备", "网页", "链接", "截图", "安装", "删除", "保存",
    "搜索", "计算", "帮我", "请帮"
)

fun shouldExposeToolsForLocalTurn(lastUserText: String): Boolean {
    val text = lastUserText.trim()
    if (text.isEmpty() || text.length > 28) return true
    if (text.indexOfAny(LOCAL_ACTION_SINGLE_CHARS) >= 0) return true
    if (LOCAL_ACTION_KEYWORDS.any { text.contains(it) }) return true
    return !LOCAL_CHATTER_RE.matches(text)
}

/**
 * 从 JSON Schema 提取「参数名: 类型 - 说明」。
 *
 * 只给参数名是不够的：小模型不知道 `expression` 期待的是算式，
 * 会把「请告诉我你想算什么」整句塞进去，导致工具直接失败。
 */
private fun parameterSummary(schema: String): String = runCatching {
    val props = markerJson.parseToJsonElement(schema).jsonObject["properties"]?.jsonObject
        ?: return@runCatching ""
    props.entries.joinToString(", ") { (name, element) ->
        val obj = runCatching { element.jsonObject }.getOrNull()
        val type = obj?.get("type")?.jsonPrimitive?.content ?: "string"
        val desc = obj?.get("description")?.jsonPrimitive?.content
            ?.lineSequence()?.firstOrNull()?.trim()?.take(36)
        if (desc.isNullOrBlank()) "$name: $type" else "$name: $type - $desc"
    }
}.getOrDefault("")

// ---------------- 内部实现 ----------------

private const val CLOUD_THINK_OPEN = "<!--think-->"
private const val CLOUD_THINK_CLOSE = "<!--/think-->"
private const val TOOL_FENCE = "```aibox:tool"

private val TIMELINE_MARKER_REGEX =
    Regex("<!--/?think-->|<!--tool:[A-Za-z0-9+/=]+-->")

private val markerJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private fun findThinkEnd(src: String, from: Int): Pair<Int, Int>? {
    var best: Pair<Int, Int>? = null
    for (mark in THINK_CLOSE_MARKS) {
        val idx = src.indexOf(mark, from)
        if (idx >= 0 && (best == null || idx < best.first)) best = idx to mark.length
    }
    return best
}

private val THINK_CLOSE_MARKS = listOf(
    "</think>",
    "<｜end▁of▁thinking｜>",
    "<|end_of_thinking|>",
    "<|/think|>"
)

/** 连续出现「进行中 → 完成」的同名工具标记时合并成一条。 */
private fun addTool(out: MutableList<MsgPart>, part: MsgPart) {
    val last = out.lastOrNull()
    if (last != null && last.kind == MsgPart.KIND_TOOL &&
        last.toolId == part.toolId && last.running && !part.running
    ) {
        val preservedStart = if (part.startedAtMs > 0L) part.startedAtMs else last.startedAtMs
        val resolvedDuration = if (part.durationMs > 0L) part.durationMs else if (preservedStart > 0L) {
            (System.currentTimeMillis() - preservedStart).coerceAtLeast(0L)
        } else 0L
        out[out.lastIndex] = part.copy(startedAtMs = preservedStart, durationMs = resolvedDuration)
        return
    }
    out.add(part)
}

private fun decodeToolMarker(b64: String): MsgPart? = runCatching {
    val json = String(Base64.decode(b64, Base64.NO_WRAP))
    markerJson.decodeFromString<MsgPart>(json)
}.getOrNull()

private fun decodeToolCall(body: String): ToolCall? {
    val text = body.trim().removePrefix("json").trim()
    if (text.isEmpty() || !text.startsWith("{")) return null
    val obj = runCatching { markerJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
    val name = (obj["name"] ?: obj["tool"] ?: obj["function"])?.let { primitiveText(it) }
        ?.takeIf { it.isNotBlank() } ?: return null
    val argsEl = obj["arguments"] ?: obj["parameters"] ?: obj["params"]
    val argsObj = when (argsEl) {
        is JsonObject -> argsEl
        is JsonPrimitive -> runCatching {
            markerJson.parseToJsonElement(argsEl.content).jsonObject
        }.getOrNull()
        else -> null
    }
    return ToolCall(
        name = name,
        argumentsJson = argsObj?.toString() ?: "{}",
        arguments = argsObj?.mapValues { (_, v) -> toAny(v) } ?: emptyMap()
    )
}

private fun primitiveText(el: JsonElement): String? = (el as? JsonPrimitive)?.content

private fun toAny(el: JsonElement): Any = when (el) {
    is JsonObject -> el.mapValues { (_, v) -> toAny(v) }
    is JsonArray -> el.map { toAny(it) }
    is JsonPrimitive -> when {
        el.isString -> el.content
        el.booleanOrNull != null -> el.booleanOrNull!!
        el.doubleOrNull != null -> el.doubleOrNull!!
        else -> el.content
    }
}


// ---------------- 群聊悄悄沉默工具（不进 ToolRegistry，只在群成员回合临时下发） ----------------

const val GROUP_STAY_SILENT_TOOL: String = "stay_silent"

fun groupSilentToolSchema(): ToolFunctionSchema = ToolFunctionSchema(
    name = GROUP_STAY_SILENT_TOOL,
    description = "在群聊中本轮保持沉默、不发言。当你不想接话、插话会打断别人、话题与你无关或想安静围观时调用；调用后本轮立即结束，不会再生成任何发言。被用户明确点名时通常直接回答，不必调用。",
    parameters = "{\"type\":\"object\",\"properties\":{}}"
)

fun buildGroupSilentToolPrompt(isCloud: Boolean): String {
    return if (isCloud) {
        "【沉默工具】本轮你有工具 stay_silent。想说话就直接在正文里写发言；不想说话、插话不合适或话题与你无关时，直接调用 stay_silent 工具（它会立即结束你的本轮，不会在群里发出任何消息，也不要在正文里解释）。两者只选其一。"
    } else {
        "【沉默工具】本轮你有工具 stay_silent（参数为空 {}）。\n" +
            "- 想说话：直接写你的发言正文，不要调用任何工具，不要输出代码块。\n" +
            "- 不想说话（不想接话、插话会打断别人、话题与你无关、或想安静围观）：只输出下面这一个工具调用代码块，前后一个字都不要写：\n" +
            "<tool_call>\n{\"name\":\"stay_silent\",\"arguments\":{}}\n</tool_call>\n" +
            "调用 stay_silent 后你本轮不会在群里发出消息，不要边写正文边调用它。"
    }
}

/**
 * 只根据「明确的工具调用结构」判断角色是否要沉默（围栏块、<tool_call> 或整段 JSON）。
 * 正文里出现 PASS / 想安静 等字样一律不判沉默；JSON 对单引号、未加引号键、尾逗号做宽容解析。
 */
fun detectGroupSilentCall(raw: String): Boolean {
    if (raw.isBlank()) return false
    val bodies = mutableListOf<String>()
    val fenceRe = Regex("```aibox:tool([\\s\\S]*?)(?:```|\$)")
    fenceRe.findAll(raw).forEach { bodies.add(it.groupValues[1]) }
    val tagRe = Regex("<tool_call>([\\s\\S]*?)(?:</tool_call>|$)")
    tagRe.findAll(raw).forEach { bodies.add(it.groupValues[1]) }
    val trimmed = raw.trim()
    if (trimmed.startsWith("{")) bodies.add(trimmed)
    if (bodies.isEmpty()) return false

    val lenient = Json {
        ignoreUnknownKeys = true
        isLenient = true
        allowTrailingComma = true
    }
    val nameRe = Regex("[\"']?(?:name|tool|function)[\"']?\\s*[:：]\\s*[\"']?([A-Za-z_][A-Za-z0-9_-]*)[\"']?")
    for (b in bodies) {
        val cleanB = b.trim().removePrefix("json").trim()
            .replace('＂', '"')
            .replace(Regex(",\\s*([}\\]])"), "\$1")
        val parsedName = runCatching {
            val el = lenient.parseToJsonElement(cleanB) as? JsonObject
            (el?.get("name") ?: el?.get("tool") ?: el?.get("function"))?.jsonPrimitive?.content
        }.getOrNull()
        val candidate = parsedName ?: nameRe.find(cleanB)?.groupValues?.getOrNull(1)
        val norm = candidate?.trim()?.lowercase()?.replace('-', '_')
        if (norm == GROUP_STAY_SILENT_TOOL) return true
    }
    return false
}
