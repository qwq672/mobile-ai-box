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

/** 本地工具协议家族：按模型族选择最贴合其训练分布的提示与回填格式。 */
enum class ToolProtocolStyle { QWEN, LLAMA, MISTRAL, GENERIC }

/**
 * 从模型输出里取出第一个工具调用。支持：
 * <tool_call> 标签（含未闭合）、```aibox:tool / ```json 围栏、<|python_tag|>、
 * [TOOL_CALLS]name{...}，以及正文中夹带的裸 JSON（需含 name 与参数字段，防止误吃正文示例）。
 * 只解析 </think> 之后的内容；存在 <think> 但未闭合（思考中被截断）一律不执行。
 */
fun extractToolCall(raw: String): ToolCall? {
    if (raw.isBlank()) return null
    val lastCloseThink = raw.lastIndexOf("</think>")
    val afterLastThink = when {
        lastCloseThink >= 0 -> raw.substring(lastCloseThink + 8)
        raw.contains("<think>") -> ""
        else -> raw
    }
    val visible = THINK_CLOSED_REGEX.replace(afterLastThink, "")
    if (visible.isBlank()) return null

    data class Segment(val start: Int, val body: String)
    val segments = mutableListOf<Segment>()
    val openers = listOf("<tool_call>", TOOL_FENCE, "<|python_tag|>", "[TOOL_CALLS]")
    var idx = 0
    while (idx < visible.length) {
        var bestTag: String? = null
        var bestPos = -1
        for (op in openers) {
            val p = visible.indexOf(op, idx)
            if (p >= 0 && (bestPos < 0 || p < bestPos)) { bestPos = p; bestTag = op }
        }
        if (bestTag == null || bestPos < 0) break
        when (bestTag) {
            "<|python_tag|>" -> {
                segments.add(Segment(bestPos, visible.substring(bestPos + bestTag.length)))
                break
            }
            "[TOOL_CALLS]" -> {
                val body = visible.substring(bestPos + bestTag.length)
                segments.add(Segment(bestPos, body))
                // Mistral 风格 [TOOL_CALLS]name{...}
                val m = Regex("""^\s*([A-Za-z_][A-Za-z0-9_.-]*)\s*(\{[\s\S]*)""").find(body)
                if (m != null) segments.add(Segment(bestPos, """{"name":"${m.groupValues[1]}","arguments":${m.groupValues[2]}"""))
                break
            }
            else -> {
                val tagClose = if (bestTag == "<tool_call>") "</tool_call>" else "```"
                val openLen = if (bestTag.startsWith("```")) bestTag.length else bestTag.length
                val bodyStart = bestPos + openLen
                val end = visible.indexOf(tagClose, bodyStart)
                val body = if (end < 0) visible.substring(bodyStart) else visible.substring(bodyStart, end)
                segments.add(Segment(bestPos, body))
                idx = if (end < 0) visible.length else end + tagClose.length
            }
        }
    }
    for (s in segments.sortedBy { it.start }) decodeToolCall(s.body)?.let { return it }

    // 整段回复本身是一个 ```json 围栏：大概率是无标签小模型吐的工具 JSON
    val tv = visible.trimStart()
    if (tv.startsWith("```json") || tv.startsWith("```JSON")) {
        val endFence = tv.indexOf("```", 5)
        val body = if (endFence < 0) tv.substring(3) else tv.substring(tv.indexOf('\n').takeIf { it > 0 && it < endFence } ?: 5, endFence)
        decodeToolCall(body)?.let { return it }
        decodeToolCall(tv)?.let { return it }
    }

    // 裸 JSON 兜底：整段 JSON，或短前缀（如「好的：」「<|python_tag|>」）+ 单个带参 JSON。
    // 正文长文中的 JSON 示例不触发，兼顾「能调用」与「不乱调用」。
    val trimmed = visible.trim()
    if (trimmed.startsWith("{")) decodeToolCall(trimmed)?.let { return it }
    val firstBrace = trimmed.indexOf('{')
    if (firstBrace in 1..16) {
        val prefix = trimmed.substring(0, firstBrace)
        val objStr = extractBalancedObject(trimmed.substring(firstBrace))
        if (objStr != null) {
            val suffix = trimmed.substring(firstBrace + objStr.length).trim().trim('`')
            if (suffix.isEmpty() || suffix == "}") {
                val obj = runCatching { lenientToolJson.parseToJsonElement(objStr) as? JsonObject }.getOrNull()
                if (obj != null && (obj.containsKey("arguments") || obj.containsKey("parameters") || obj.containsKey("params"))) {
                    parseToolCallFromObject(obj)?.let { return it }
                }
            }
        }
    }
    return null
}

/**
 * 去掉工具调用块（含已执行工具对应的裸 JSON），用于把模型输出回填上下文与展示正文，
 * 避免「执行了工具，但聊天气泡里又出现一大段原始 JSON」。
 */
fun stripExecutedToolBlocks(raw: String): String {
    var s = stripToolCallBlocks(raw)
    // 剥 <tool_call> / ```json 围栏中的工具 JSON
    // 去掉首个若是工具 JSON 的 ```json 围栏
    val tv = s.trimStart()
    if (tv.startsWith("```json") || tv.startsWith("```JSON")) {
        val endFence = s.indexOf("```", s.indexOf("```") + 3)
        if (endFence > 0) {
            val block = s.substring(s.indexOf("```"), endFence + 3)
            if (decodeToolCall(block) != null) s = (s.substring(0, s.indexOf("```")) + s.substring(endFence + 3)).trim()
        }
    }
    // 剥 <|python_tag|> 后紧随的 JSON 对象（不删后续正常文本）
    for (marker in listOf("<|python_tag|>", "[TOOL_CALLS]")) {
        while (true) {
            val idx = s.indexOf(marker)
            if (idx < 0) break
            val after = s.substring(idx + marker.length).trimStart()
            val obj = if (after.startsWith("{")) extractBalancedObject(after) else null
            val removeLen = if (obj != null) {
                val skippedWs = (s.substring(idx + marker.length).length - after.length)
                marker.length + skippedWs + obj.length
            } else {
                // 无 JSON 对象的残余标记：删到行尾
                val nl = s.indexOf('\n', idx)
                (if (nl < 0) s.length else nl) - idx
            }
            s = (s.substring(0, idx) + s.substring((idx + removeLen).coerceAtMost(s.length))).trim()
        }
    }
    // 剥 Mistral 残留 [TOOL_CALLS]name{...} 行
    s = Regex("""\[TOOL_CALLS\]\s*[A-Za-z_][A-Za-z0-9_.-]*\s*""").replace(s, "").trim()
    if (s.startsWith("{") && decodeToolCall(s) != null) return ""
    return s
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
/**
 * 本地工具提示词采用 Qwen 系原生 `<tools>` 格式（与模型预训练/对齐时的工具提示分布一致），
 * 再附简短的边界约束。工具按名称字典序排列，保证跨轮提示词前缀稳定、不破坏 KV 前缀复用。
 */
fun buildToolPrompt(tools: List<ToolFunctionSchema>, style: ToolProtocolStyle = ToolProtocolStyle.QWEN): String {
    if (tools.isEmpty()) return ""
    val sorted = tools.sortedBy { it.name }
    val schemas = sorted.joinToString("\n") { t -> compactToolSchema(t) }
    val genericBoundary = """
【调用规则】
- 【必须先调用工具、严禁凭记忆猜测】用户问到当前日期/几号/星期几/几点（日期或时间工具在上方列表里时）、需要做精确计算的算式（计算工具在列表里时）、或需要联网获取的最新消息时：必须先调用对应工具，绝不要凭训练记忆直接编造日期、时间或数字。
- 用户明确要求执行动作、查实时信息、获取设备当前状态（时间/日期/电量等）或做精确计算，且上方列表有对应工具时：调用对应工具。
- 纯寒暄、常识问答、概念解释、翻译、写作：不调用工具，直接用文字回答。
- 每次最多输出一个工具调用块；要调用时整条回复只包含这一个块（直接输出工具块不算思考过程），输出完立即停止，不要编造工具结果。
- 工具结果会以用户消息里的结果文本返回给你；收到后基于真实结果用文字回答用户，不要重复调用同一工具。
- 缺少必填参数时先用文字向用户追问。"""
    return when (style) {
        ToolProtocolStyle.QWEN -> """# Tools

You may call one or more functions to assist with the user query.

You are provided with function signatures within <tools></tools> XML tags:
<tools>
$schemas
</tools>

For each function call, return a json object with function name and arguments within <tool_call></tool_call> XML tags:
<tool_call>
{"name": <function-name>, "arguments": <args-json-object>}
</tool_call>
- 工具结果会通过下一条消息里的 <tool_response>...</tool_response> 返回给你。
$genericBoundary"""
        ToolProtocolStyle.LLAMA -> """You have access to the following tools (function signatures as JSON):
$schemas

When you need to call a tool, reply with ONLY a tool call block in this exact format:
<tool_call>{"name": "<function-name>", "arguments": {<parameter values>}}</tool_call>
Call only tools listed above. Reply in plain text once you receive the tool result.
$genericBoundary"""
        ToolProtocolStyle.MISTRAL -> """[AVAILABLE_TOOLS]
$schemas
[/AVAILABLE_TOOLS]

To call a tool, output only:
<tool_call>{"name": "<function-name>", "arguments": {<parameter values>}}</tool_call>
Call at most one tool per message and stop right after the closing tag. When a tool result is provided, answer the user in natural language.
$genericBoundary"""
        ToolProtocolStyle.GENERIC -> """# 可用工具列表（JSON 格式，按名称排序）
<tools>
$schemas
</tools>

需要调用工具时，整条回复只输出下面格式的一段（JSON 也可以直接放在 <tool_call> 标签里）：
<tool_call>{"name": "工具名", "arguments": {"参数名": 参数值}}</tool_call>
工具名必须与上面列表中的 name 完全一致，参数名必须符合 parameters 声明。
$genericBoundary"""
    }
}

/**
 * Qwen 系小模型（如 1.5B）在无思考下更依赖真实多轮样例而非纯规则说明：
 * 给一组固定 4 段工具对话作为前缀样例（内容恒定 → 位置恒定 → 不破坏 KV 前缀复用）。
 */
fun toolFewShotMessages(
    style: ToolProtocolStyle,
    hasCalculator: Boolean,
    hasDateTime: Boolean = false
): List<Pair<String, String>> {
    if (style != ToolProtocolStyle.QWEN) return emptyList()
    val out = mutableListOf<Pair<String, String>>()
    // 优先放与「今天几号」对应的日期时间示例，其次放计算示例；内容固定，位置固定，不破坏 KV 前缀复用。
    if (hasDateTime) {
        out += listOf(
            "user" to "今天多少号",
            "assistant" to "<tool_call>\n{\"name\":\"datetime\",\"arguments\":{}}\n</tool_call>",
            "user" to "<tool_response>\n2026-12-01 10:30 星期二\n</tool_response>",
            "assistant" to "今天是 2026 年 12 月 1 日，星期二。"
        )
    }
    if (hasCalculator) {
        out += listOf(
            "user" to "帮我算一下 128*46",
            "assistant" to "<tool_call>\n{\"name\":\"calculator\",\"arguments\":{\"expression\":\"128*46\"}}\n</tool_call>",
            "user" to "<tool_response>\n5888\n</tool_response>",
            "assistant" to "128×46 等于 5888。"
        )
    }
    return out
}

enum class ToolNudgeKind { TIME, CALC }

/**
 * 确定性兜底：仅在「高确定性该用工具、模型却直接给了文字回答」的极窄场景触发一次 nudge。
 * 绝不覆盖闲聊；用户明确说「不要调用工具」时不触发；对应工具未在可用列表中时不触发。
 */
fun missingToolNudge(userText: String, availableToolIds: Set<String>): ToolNudgeKind? {
    val t = userText.trim()
    if (t.isEmpty() || t.startsWith("[") || t.startsWith("<")) return null
    if (Regex("不要.*工具|别用.*工具|不要查|不用查|直接告诉我").containsMatchIn(t)) return null
    // 时间/日期类：极难靠记忆答对，最容易幻觉（如「今天多少号」答成 2024 年）
    val timeHit = Regex("几号|多少号|星期几|周几|礼拜几|几点了?|现在时间|当前时间|今天.{0,3}日期|现在几点|今天日期").containsMatchIn(t) ||
        Regex("^(今天|现在|当前)?(几号|多少号|时间|日期)$").matches(t)
    if (timeHit && "datetime" in availableToolIds) return ToolNudgeKind.TIME
    // 纯算式：整条就是数学表达式或算式+等号
    val calcCore = t.trimEnd('=', '＝', '?', '？', '。').replace(" ", "")
    if (Regex("^[0-9]+([0-9.\\+\\-*/^%()]*[\\+\\-*/^%()])[0-9.+\\-*/^%()]*$").matches(calcCore) && "calculator" in availableToolIds) {
        return ToolNudgeKind.CALC
    }
    return null
}

fun toolNudgeMessage(kind: ToolNudgeKind, style: ToolProtocolStyle): String {
    val toolName = if (kind == ToolNudgeKind.TIME) "datetime" else "calculator"
    val argsDesc = if (kind == ToolNudgeKind.TIME) "{}" else "{\"expression\":\"算式\"}"
    return if (style == ToolProtocolStyle.QWEN) {
        "[系统工具提醒（非用户新话题）] 你上一条回复没有调用工具、而是凭记忆直接给出了答案，这在时间/计算问题上是错误的。" +
            "请现在重新回答：整条回复只输出一个 <tool_call> 工具块调用 $toolName（例如 arguments 为 $argsDesc），" +
            "格式为 <tool_call>{\"name\":\"$toolName\",\"arguments\":$argsDesc}</tool_call>，不要直接写日期或算式结果文字。"
    } else {
        "[System tool reminder] Your previous answer guessed without calling a tool. Now call the tool `$toolName` " +
            "using the required <tool_call>{\"name\":\"$toolName\",\"arguments\":$argsDesc}</tool_call> format only, then answer after receiving the result."
    }
}

/** 工具结果回填文本（纯文本包装，绝不向非 Qwen 模型塞未特殊编码的 <|...|> 特殊 token 字符串）。 */
fun buildToolResultContent(callName: String, body: String, style: ToolProtocolStyle, roleplay: Boolean = false): String {
    return when (style) {
        ToolProtocolStyle.QWEN -> "<tool_response>\n$body\n</tool_response>"
        ToolProtocolStyle.LLAMA -> "[Tool result for $callName]\n$body\nAnswer the user using this result.\n[End of tool result]"
        else -> "[工具 $callName 的执行结果]\n$body\n请根据以上结果直接回答用户。\n[工具结果结束]"
    }
}

/** 把工具描述压缩成 Qwen 原生 {"type":"function","function":{...}} 结构，保留类型与 required 约束。 */
private fun compactToolSchema(t: ToolFunctionSchema): String {
    val paramsEl = runCatching { markerJson.parseToJsonElement(t.parameters) as? JsonObject }.getOrNull()
    val propsObj = paramsEl?.get("properties") as? JsonObject
    val props = JsonObject((propsObj ?: emptyMap()).mapValues { (_, v) ->
        val o = v as? JsonObject ?: return@mapValues JsonObject(emptyMap())
        buildMap<String, JsonElement> {
            put("type", (o["type"] as? JsonPrimitive) ?: JsonPrimitive("string"))
            val d = (o["description"] as? JsonPrimitive)?.content
                ?.lineSequence()?.firstOrNull()?.trim()?.take(60).orEmpty()
            if (d.isNotBlank()) put("description", JsonPrimitive(d))
            o["enum"]?.let { put("enum", it) }
        }.let { JsonObject(it) }
    })
    val paramsOut = buildMap<String, JsonElement> {
        put("type", JsonPrimitive("object"))
        put("properties", props)
        paramsEl?.get("required")?.let { put("required", it) }
    }
    val desc = t.description.lineSequence().firstOrNull()?.trim()?.take(100).orEmpty()
    val fnObj = JsonObject(
        mapOf<String, JsonElement>(
            "name" to JsonPrimitive(t.name),
            "description" to JsonPrimitive(desc),
            "parameters" to JsonObject(paramsOut)
        )
    )
    return JsonObject(mapOf("type" to JsonPrimitive("function"), "function" to fnObj)).toString()
}

/**
 * 本地的小模型容易把「工具列表」当成必须展示的能力，连「你好」都要调一次工具。
 * 纯寒暄 / 极短闲聊轮次直接不向模型暴露工具协议，从源头杜绝误调用；
 * 一旦用户消息里出现明确动作或实时信息诉求，仍按完整工具集处理。
 */
private val LOCAL_CHATTER_RE = Regex(
    "^(你好|您好|嗨|哈喽|hi|hello|hey|在吗|在不在|谢谢|多谢|感谢|再见|拜拜|晚安|早安|早上好|中午好|下午好|晚上好|" +
        "你是谁|你叫什么|介绍一下自己|哈哈|呵呵|嗯嗯|哦|好呀|好的|可以|没问题|挺好|我也是|真的吗|怎么了|" +
        "最近有啥事|随便聊聊|聊会儿天)[!！?？。.,，\\s~～]*$",
    RegexOption.IGNORE_CASE
)

private val LOCAL_ACTION_SINGLE_CHARS = charArrayOf(
    '查', '搜', '算', '找', '读', '写', '发', '打', '拨', '开', '关', '设', '画'
)

private val LOCAL_ACTION_KEYWORDS = listOf(
    "运行", "执行", "生成", "文件", "邮件", "短信", "电话", "地图", "定位", "天气",
    "时间", "日期", "电量", "设备", "网页", "链接", "截图", "安装", "删除", "保存",
    "搜索", "计算", "帮我", "请帮", "今天", "几号", "星期", "几点", "日期"
)

fun shouldExposeToolsForLocalTurn(lastUserText: String): Boolean {
    val text = lastUserText.trim()
    if (text.isEmpty() || text.length > 40) return true
    if (text.indexOfAny(LOCAL_ACTION_SINGLE_CHARS) >= 0) return true
    if (LOCAL_ACTION_KEYWORDS.any { text.contains(it) }) return true
    return !LOCAL_CHATTER_RE.matches(text)
}

// ---------------- 内部实现 ----------------

private const val CLOUD_THINK_OPEN = "<!--think-->"
private const val CLOUD_THINK_CLOSE = "<!--/think-->"
private const val TOOL_FENCE = "```aibox:tool"

private val TIMELINE_MARKER_REGEX =
    Regex("<!--/?think-->|<!--tool:[A-Za-z0-9+/=]+-->")

private val THINK_CLOSED_REGEX = Regex("<think>[\\s\\S]*?</think>")

private val TOOL_NAME_REGEX =
    Regex("[\"']?(?:name|tool)[\"']?\\s*[:：]\\s*[\"']([A-Za-z_][A-Za-z0-9_./-]*)[\"']")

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

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
private val lenientToolJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    allowTrailingComma = true
}

private fun decodeToolCall(body: String): ToolCall? {
    var text = body.trim()
    if (text.startsWith("```")) {
        text = text.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
        if (text.endsWith("```")) text = text.dropLast(3).trim()
    }
    text = text.replace('＂', '"').trim()
    if (text.startsWith("json") && text.removePrefix("json").trimStart().startsWith("{")) {
        text = text.removePrefix("json").trim()
    }
    if (text.isEmpty()) return null

    // 候选 JSON：整体 → 第一个花括号配平的对象（容忍 </tool_call> 缺失或前后有杂音）
    val candidates = mutableListOf<String>(text)
    extractBalancedObject(text)?.let { objStr -> if (objStr != text) candidates.add(objStr) }

    for (rawCand in candidates) {
        val cand = rawCand.replace(Regex(",\\s*([}\\]])"), "\$1").trim()
        val obj = runCatching { lenientToolJson.parseToJsonElement(cand) as? JsonObject }.getOrNull() ?: continue
        parseToolCallFromObject(obj)?.let { return it }
    }

    // 非严格 JSON 的键值兜底（如单引号 / 未加引号键名）
    val nameMatch = TOOL_NAME_REGEX.find(text) ?: return null
    val name = nameMatch.groupValues[1].trim().ifBlank { return null }
    val args = extractBalancedObjectAfterKey(text, "arguments")
        ?: extractBalancedObjectAfterKey(text, "parameters")
        ?: extractBalancedObjectAfterKey(text, "params")
    val argsObj = args?.let { a ->
        runCatching { lenientToolJson.parseToJsonElement(a) as? JsonObject }.getOrNull()
    }
    return buildToolCall(name, argsObj)
}

private fun parseToolCallFromObject(obj: JsonObject): ToolCall? {
    var name = (obj["name"] ?: obj["tool"])?.let { primitiveText(it) }?.trim()
    var argsEl: JsonElement? = obj["arguments"] ?: obj["parameters"] ?: obj["params"] ?: obj["args"]
    val fnEl = obj["function"]
    if (fnEl is JsonObject) {
        if (name.isNullOrBlank()) name = (fnEl["name"])?.let { primitiveText(it) }?.trim()
        if (argsEl == null) argsEl = fnEl["arguments"] ?: fnEl["parameters"]
    } else if (fnEl != null && name.isNullOrBlank()) {
        name = primitiveText(fnEl)?.trim()
    }
    if (name.isNullOrBlank()) return null

    val argsObj = when (argsEl) {
        is JsonObject -> argsEl
        is JsonPrimitive -> {
            val c = argsEl.content.trim()
            if (c.startsWith("{")) runCatching { lenientToolJson.parseToJsonElement(c) as? JsonObject }.getOrNull() else null
        }
        else -> null
    } ?: run {
        // 扁平参数兜底：{"name":"calculator","expression":"2+3"}（没包 arguments）
        val skip = setOf("name", "tool", "function", "arguments", "parameters", "params", "args")
        val flat = obj.filterKeys { it !in skip }
        if (flat.isEmpty()) null else JsonObject(flat)
    }
    return buildToolCall(name, argsObj)
}

private fun buildToolCall(name: String, argsObj: JsonObject?): ToolCall = ToolCall(
    name = name,
    argumentsJson = argsObj?.toString() ?: "{}",
    arguments = argsObj?.mapValues { (_, v) -> toAny(v) } ?: emptyMap()
)

/** 找到字符串中第一个完整配平的 {...}（忽略字符串字面量内的括号与转义引号）。 */
private fun extractBalancedObject(text: String): String? {
    val start = text.indexOf('{')
    if (start < 0) return null
    var depth = 0
    var inStr = false
    var esc = false
    for (i in start until text.length) {
        val ch = text[i]
        if (inStr) {
            when {
                esc -> esc = false
                ch == '\\' -> esc = true
                ch == '"' -> inStr = false
            }
            continue
        }
        when (ch) {
            '"' -> inStr = true
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return text.substring(start, i + 1)
            }
        }
    }
    return null
}

private fun extractBalancedObjectAfterKey(text: String, key: String): String? {
    val idx = text.indexOf("\"$key\"")
    if (idx < 0) return null
    val colon = text.indexOf(':', idx + key.length + 2)
    if (colon < 0) return null
    val sub = text.substring(colon + 1)
    return extractBalancedObject(sub)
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


/** 消息正文纯文本（用于「选取文字」面板：优先拼 parts 正文，回退 m.content）。 */
fun selectableMessageText(m: com.aibox.data.model.ChatMessage): String {
    val fromParts = m.parts.filter { it.kind == MsgPart.KIND_TEXT && it.text.isNotBlank() }
        .joinToString("\n\n") { it.text.trim() }.trim()
    return fromParts.ifBlank { m.content.trim() }
}
