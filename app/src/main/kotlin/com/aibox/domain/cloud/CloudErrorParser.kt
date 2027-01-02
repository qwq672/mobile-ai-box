package com.aibox.domain.cloud

import com.aibox.data.model.FailureInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLHandshakeException

/** 携带结构化 [FailureInfo] 的云端请求异常。 */
class CloudRequestException(
    val failure: FailureInfo,
    cause: Throwable? = null
) : RuntimeException(failure.providerMessage.ifBlank { failure.title }, cause)

/**
 * 把 HTTP 状态码 / 响应体 / 底层异常统一翻译成用户看得懂的 [FailureInfo]。
 *
 * 原则：不吞供应商原话（提取 error.message），也不把整坨 JSON 直接糊在用户脸上；
 * 所有对外展示的文本与 rawDetail 均做 API Key 脱敏。
 */
object CloudErrorParser {

    private val json = Json { ignoreUnknownKeys = true }

    fun fromHttpError(
        httpCode: Int,
        body: String,
        headers: okhttp3.Headers?,
        baseUrl: String,
        model: String,
        apiKey: String = ""
    ): FailureInfo {
        val root = runCatching { body.takeIf { it.isNotBlank() }?.let { json.parseToJsonElement(it) as? JsonObject } }.getOrNull()
        val (msg, code) = extractErrorMessageAndCode(root, body)
        val requestId = extractRequestId(headers, root)
        val retryAfter = headers?.get("Retry-After")?.trim()?.toLongOrNull() ?: 0L
        val kind = classifyHttp(httpCode, code, msg)
        val (title, suggestion) = describe(kind, httpCode, baseUrl, retryAfter)
        return FailureInfo(
            kind = kind,
            title = title,
            httpCode = httpCode,
            providerCode = code,
            providerMessage = redact(msg, apiKey).take(1200),
            requestId = redact(requestId, apiKey).take(200),
            host = hostOf(baseUrl),
            urlPath = pathOf(baseUrl),
            model = model,
            retryAfterSec = retryAfter,
            suggestion = suggestion,
            rawDetail = redact(body, apiKey).take(1800)
        )
    }

    fun fromStreamError(
        errorEl: JsonElement,
        baseUrl: String,
        model: String,
        apiKey: String = "",
        httpCode: Int = 200
    ): FailureInfo {
        val rootObj = errorEl as? JsonObject
        val msg = when (val err = rootObj?.get("error")) {
            is kotlinx.serialization.json.JsonPrimitive -> err.contentOrNull.orEmpty()
            is JsonObject -> err["message"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: it.toString() }.orEmpty()
            else -> ""
        }.ifBlank {
            val direct = (rootObj?.get("message") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            direct ?: errorEl.toString()
        }
        val code = extractCode(rootObj?.get("error") as? JsonObject ?: rootObj)
        val kind = classifyHttp(if (httpCode in 400..599) httpCode else 400, code, msg)
        // 流内 200 包的 error 也可能实际是欠费/限流/服务端错误，按内容再校准 kind
        val refinedKind = refineKindByText(kind, code, msg)
        val (title, suggestion) = describe(refinedKind, if (httpCode in 400..599) httpCode else 0, baseUrl, 0L)
        return FailureInfo(
            kind = refinedKind,
            title = title,
            httpCode = if (httpCode in 400..599) httpCode else 0,
            providerCode = code,
            providerMessage = redact(msg, apiKey).take(1200),
            host = hostOf(baseUrl),
            urlPath = pathOf(baseUrl),
            model = model,
            suggestion = suggestion,
            rawDetail = redact(errorEl.toString(), apiKey).take(1800)
        )
    }

    fun fromThrowable(
        t: Throwable,
        baseUrl: String,
        model: String,
        apiKey: String = "",
        timeoutLimitText: String = "连接超时上限 20 秒、流式读取静默上限 300 秒"
    ): FailureInfo {
        if (t is CloudRequestException) return t.failure.copy(
            rawDetail = redact(t.failure.rawDetail, apiKey),
            model = t.failure.model.ifBlank { model }
        )
        val types = generateSequence(t as Throwable?) { it.cause }
        val isTimeout = types.any { it is SocketTimeoutException || (it is InterruptedIOException && it !is SocketException) }
        val isUnknownHost = types.any { it is UnknownHostException || it is ConnectException }
        val isTls = types.any { it is SSLHandshakeException }
        val isSocket = types.any { it is SocketException }

        val host = hostOf(baseUrl)
        val baseMsg = t.message ?: t.javaClass.simpleName
        return when {
            t is CancellationException || baseMsg.contains("Canceled", ignoreCase = true) -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "已取消",
                host = host, model = model, rawDetail = ""
            )
            isTimeout -> FailureInfo(
                kind = FailureInfo.Kind.TIMEOUT, title = "网络请求超时",
                host = host, urlPath = pathOf(baseUrl), model = model,
                suggestion = "服务器长时间未返回数据（$timeoutLimitText；可能排队、过载或思考过久）。请稍后重试，或检查网络/代理是否稳定。",
                providerMessage = redact(baseMsg, apiKey).take(400),
                rawDetail = redact("${t.javaClass.simpleName}: $baseMsg", apiKey).take(1000)
            )
            isUnknownHost -> FailureInfo(
                kind = FailureInfo.Kind.NO_NETWORK, title = "无法连接服务器",
                host = host, urlPath = pathOf(baseUrl), model = model,
                suggestion = "请检查手机网络、代理/VPN 设置，或确认 Base URL 域名拼写无误。",
                providerMessage = if (host.isNotBlank()) "无法解析或连接 $host" else redact(baseMsg, apiKey),
                rawDetail = redact("${t.javaClass.simpleName}: $baseMsg", apiKey).take(1000)
            )
            isTls -> FailureInfo(
                kind = FailureInfo.Kind.TLS, title = "HTTPS 证书校验失败",
                host = host, model = model,
                suggestion = "目标服务器证书异常或不被系统信任。若使用自建网关/局域网服务，请检查证书配置。",
                providerMessage = redact(baseMsg, apiKey).take(400),
                rawDetail = redact("${t.javaClass.simpleName}: $baseMsg", apiKey).take(1000)
            )
            // HTTP/2 流被对端/中间网关重置（RST_STREAM）：异常文案是 "stream was reset: CANCEL" 这类。
            // 之前落到 else → 显示成「请求异常中断」，看不出是网络/网关把流掐了。
            baseMsg.contains("stream was reset", ignoreCase = true) -> FailureInfo(
                kind = FailureInfo.Kind.STREAM_INTERRUPTED, title = "连接中途断开",
                host = host, urlPath = pathOf(baseUrl), model = model,
                suggestion = "HTTP/2 流被对端重置（RST_STREAM）。常见于网络切换、代理/网关断流或服务端主动掐断；已输出的内容会保留，可直接重试。",
                providerMessage = redact(baseMsg, apiKey).take(400),
                rawDetail = redact("${t.javaClass.simpleName}: $baseMsg", apiKey).take(1000)
            )
            isSocket -> FailureInfo(
                kind = FailureInfo.Kind.STREAM_INTERRUPTED, title = "连接中途断开",
                host = host, urlPath = pathOf(baseUrl), model = model,
                suggestion = "与供应商的连接提前关闭（网络波动、代理断流或网关超时）。已输出的内容会保留，可点击重试。",
                providerMessage = redact(baseMsg, apiKey).take(400),
                rawDetail = redact("${t.javaClass.simpleName}: $baseMsg", apiKey).take(1000)
            )
            else -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN,
                title = "请求异常中断",
                host = host, model = model,
                suggestion = "发生了未预期异常，可点击「复制报错」将诊断信息发给开发者排查。",
                providerMessage = redact(baseMsg, apiKey).take(600),
                rawDetail = redact("${t.javaClass.simpleName}: $baseMsg", apiKey).take(1200)
            )
        }
    }

    /** 本地/引擎通过 onStop(reason) 回调的非正常停止原因 → FailureInfo。 */
    fun fromStopReason(reason: String, model: String = ""): FailureInfo {
        val r = reason.trim()
        if (r.startsWith("cloud_error:", ignoreCase = true)) {
            val raw = r.substringAfter(":").trim()
            // 兼容旧格式 "HTTP 401: {...}"
            val m = Regex("^HTTP\\s+(\\d{3}):?\\s*([\\s\\S]*)$").find(raw)
            if (m != null) {
                val code = m.groupValues[1].toIntOrNull() ?: 0
                val body = m.groupValues[2]
                return fromHttpError(code, body, null, "", model)
            }
            return FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "云端请求失败",
                model = model, providerMessage = raw.take(1200),
                suggestion = "可点击「复制报错」查看详情后重试。", rawDetail = raw.take(1200)
            )
        }
        return when {
            r == "no_model" -> FailureInfo(
                kind = FailureInfo.Kind.NO_MODEL, title = "尚未加载本地模型",
                model = model,
                suggestion = "请先到「模型」页加载本地模型，或切换到已配置的云端供应商。"
            )
            r == "cloud_not_configured" -> FailureInfo(
                kind = FailureInfo.Kind.NOT_CONFIGURED, title = "云端模型未正确配置",
                model = model,
                suggestion = "请前往「模型」页检查 Base URL、API Key 与模型 ID 是否填写完整并已启用。"
            )
            r == "v2_active_but_no_delegate" -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "推理后端未就绪",
                model = model,
                suggestion = "推理后端处于启用状态但未找到可用的执行器，请尝试重新加载模型或切换后端。"
            )
            r == "decode_failed" || r == "callback_error" -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "本地推理解码中断",
                model = model, providerMessage = r,
                suggestion = "模型推理过程中解码/回调异常中断，可尝试重新加载模型或降低上下文长度后重试。"
            )
            r == "no_vision_mmproj" -> FailureInfo(
                kind = FailureInfo.Kind.NO_MODEL, title = "当前模型未绑定可用视觉组件",
                model = model, providerMessage = r,
                suggestion = "该模型未绑定视觉组件（mmproj）或不支持视觉。请在「模型」页模型卡片的「详情」中绑定对应视觉组件，或切换支持视觉的模型。"
            )
            r == "context_full" -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "上下文窗口不足",
                model = model, providerMessage = r,
                suggestion = "图片与历史对话超出当前上下文容量（KV 不足）。可调大上下文长度、减少同时发送的图片数或新建会话后重试。"
            )
            r == "vision_eval_failed" -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "视觉特征写入失败",
                model = model, providerMessage = r,
                suggestion = "图片嵌入向量写入 KV 失败，常见于显存/内存紧张或视觉组件与模型不匹配。请确认绑定的是本模型配套 mmproj 并重新加载模型。"
            )
            r == "vision_encode_failed" || r == "vision_tokenize_failed" -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "图片编码失败",
                model = model, providerMessage = r,
                suggestion = "视觉编码器未能处理该图片，请确认视觉组件与模型配套、图片为清晰 JPG/PNG，或重新加载模型后重试。"
            )
            r == "image_decode_failed" -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "图片文件读取失败",
                model = model, providerMessage = r,
                suggestion = "本地图片文件无法解码（可能已删除或格式特殊），请重新选择图片发送。"
            )
            r == "oom" -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "设备内存不足（OOM）",
                model = model,
                suggestion = "内存不足以继续推理。请关闭部分后台应用，或在模型页换用更小/更低量化模型、调小上下文长度。"
            )
            r == "empty_prompt" || r == "empty_messages" || r == "empty_tokens" -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "输入内容为空或分词失败",
                model = model, providerMessage = r,
                suggestion = "模型没有收到有效输入 token，请检查输入内容后重试。"
            )
            r == "template_failed" || r == "no_chat_template" -> FailureInfo(
                kind = FailureInfo.Kind.UNKNOWN, title = "聊天模板渲染失败",
                model = model, providerMessage = r,
                suggestion = "当前模型的对话模板（chat template）不兼容，可尝试更换 GGUF 或重新加载模型。"
            )
            r.startsWith("no_") -> FailureInfo(
                kind = FailureInfo.Kind.NO_MODEL, title = "本地模型或组件未就绪",
                model = model, providerMessage = r,
                suggestion = "本地模型尚未加载完整，请到「模型」页重新加载后再试。"
            )
            else -> {
                val clean = r.removePrefix("exception:").removePrefix("exception：").trim()
                val lower = clean.lowercase()
                val kind = when {
                    "context" in lower && ("length" in lower || "exceed" in lower || "overflow" in lower) -> FailureInfo.Kind.CONTEXT_TOO_LONG
                    "out of memory" in lower || "oom" in lower || "内存不足" in lower -> FailureInfo.Kind.UNKNOWN
                    else -> FailureInfo.Kind.UNKNOWN
                }
                FailureInfo(
                    kind = kind,
                    title = if (kind == FailureInfo.Kind.CONTEXT_TOO_LONG) "超出模型上下文长度上限" else "推理异常中断",
                    model = model,
                    providerMessage = clean.take(1200),
                    suggestion = if (kind == FailureInfo.Kind.CONTEXT_TOO_LONG) "建议新开会话，或精简较早的对话历史后再试。"
                        else "推理未完成，可尝试重新加载模型或点击重试。",
                    rawDetail = r.take(1200)
                )
            }
        }
    }

    private fun classifyHttp(httpCode: Int, code: String, msg: String): String {
        val text = "$code $msg".lowercase()
        return when {
            httpCode == 401 -> FailureInfo.Kind.AUTH
            httpCode == 402 || "insufficient_quota" in text || "insufficient balance" in text ||
                "余额不足" in text || "额度不足" in text || "欠费" in text || "arrears" in text -> FailureInfo.Kind.QUOTA_BALANCE
            httpCode == 403 -> FailureInfo.Kind.FORBIDDEN
            httpCode == 429 || "rate limit" in text || "too many requests" in text -> FailureInfo.Kind.RATE_LIMIT
            httpCode == 404 -> FailureInfo.Kind.NOT_FOUND
            "context_length" in text || "context window" in text || ("context" in text && "exceed" in text) ||
                "maximum context" in text || "context length" in text -> FailureInfo.Kind.CONTEXT_TOO_LONG
            httpCode == 400 || httpCode == 413 || httpCode == 422 -> FailureInfo.Kind.BAD_REQUEST
            httpCode in 500..599 -> FailureInfo.Kind.SERVER_ERROR
            else -> FailureInfo.Kind.UNKNOWN
        }
    }

    private fun refineKindByText(kind: String, code: String, msg: String): String {
        val k = classifyHttp(0, code, msg)
        return if (k != FailureInfo.Kind.UNKNOWN) k else kind
    }

    private fun describe(kind: String, httpCode: Int, baseUrl: String, retryAfterSec: Long): Pair<String, String> {
        val host = hostOf(baseUrl)
        return when (kind) {
            FailureInfo.Kind.AUTH -> "API Key 无效或鉴权失败" to (
                if (host.contains("agnes-ai")) "Agnes 国内站与国际站的 Key 不互通，请确认 Base URL 与领 Key 的网站一致。"
                else "请检查 API Key 是否复制完整、多余空格、已过期或被禁用。"
                )
            FailureInfo.Kind.QUOTA_BALANCE -> "账户余额或额度不足" to "请前往供应商平台充值/检查套餐额度，或切换到其他供应商。"
            FailureInfo.Kind.FORBIDDEN -> "没有该模型或接口的访问权限" to "请检查供应商后台是否已开通该模型权限、完成实名认证，或 API Key 权限范围是否受限。"
            FailureInfo.Kind.RATE_LIMIT -> "触发频率限制（限流）" to (
                if (retryAfterSec > 0L) "服务器建议约 ${retryAfterSec} 秒后再试。免费档或高峰时段容易触发限流，请稍候再重试。"
                else "免费接口或当前套餐有调用速率限制（多轮工具调用更易触发），请等十几秒后再重试。"
                )
            FailureInfo.Kind.NOT_FOUND -> "接口地址或模型不存在" to "请核对模型 ID 是否正确（可在编辑供应商页拉取模型列表），以及 Base URL 是否多写/漏写了 /v1。"
            FailureInfo.Kind.CONTEXT_TOO_LONG -> "超出模型上下文长度上限" to "当前对话内容过长，建议新开会话，或精简/删除较早的消息后再试。"
            FailureInfo.Kind.BAD_REQUEST -> "请求参数被服务器拒绝" to "可能是模型不支持某项参数（思考档位、工具格式、图片模态等）或图片过大，可尝试关闭部分开关后重试。"
            FailureInfo.Kind.SERVER_ERROR -> "供应商服务器异常" to "对方服务暂时故障或过载（5xx），请稍等片刻再重试。"
            else -> "请求失败" to if (httpCode > 0) "服务器返回未分类状态码（HTTP $httpCode），可展开详情查看原始返回。" else "可点击「复制报错」获取完整信息。"
        }
    }

    private fun extractErrorMessageAndCode(root: JsonObject?, rawBody: String): Pair<String, String> {
        if (root == null) return rawBody.trim().take(400) to ""
        val err = root["error"]
        var msg = ""
        var code = ""
        when (err) {
            is kotlinx.serialization.json.JsonPrimitive -> {
                msg = err.contentOrNull.orEmpty()
            }
            is JsonObject -> {
                code = extractCode(err)
                val m = err["message"]
                msg = when (m) {
                    is kotlinx.serialization.json.JsonPrimitive -> m.contentOrNull.orEmpty()
                    is JsonObject -> (m["message"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: m.toString()
                    else -> ""
                }
            }
            else -> Unit
        }
        if (msg.isBlank()) {
            val top = root["message"] ?: root["msg"] ?: root["error_description"]
            msg = (top as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()
        }
        if (code.isBlank()) code = extractCode(root)
        if (msg.isBlank()) msg = rawBody.trim().take(400)
        return msg to code
    }

    private fun extractCode(obj: JsonObject?): String {
        obj ?: return ""
        val c = obj["code"] ?: obj["type"]
        return (c as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()
    }

    private fun extractRequestId(headers: okhttp3.Headers?, root: JsonObject?): String {
        headers?.get("x-request-id")?.let { if (it.isNotBlank()) return it }
        headers?.get("x-trace-id")?.let { if (it.isNotBlank()) return it }
        headers?.get("x-ds-trace-id")?.let { if (it.isNotBlank()) return it }
        headers?.get("cf-ray")?.let { if (it.isNotBlank()) return it }
        val bodyId = root?.get("request_id") ?: root?.get("id")
        return (bodyId as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()
    }

    fun redact(text: String, apiKey: String = ""): String {
        var s = text
        if (apiKey.length >= 6) s = s.replace(apiKey, "***")
        s = s.replace(Regex("Bearer\\s+[A-Za-z0-9._\\-]{10,}"), "Bearer ***")
        s = s.replace(Regex("sk-[A-Za-z0-9_\\-]{8,}"), "sk-****")
        return s
    }

    private fun hostOf(baseUrl: String): String = runCatching {
        java.net.URI(baseUrl.trim()).host.orEmpty()
    }.getOrDefault("")

    private fun pathOf(baseUrl: String): String = runCatching {
        java.net.URI(baseUrl.trim()).path.orEmpty().trimEnd('/')
    }.getOrDefault("")
}
