package com.aibox.domain.cloud

import com.aibox.domain.tool.ToolFunctionSchema
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.aibox.util.outcome.Outcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * OpenAI 兼容协议的流式客户端。
 *
 * 只做三件事：拼请求 JSON、解析 SSE、把 tool_calls 增量拼回完整调用。
 * 工具循环、取消、设备上下文在 [CloudChatService] 里。
 */
class OpenAiCompatibleClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        // 深度思考模型（R1/o 系列）在吐正文前可能长时间只出 reasoning_content，
        // 甚至中间有较长静默。180s 读到超时会把“正在思考”误判为网络中断，
        // 表现为“思考到一半、正文还没出就被截止”。提高到 300s 覆盖绝大多数长思考。
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    @Volatile private var activeCall: Call? = null

    private val kimiToolsLock = Any()
    private val kimiFormulaToolsCache = mutableMapOf<String, Pair<Long, List<JsonObject>>>()

    /** 取消当前请求（用户点「停止」或切换模型时）。 */
    fun cancel() {
        runCatching { activeCall?.cancel() }
        activeCall = null
    }

    /**
     * 发一轮流式请求。
     *
     * @param onToken 每个增量文本回调
     * @return 本轮汇总（正文 + 工具调用 + finish_reason）
     */
    suspend fun chat(
        config: CloudConfig,
        messages: List<CloudMsg>,
        tools: List<ToolFunctionSchema>,
        onToken: (String) -> Unit,
        reasoningEffort: String? = null,
        nativeWebKind: NativeWebKind? = null
    ): Result<CloudTurn> = withContext(Dispatchers.IO) {
        var includeUsage = true
        var rateLimitRetried = false
        var streamResetRetried = false
        // 记录这一轮是否已经吐过内容：只有「一个字都还没出」时才自动重试，
        // 否则重试会让同一段话在界面里出现两遍。
        var emitted = false
        val countingOnToken: (String) -> Unit = { emitted = true; onToken(it) }
        var finalResult: Result<CloudTurn>
        while (true) {
            emitted = false
            val res = doChat(config, messages, tools, countingOnToken, reasoningEffort, includeUsage, nativeWebKind)
            finalResult = res
            val err = res.exceptionOrNull()
            if (err != null && includeUsage && err is CloudRequestException && err.failure.httpCode == 400) {
                val raw = "${err.failure.providerMessage} ${err.failure.rawDetail}".lowercase()
                if ("stream_options" in raw || "include_usage" in raw || "include usage" in raw) {
                    LogSystem.warn(TAG, "provider rejected stream_options.include_usage, retry without it")
                    includeUsage = false
                    continue
                }
            }
            // HTTP/2 流被重置（RST_STREAM，多为网络切换 / 代理断流 / 服务端掐断）：
            // 只要还没吐出任何内容，自动重试一次，用户就不必看到一张「请求异常中断」的报错卡。
            if (err != null && !streamResetRetried && !emitted && err is CloudRequestException &&
                err.failure.kind == com.aibox.data.model.FailureInfo.Kind.STREAM_INTERRUPTED
            ) {
                streamResetRetried = true
                LogSystem.warn(TAG, "stream interrupted before any token (${err.failure.providerMessage}), retry once")
                continue
            }
            if (err != null && !rateLimitRetried && err is CloudRequestException && err.failure.httpCode == 429) {
                // 429 最多退避重试一次：挂起非阻塞、受协程取消约束，防止无限重试卡死界面。
                rateLimitRetried = true
                val rawRetry = err.failure.retryAfterSec
                val waitSec = (if (rawRetry > 0) rawRetry else 2L).coerceIn(1L, 5L)
                LogSystem.warn(TAG, "HTTP 429 rate limited, backoff ${waitSec}s once")
                kotlinx.coroutines.delay(waitSec * 1000L)
                continue
            }
            break
        }
        finalResult
    }

    private suspend fun doChat(
        config: CloudConfig,
        messages: List<CloudMsg>,
        tools: List<ToolFunctionSchema>,
        onToken: (String) -> Unit,
        reasoningEffort: String?,
        includeUsage: Boolean,
        nativeWebKind: NativeWebKind? = null
    ): Result<CloudTurn> = withContext(Dispatchers.IO) {
        var currentCall: Call? = null
        runCatching {
            val url = config.baseUrl.trimEnd('/') + "/chat/completions"
            val kimiFormulaTools: List<JsonObject> = if (nativeWebKind == NativeWebKind.KIMI_FORMULA) {
                fetchKimiFormulaTools(config)
            } else emptyList()
            val internLmOfficial = isInternLmOfficial(config)
            // 书生·浦语官方 ChatAPI 明确「使用 tools 功能时不支持流式」：有本地工具时强制非流式
            val internLmNonStream = internLmOfficial && tools.isNotEmpty()
            val body = buildJsonObject {
                put("model", config.model)
                put("stream", !internLmNonStream)
                // 官方 ChatAPI 参数白名单不含 stream_options（传 include_usage 会 400）
                if (includeUsage && !internLmOfficial) {
                    putJsonObject("stream_options") { put("include_usage", true) }
                }
                // Kimi K3 / K2.x 官方模型固定 temperature（K3=1.0，k2.6=1.0/0.6），显式传非固定值会 400：官方要求「请勿显式传入」
                if (!isMoonshotModel(config) && nativeWebKind != NativeWebKind.DEEPSEEK) put("temperature", config.temperature.toDouble())
                when (nativeWebKind) {
                    NativeWebKind.DASHSCOPE, NativeWebKind.GENERIC_ENABLE_SEARCH -> put("enable_search", true)
                    NativeWebKind.OPENAI_WEB_OPTIONS -> putJsonObject("web_search_options") {
                        put("search_context_size", "medium")
                    }
                    NativeWebKind.OPENROUTER_PLUGIN -> putJsonArray("plugins") {
                        addJsonObject { put("id", "web") }
                    }
                    else -> Unit
                }
                // 推理模型 / 开启思考的模型：思考链本身消耗大量输出 token，若沿用默认 2048
                // 常在“只思考、还没回答”阶段就撞上 max_tokens（finish_reason=length），正文没机会产出。
                // 判定条件不能再只看模型名——deepseek-chat 等模型开启 thinking 后同样会先长思考，
                // 因此“思考开着”本身就要求抬高上限。非思考场景沿用用户配置。
                //
                // 2026-11-27 修正：原先固定下限 8192（8K）太低——思考档 high 映射到 DeepSeek
                // reasoning_effort=max，思考链轻松几万字，8K 在“只思考还没回答”阶段就撞顶。
                // 按 DeepSeek 当前官方默认分级：思考 64K、max 档 128K；用户显式设置的值优先，
                // 仅当其低于档位下限时抬到下限，最终不超过 API 硬上限 384K（393216）。
                val effort = reasoningEffort?.lowercase()
                val thinkingOn = effort != null && effort != "off"
                val isMaxEffort = effort == "max" || effort == "high"
                val floor = when {
                    isMaxEffort -> REASONING_MAX_TOKENS_MAX      // 128K
                    thinkingOn || isReasoningModel(config.model) -> REASONING_MAX_TOKENS // 64K
                    else -> 0
                }
                val effectiveMaxTokens = if (floor > 0) maxOf(config.maxTokens, floor) else config.maxTokens
                // 单供应商输出上限保护：Agnes 与 Step 系列官方 max_tokens 上限为 64K，防思考档位抬到 128K 导致 400
                val mLower = config.model.lowercase()
                val modelCap = if (mLower.contains("agnes") || mLower.startsWith("step-")) 65536 else API_MAX_TOKENS
                if (effectiveMaxTokens > 0) put("max_tokens", effectiveMaxTokens.coerceAtMost(modelCap))
                reasoningEffort?.lowercase()?.let { applyThinkingParams(config.model, it, internLmOfficial) }
                putJsonArray("messages") {
                    messages.forEach { m -> add(msgToJson(m)) }
                }
                val nativeExtraTools: List<JsonObject> = when (nativeWebKind) {
                    NativeWebKind.ZHIPU -> listOf(buildJsonObject {
                        put("type", "web_search")
                        putJsonObject("web_search") { put("enable", true) }
                    })
                    NativeWebKind.KIMI_LEGACY -> listOf(buildJsonObject {
                        put("type", "builtin_function")
                        putJsonObject("function") { put("name", "\$web_search") }
                    })
                    else -> emptyList()
                }
                // DeepSeek 官方原生工具（deepseek_web_search / deepseek_read_url）禁止与自定义 function 工具混用（400）。
                val isDeepSeekNative = nativeWebKind == NativeWebKind.DEEPSEEK
                val localToolsToSend = if (isDeepSeekNative) emptyList() else tools
                val dsNativeTools: List<JsonObject> = if (!isDeepSeekNative) emptyList() else {
                    if (config.builtinWebSearch) {
                        listOf(
                            buildJsonObject { put("type", "deepseek_web_search") },
                            buildJsonObject { put("type", "deepseek_read_url") }
                        )
                    } else {
                        // 仅阅读链接模式：只声明 deepseek_read_url（官方明确写法）
                        listOf(buildJsonObject { put("type", "deepseek_read_url") })
                    }
                }
                if (localToolsToSend.isNotEmpty() || kimiFormulaTools.isNotEmpty() || nativeExtraTools.isNotEmpty() || dsNativeTools.isNotEmpty()) {
                    putJsonArray("tools") {
                        localToolsToSend.forEach { t ->
                            addJsonObject {
                                put("type", "function")
                                putJsonObject("function") {
                                    put("name", t.name)
                                    put("description", t.description)
                                    // 参数 schema 本身就是 JSON 字符串，这里必须作为对象嵌入
                                    put("parameters", Json.parseToJsonElement(t.parameters))
                                }
                            }
                        }
                        kimiFormulaTools.forEach { add(it) }
                        nativeExtraTools.forEach { add(it) }
                        dsNativeTools.forEach { add(it) }
                    }
                    // DeepSeek 规定 tool_choice 不能强制指定原生联网工具；省略 tool_choice 走官方默认 auto
                    if (!isDeepSeekNative) put("tool_choice", "auto")
                }
            }

            val reqBuilder = Request.Builder()
                .url(url)
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .header("Accept", if (internLmNonStream) "application/json" else "text/event-stream")
            if (config.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${config.apiKey}")
            }
            val call = client.newCall(reqBuilder.build())
            currentCall = call
            activeCall = call

            LogSystem.info(TAG, "cloud request: url=$url model=${config.model} msgs=${messages.size} tools=${tools.size}")
            val response = call.execute()
            // 提到 try 外，finally 也要用它来兜底闭合未闭合的思考块。
            var reasoningOpen = false
            try {
                if (!response.isSuccessful) {
                    // 取完整 body 交给解析器提取 error.message，避免截断 JSON 后解析失败
                    val err = response.body?.string().orEmpty()
                    LogSystem.error(TAG, "cloud http ${response.code}: ${err.take(500)}")
                    throw CloudRequestException(
                        CloudErrorParser.fromHttpError(response.code, err, response.headers, url, config.model, config.apiKey)
                    )
                }
                if (internLmNonStream) {
                    try {
                        response.use { resp ->
                            val raw = resp.body?.string().orEmpty()
                            if (raw.isBlank()) throw CloudRequestException(
                                CloudErrorParser.fromThrowable(java.io.IOException("Empty response body"), url, config.model, config.apiKey)
                            )
                            val root = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                                ?: throw CloudRequestException(
                                    CloudErrorParser.fromThrowable(java.io.IOException("非流式响应不是合法 JSON：${raw.take(160)}"), url, config.model, config.apiKey)
                                )
                            val errEl = root["error"]
                            if (errEl != null && (errEl !is JsonObject || errEl.isNotEmpty())) {
                                LogSystem.error(TAG, "internlm non-stream error: ${errEl.toString().take(400)}")
                                throw CloudRequestException(
                                    CloudErrorParser.fromStreamError(root, url, config.model, config.apiKey, response.code)
                                )
                            }
                            val promptTokens = (((root["usage"] as? JsonObject)?.get("prompt_tokens") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0).coerceAtLeast(0)
                            val choice = (root["choices"] as? kotlinx.serialization.json.JsonArray)?.firstOrNull() as? JsonObject
                                ?: throw CloudRequestException(
                                    CloudErrorParser.fromThrowable(java.io.IOException("非流式响应缺少 choices：${raw.take(160)}"), url, config.model, config.apiKey)
                                )
                            val finishReason = (choice["finish_reason"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: "stop"
                            val msg = choice["message"] as? JsonObject
                            val reasoningText = (msg?.get("reasoning_content") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                                ?: (msg?.get("reasoning") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                            val textContent = when (val c = msg?.get("content")) {
                                is kotlinx.serialization.json.JsonPrimitive -> c.contentOrNull.orEmpty()
                                is kotlinx.serialization.json.JsonArray -> c.mapNotNull {
                                    ((it as? JsonObject)?.get("text") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                                }.joinToString("")
                                else -> ""
                            }
                            // 思考与正文成对闭合后立即回调，避免污染后续时间线解析
                            if (!reasoningText.isNullOrEmpty()) {
                                onToken("<!--think-->")
                                onToken(reasoningText)
                                onToken("<!--/think-->\n\n")
                            }
                            if (textContent.isNotEmpty()) onToken(textContent)
                            val calls = mutableListOf<CloudToolCall>()
                            (msg?.get("tool_calls") as? kotlinx.serialization.json.JsonArray)?.forEachIndexed { idx, el ->
                                val tc = el as? JsonObject ?: return@forEachIndexed
                                val fn = tc["function"] as? JsonObject
                                val name = (fn?.get("name") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()
                                if (name.isNotBlank()) {
                                    val id = (tc["id"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty().ifBlank { "call_${name}_$idx" }
                                    val args = fn?.get("arguments")?.let { a ->
                                        if (a is JsonObject || a is kotlinx.serialization.json.JsonArray) a.toString()
                                        else (a as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()
                                    }.orEmpty()
                                    val type = (tc["type"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.ifBlank { null } ?: "function"
                                    calls.add(CloudToolCall(id, name, args, type))
                                }
                            }
                            LogSystem.info(
                                TAG,
                                "internlm non-stream done: content=${textContent.length} chars, toolCalls=${calls.map { it.name }}, finish=$finishReason"
                            )
                            return@runCatching CloudTurn(
                                content = textContent,
                                toolCalls = calls,
                                finishReason = finishReason,
                                promptTokens = promptTokens
                            )
                        }
                    } finally {
                        activeCall = null
                    }
                }

                val source = response.body?.source() ?: throw CloudRequestException(
                    CloudErrorParser.fromThrowable(java.io.IOException("Empty response body"), url, config.model, config.apiKey)
                )

                val content = StringBuilder()
                val reasoning = StringBuilder()
                val toolCalls = linkedMapOf<Int, ToolCallAccumulator>()
                var finishReason = "stop"
                var promptTokens = 0
                val dsCards = mutableListOf<NativeToolCard>()
                var dsServerToolCallsRaw: String? = null

                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload.isEmpty()) continue
                    if (payload == "[DONE]") break

                    val root = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: continue
                    // 部分 provider 会把错误塞在 data 里（对象或字符串错误码形态）
                    val errEl = root["error"]
                    if (errEl != null && (errEl !is kotlinx.serialization.json.JsonObject || errEl.isNotEmpty())) {
                        LogSystem.error(TAG, "cloud stream error: ${errEl.toString().take(500)}")
                        throw CloudRequestException(
                            CloudErrorParser.fromStreamError(errEl, url, config.model, config.apiKey)
                        )
                    }
                    // usage 常放在最后一个 choices=[] 的统计包中，必须先解析再判断 choices
                    val usageObj = root["usage"]?.let { it as? kotlinx.serialization.json.JsonObject }
                    if (usageObj != null) {
                        usageObj["prompt_tokens"]?.let { p ->
                            runCatching { p.jsonPrimitive.contentOrNull?.toIntOrNull() }.getOrNull()
                        }?.let { if (it > 0) promptTokens = it }
                    }
                    val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: continue
                    choice["finish_reason"]?.jsonPrimitive?.contentOrNull?.let { finishReason = it }

                    val delta = choice["delta"]?.jsonObject ?: continue
                    // 思考内容：DeepSeek / vLLM / Ollama 等用 reasoning_content，部分网关用 reasoning
                    val reasoningDelta = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull
                        ?: delta["reasoning"]?.jsonPrimitive?.contentOrNull
                    if (!reasoningDelta.isNullOrEmpty()) {
                        if (!reasoningOpen) {
                            reasoningOpen = true
                            onToken("<!--think-->")
                        }
                        reasoning.append(reasoningDelta)
                        onToken(reasoningDelta)
                    }
                    delta["content"]?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotEmpty() }
                        ?.let {
                            if (reasoningOpen) {
                                reasoningOpen = false
                                onToken("<!--/think-->\n\n")
                            }
                            content.append(it)
                            onToken(it)
                        }

                    delta["tool_calls"]?.jsonArray?.forEach { el ->
                        val tc = el.jsonObject
                        val index = tc["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                        val acc = toolCalls.getOrPut(index) { ToolCallAccumulator() }
                        tc["type"]?.jsonPrimitive?.contentOrNull?.let { acc.type = it }
                        tc["id"]?.jsonPrimitive?.contentOrNull?.let { acc.id = it }
                        val fn = tc["function"]?.jsonObject
                        fn?.get("name")?.jsonPrimitive?.contentOrNull?.let { acc.name = it }
                        fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { acc.args.append(it) }
                    }
                    // DeepSeek 原生服务端工具：完整 server_tool_calls 只在最后一个带 finish_reason 的 chunk 的 delta 里发一次。
                    // 注意它在 delta 内，与 delta.tool_calls 互不干扰，客户端不执行这些工具。
                    delta["server_tool_calls"]?.let { rawStc ->
                        if (rawStc is kotlinx.serialization.json.JsonArray) {
                            dsServerToolCallsRaw = rawStc.toString()
                            dsCards.clear()
                            dsCards.addAll(parseDeepSeekServerToolCalls(rawStc))
                        }
                    }
                }

                if (reasoningOpen) {
                    reasoningOpen = false
                    onToken("<!--/think-->")
                }

                val calls = toolCalls.toSortedMap().values
                    .filter { it.name.isNotBlank() }
                    .map { CloudToolCall(it.id.ifBlank { "call_${it.name}" }, it.name, it.args.toString(), it.type) }

                LogSystem.info(
                    TAG,
                    "cloud turn done: content=${content.length} chars, toolCalls=${calls.map { it.name }}, finish=$finishReason"
                )
                CloudTurn(
                    content = content.toString(),
                    toolCalls = calls,
                    finishReason = finishReason,
                    promptTokens = promptTokens,
                    nativeToolCards = dsCards.toList(),
                    serverToolCallsJson = dsServerToolCallsRaw
                )
            } finally {
                // 异常/取消路径也会走到这里：若思考块还开着，先补一个闭合标记。
                // 否则 ChatViewModel 的 parseTimeline 会把 <!--think--> 之后的所有正文
                // 整段吞进「思维过程」，表现为「中途回答被吞 / 回答结束就没了」。
                // 正常结束上面已置 reasoningOpen=false，这里不会重复推。
                if (reasoningOpen) {
                    reasoningOpen = false
                    runCatching { onToken("<!--/think-->") }
                }
                runCatching { response.close() }
                activeCall = null
            }
        }.recoverCatching { t ->
            val msg = t.message.orEmpty()
            if (t is kotlinx.coroutines.CancellationException) throw t
            if (currentCall?.isCanceled() == true || msg.contains("Canceled", ignoreCase = true)) {
                LogSystem.info(TAG, "cloud request cancelled by user")
                throw kotlinx.coroutines.CancellationException("user_cancelled")
            }
            if (t is CloudRequestException) {
                LogSystem.error(TAG, "cloud request failed: ${t.failure.headline()}")
                throw t
            }
            LogSystem.error(TAG, "cloud request failed: $msg", t)
            throw CloudRequestException(
                CloudErrorParser.fromThrowable(t, config.baseUrl.trimEnd('/') + "/chat/completions", config.model, config.apiKey),
                t
            )
        }
    }

    /**
     * 发一次【非流式】短请求，只取正文文本。
     *
     * 用于「AI 自动生成会话标题」这类辅助任务：stream=false、不带 tools、
     * max_tokens 很小，返回快、花费低。失败统一走 Result.failure，调用方降级即可。
     * 与 [chat] 共用连接/鉴权/URL 拼接，但不碰 activeCall（避免打断正在进行的对话流）。
     *
     * @param maxTokens 输出上限，标题建议 24~40。
     */
    suspend fun chatOnce(
        config: CloudConfig,
        messages: List<CloudMsg>,
        maxTokens: Int = 32
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url = config.baseUrl.trimEnd('/') + "/chat/completions"
            val body = buildJsonObject {
                put("model", config.model)
                put("stream", false)
                if (!isMoonshotModel(config)) put("temperature", 0.3)
                put("max_tokens", maxTokens.coerceIn(8, 128))
                putJsonArray("messages") {
                    messages.forEach { m -> add(msgToJson(m)) }
                }
            }
            val reqBuilder = Request.Builder()
                .url(url)
                .post(body.toString().toRequestBody(JSON_MEDIA))
            if (config.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${config.apiKey}")
            }
            // 标题生成不用 Accept: text/event-stream，走普通 JSON 响应
            val response = client.newCall(reqBuilder.build()).execute()
            try {
                if (!response.isSuccessful) {
                    val err = response.body?.string().orEmpty()
                    throw CloudRequestException(
                        CloudErrorParser.fromHttpError(response.code, err, response.headers, url, config.model, config.apiKey)
                    )
                }
                val text = response.body?.string().orEmpty()
                val root = Json.parseToJsonElement(text).jsonObject
                // 部分 provider 把错误包在 200 响应里
                val errEl = root["error"]
                if (errEl != null && (errEl !is kotlinx.serialization.json.JsonObject || errEl.isNotEmpty())) {
                    throw CloudRequestException(
                        CloudErrorParser.fromStreamError(errEl, url, config.model, config.apiKey)
                    )
                }
                val content = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject
                    ?.get("content")?.jsonPrimitive?.contentOrNull
                    .orEmpty()
                // 推理模型可能把标题写进 reasoning_content，content 为空时兜底取它
                val finalText = content.ifBlank {
                    root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("message")?.jsonObject
                        ?.get("reasoning_content")?.jsonPrimitive?.contentOrNull
                        .orEmpty()
                }
                finalText.trim()
            } finally {
                runCatching { response.close() }
            }
        }.onFailure {
            LogSystem.warn(TAG, "chatOnce failed: ${it.message}")
        }
    }

    private fun msgToJson(m: CloudMsg) = buildJsonObject {
        put("role", m.role)
        if (m.images.isEmpty()) {
            put("content", m.content)
        } else {
            // 多模态：content 为 parts 数组，文本 + 图片 data URL
            putJsonArray("content") {
                if (m.content.isNotBlank()) {
                    addJsonObject {
                        put("type", "text")
                        put("text", m.content)
                    }
                }
                m.images.forEach { dataUrl ->
                    addJsonObject {
                        put("type", "image_url")
                        putJsonObject("image_url") { put("url", dataUrl) }
                    }
                }
            }
        }
        if (m.toolCallId != null) put("tool_call_id", m.toolCallId)
        if (m.toolCalls.isNotEmpty()) {
            putJsonArray("tool_calls") {
                m.toolCalls.forEach { c ->
                    addJsonObject {
                        put("id", c.id)
                        put("type", c.type.ifBlank { "function" })
                        putJsonObject("function") {
                            put("name", c.name)
                            put("arguments", c.argumentsJson)
                        }
                    }
                }
            }
        }
        if (!m.serverToolCallsJson.isNullOrBlank()) {
            runCatching { put("server_tool_calls", Json.parseToJsonElement(m.serverToolCallsJson)) }
        }
    }

    /** 把 DeepSeek 最后 chunk 下发的 server_tool_calls 解析为时间线展示卡片（提取搜索词、URL、来源列表）。 */
    private fun parseDeepSeekServerToolCalls(arr: kotlinx.serialization.json.JsonArray): List<NativeToolCard> {
        val out = mutableListOf<NativeToolCard>()
        val str: (kotlinx.serialization.json.JsonElement?) -> String =
            { it?.let { e -> runCatching { e.jsonPrimitive.contentOrNull }.getOrNull().orEmpty() } ?: "" }
        arr.forEach { stepEl ->
            val stepObj = stepEl as? JsonObject ?: return@forEach
            val callsArr = stepObj["calls"] as? kotlinx.serialization.json.JsonArray ?: return@forEach
            callsArr.forEach { callEl ->
                val c = callEl as? JsonObject ?: return@forEach
                val kind = str(c["kind"])
                val type = str(c["type"])
                val status = str(c["status"])
                val ok = status != "failed"
                val action = c["action"] as? JsonObject
                val queries = (action?.get("queries") as? kotlinx.serialization.json.JsonArray)
                    ?.mapNotNull { str(it).ifBlank { null } } ?: emptyList()
                val actionUrl = str(action?.get("url"))
                val pageObj = c["page"] as? JsonObject
                val pageTitle = str(pageObj?.get("title"))
                val pageUrl = str(pageObj?.get("url"))
                val links = LinkedHashMap<String, String>()
                (c["sources"] as? kotlinx.serialization.json.JsonArray)?.forEach { sEl ->
                    val s = sEl as? JsonObject ?: return@forEach
                    val u = str(s["url"])
                    if (u.isNotBlank()) links.putIfAbsent(u, str(s["title"]).ifBlank { u })
                }
                if (pageUrl.isNotBlank()) links.putIfAbsent(pageUrl, pageTitle.ifBlank { pageUrl })
                val title = when {
                    kind == "read_link" || type == "deepseek_read_url" -> "DeepSeek 阅读链接"
                    kind.contains("image_search") -> "DeepSeek 图片搜索"
                    kind == "deep_search" -> "DeepSeek 深度思考搜索"
                    else -> "DeepSeek 联网搜索"
                }
                val preview = when {
                    queries.isNotEmpty() -> queries.joinToString(" | ")
                    actionUrl.isNotBlank() -> actionUrl
                    pageUrl.isNotBlank() -> pageUrl
                    else -> kind
                }
                val output = when {
                    !ok -> "服务端执行未成功（status=${status.ifBlank { "unknown" }}）"
                    kind == "read_link" || type == "deepseek_read_url" -> "已读取网页：${pageTitle.ifBlank { pageUrl }}（网页正文由 DeepSeek 服务端加密还原并纳入本轮上下文）"
                    else -> "服务端返回 ${links.size} 条来源记录" + if (links.isNotEmpty()) "，示例：${links.values.take(3).joinToString("；")}" else ""
                }
                out.add(NativeToolCard(title, preview.take(200), ok, output, links.entries.take(10).map { (u, t) -> t to u }))
            }
        }
        return out
    }

    /**
     * 按供应商下发思考开关（不同家的字段完全不同）：
     * - DeepSeek：`thinking.type` 开关 + `reasoning_effort`（只认 low/high/max）
     * - 通义千问 / DashScope：`enable_thinking`
     * - OpenAI o 系列 / gpt-5：`reasoning_effort`
     * 其他模型不下发，避免第三方网关因未知字段报 400；此时只剩 system 提示词兜底。
     */
    private fun JsonObjectBuilder.applyThinkingParams(model: String, level: String, internLmOfficial: Boolean = false) {
        val m = model.lowercase()
        val on = level != "off"
        if (internLmOfficial) {
            // 官方 ChatAPI 用布尔 thinking_mode，且仅以下型号明确生效；intern-latest 等不盲目下发
            if (m.startsWith("intern-s2-preview") || m.startsWith("intern-s1")) {
                put("thinking_mode", on)
                LogSystem.info(TAG, "thinking(internlm): level=$level thinking_mode=$on")
            } else {
                LogSystem.info(TAG, "thinking(internlm): model=$model 不在 thinking_mode 官方生效名单，仅提示词兜底")
            }
            return
        }
        when {
            m.startsWith("kimi-") || m.startsWith("moonshot-") -> {
                when {
                    m.contains("k2.6") || m.contains("k2-6") || m.contains("k2.7") || m.contains("k2-7") -> {
                        // k2.6 / k2.7 不支持 reasoning_effort，也不发 thinking，避免 400
                    }
                    m.contains("k3.2") || m.contains("k3-2") -> {
                        put("reasoning_effort", when (level) {
                            "off", "low" -> "low"
                            "medium" -> "medium"
                            "high" -> "high"
                            else -> "max"
                        })
                    }
                    m.contains("k3") -> {
                        put("reasoning_effort", when (level) {
                            "off", "low" -> "low"
                            "medium", "high" -> "high"
                            else -> "max"
                        })
                    }
                }
                LogSystem.info(TAG, "thinking(kimi): level=$level model=$model")
            }
            m.contains("agnes") -> {
                putJsonObject("chat_template_kwargs") { put("enable_thinking", on) }
                LogSystem.info(TAG, "thinking(agnes): level=$level enable_thinking=$on")
            }
            m.startsWith("step-") || m.startsWith("step_") -> {
                if (on) {
                    put("reasoning_effort", when (level) {
                        "low" -> "low"
                        "medium" -> "medium"
                        else -> "high" // high / max 均映射到官方 high（阶跃只认 low/medium/high）
                    })
                }
                LogSystem.info(TAG, "thinking(stepfun): level=$level enabled=$on")
            }
            m.contains("deepseek") -> {
                putJsonObject("thinking") { put("type", if (on) "enabled" else "disabled") }
                if (on) {
                    // DeepSeek 官方映射：medium → high；high 档给到 max 才有明显差别
                    put("reasoning_effort", when (level) {
                        "low" -> "low"
                        "high" -> "max"
                        else -> "high"
                    })
                }
                LogSystem.info(TAG, "thinking(deepseek): level=$level enabled=$on")
            }
            m.contains("qwen") || m.contains("qvq") || m.contains("qwq") -> {
                put("enable_thinking", on)
                // Qwen3 系列支持 thinking_budget 控制思考深度；低/中/高映射到递增预算。
                // 仅对含 qwen3 的模型下发，避免老模型因未知字段报 400。
                if (on && (m.contains("qwen3") || m.contains("qwq"))) {
                    put("thinking_budget", when (level) {
                        "low" -> 1024
                        "high" -> 8192
                        else -> 4096 // medium
                    })
                }
                LogSystem.info(TAG, "thinking(qwen): level=$level enabled=$on")
            }
            m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4") ||
                m.contains("gpt-5") -> {
                put("reasoning_effort", if (on) level else "minimal")
                LogSystem.info(TAG, "thinking(openai): level=$level enabled=$on")
            }
            else -> LogSystem.info(TAG, "thinking: model=$model 无已知开关，仅用提示词")
        }
    }

    /**
     * 是否为“会先输出长思考链再回答”的推理模型。
     * 这类模型必须放宽 max_tokens，否则思考阶段就把额度用尽，正文出不来。
     */
    private fun isReasoningModel(model: String): Boolean {
        val m = model.lowercase()
        return m.contains("reasoner") || m.contains("r1") ||
            m.contains("qwq") || m.contains("qvq") ||
            m.contains("thinking") || m.contains("-think") ||
            m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4") ||
            m.contains("gpt-5")
    }

    /** 书生·浦语官方 ChatAPI 平台（与第三方聚合平台托管的同名模型区分，避免误改第三方流式行为）。 */
    private fun isInternLmOfficial(config: CloudConfig): Boolean =
        config.baseUrl.contains("intern-ai.org.cn", ignoreCase = true)

    private fun isMoonshotModel(config: CloudConfig): Boolean {
        val m = config.model.lowercase()
        val b = config.baseUrl.lowercase()
        return m.startsWith("kimi-") || m.startsWith("moonshot-") || b.contains("api.moonshot.")
    }

    /** 拉取 Kimi Formula 官方联网工具的声明（缓存 30 分钟；失败抛 CloudRequestException 走具体报错）。 */
    private suspend fun fetchKimiFormulaTools(config: CloudConfig): List<JsonObject> = withContext(Dispatchers.IO) {
        val base = config.baseUrl.trimEnd('/')
        val cacheKey = "$base|${config.apiKey.hashCode()}"
        synchronized(kimiToolsLock) {
            kimiFormulaToolsCache[cacheKey]?.let { (ts, list) ->
                if (System.currentTimeMillis() - ts < 30 * 60_000L) return@withContext list
            }
        }
        val reqUrl = "$base/formulas/moonshot/web-search:latest/tools"
        val reqBuilder = Request.Builder().url(reqUrl).get()
        if (config.apiKey.isNotBlank()) reqBuilder.header("Authorization", "Bearer ${config.apiKey}")
        client.newCall(reqBuilder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw CloudRequestException(CloudErrorParser.fromHttpError(resp.code, body, resp.headers, reqUrl, config.model, config.apiKey))
            }
            val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrElse {
                throw CloudRequestException(CloudErrorParser.fromThrowable(java.io.IOException("Formula tools 响应非 JSON"), reqUrl, config.model, config.apiKey))
            }
            val arr = root["tools"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: emptyList()
            val list = arr.mapNotNull { it as? JsonObject }
            if (list.isEmpty()) {
                throw CloudRequestException(CloudErrorParser.fromThrowable(java.io.IOException("Formula tools 未返回 web_search 声明：${body.take(200)}"), reqUrl, config.model, config.apiKey))
            }
            synchronized(kimiToolsLock) { kimiFormulaToolsCache[cacheKey] = System.currentTimeMillis() to list }
            list
        }
    }

    /**
     * 执行一次 Kimi Formula fiber（POST /formulas/moonshot/web-search:latest/fibers）。
     * argumentsJson 原样字符串透传，绝不解析后重排。
     */
    suspend fun runKimiFormulaFiber(config: CloudConfig, call: CloudToolCall): Outcome<String> = withContext(Dispatchers.IO) {
        try {
            val base = config.baseUrl.trimEnd('/')
            val url = "$base/formulas/moonshot/web-search:latest/fibers"
            val body = buildJsonObject {
                put("name", call.name)
                put("arguments", call.argumentsJson)
            }
            val rb = Request.Builder().url(url).post(body.toString().toRequestBody(JSON_MEDIA))
            if (config.apiKey.isNotBlank()) rb.header("Authorization", "Bearer ${config.apiKey}")
            client.newCall(rb.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val f = CloudErrorParser.fromHttpError(resp.code, raw, resp.headers, url, config.model, config.apiKey)
                    return@withContext Outcome.failure(f.diagnosticText(), CloudRequestException(f))
                }
                val root = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                    ?: return@withContext Outcome.failure("Kimi Formula fiber 返回非 JSON：${raw.take(200)}")
                val status = root["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val ctx = root["context"] as? kotlinx.serialization.json.JsonObject
                val output = ctx?.get("output")?.let { el ->
                    (el as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: el.toString()
                }.orEmpty().ifBlank {
                    ctx?.get("encrypted_output")?.let { el ->
                        (el as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: el.toString()
                    }.orEmpty()
                }
                if (status.isNotBlank() && status != "succeeded" && output.isBlank()) {
                    return@withContext Outcome.failure("Kimi 官方联网执行未成功（status=$status）：${raw.take(400)}")
                }
                if (output.isBlank()) return@withContext Outcome.failure("Kimi Formula fiber 未返回 context.output 或 encrypted_output：${raw.take(300)}")
                Outcome.success(output)
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (t: Throwable) {
            val f = if (t is CloudRequestException) t.failure
            else CloudErrorParser.fromThrowable(t, config.baseUrl.trimEnd('/'), config.model, config.apiKey)
            Outcome.failure(f.diagnosticText(), t)
        }
    }

    private class ToolCallAccumulator {
        var id: String = ""
        var name: String = ""
        var type: String = "function"
        val args = StringBuilder()
    }

    private companion object {
        const val TAG = "aibox.cloud"
        /** 思考/推理场景的最低输出额度：对齐 DeepSeek 官方思考模式默认 64K。 */
        const val REASONING_MAX_TOKENS = 65536
        /** reasoning_effort=max/high（思考档“高”）的最低额度：对齐官方 128K。 */
        const val REASONING_MAX_TOKENS_MAX = 131072
        /** API 硬上限：DeepSeek 当前 max_tokens 可设上限 384K = 393216。 */
        const val API_MAX_TOKENS = 393216
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
