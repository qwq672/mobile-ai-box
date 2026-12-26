package com.aibox.domain.mcp

import com.aibox.util.log.LogSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class McpToolDef(
    val name: String,
    val description: String,
    val inputSchemaJson: String
)

class McpProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 远程 MCP 客户端（纯 OkHttp，无第三方重库）：
 * - 支持 2025-03-26 Streamable HTTP（application/json 或 text/event-stream 响应、Mcp-Session-Id）；
 * - 支持 2024-11-05 旧版 HTTP+SSE（GET 长连接收 endpoint 事件，POST 发请求，响应从 SSE 流回来）；
 * - 支持取消（关闭时取消全部在途 OkHttp Call 并唤醒等待中的请求）。
 */
class McpClient(
    private val url: String,
    private val transport: String, // auto / http / sse
    private val headers: Map<String, String>,
    private val timeoutSec: Int
) {
    private val idSeq = AtomicLong(1)
    private val timeoutMs: Long = timeoutSec.coerceIn(5, 600) * 1000L

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    // 旧版 SSE 长连接读流必须 readTimeout=0，否则空闲几分钟就被读超时踢断
    private val sseClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val activeCalls = java.util.Collections.synchronizedSet(mutableSetOf<okhttp3.Call>())
    @Volatile private var closed = false
    @Volatile private var mode: String = "http" // http / sse
    @Volatile private var sessionId: String? = null
    @Volatile private var protocolVersion: String = "2025-03-26"
    @Volatile private var ssePostUrl: String? = null
    private var sseResponse: Response? = null
    @Volatile private var sseThread: Thread? = null

    private class Pending(val latch: CountDownLatch = CountDownLatch(1)) {
        @Volatile var result: JSONObject? = null
        @Volatile var failure: String? = null
    }
    private val pending = ConcurrentHashMap<Long, Pending>()

    fun cancel() = close()

    fun close() {
        closed = true
        synchronized(activeCalls) {
            activeCalls.forEach { runCatching { it.cancel() } }
            activeCalls.clear()
        }
        runCatching { sseResponse?.close() }
        synchronized(pending.values) {
            pending.values.forEach {
                it.failure = "连接已关闭"
                it.latch.countDown()
            }
        }
    }

    suspend fun initializeAndListTools(): List<McpToolDef> = withContext(Dispatchers.IO) {
        when (transport) {
            "http" -> { connectStreamable(); listToolsInternal() }
            "sse" -> { connectLegacySse(); listToolsInternal() }
            else -> {
                try {
                    connectStreamable()
                    mode = "http"
                    listToolsInternal()
                } catch (firstErr: Throwable) {
                    if (closed) throw firstErr
                    LogSystem.warn(TAG, "Streamable HTTP handshake failed, trying legacy SSE: ${firstErr.message}")
                    runCatching { closeQuietlyForRetry() }
                    resetForSseFallback()
                    try {
                        connectLegacySse()
                        mode = "sse"
                        listToolsInternal()
                    } catch (secondErr: Throwable) {
                        throw McpProtocolException(
                            "MCP 初始化失败（两种协议均已尝试）：\n" +
                                "• Streamable HTTP：${firstErr.message ?: firstErr.javaClass.simpleName}\n" +
                                "• 传统 SSE：${secondErr.message ?: secondErr.javaClass.simpleName}",
                            secondErr
                        )
                    }
                }
            }
        }
    }

    private fun resetForSseFallback() {
        closed = false
        sessionId = null
        ssePostUrl = null
        synchronized(pending) {
            pending.clear()
        }
        endpointReady = false
    }

    @Volatile private var endpointReady = false

    private fun closeQuietlyForRetry() {
        runCatching { sseResponse?.close() }
        sseResponse = null
        // 取消上一轮在途请求
        synchronized(activeCalls) {
            activeCalls.forEach { runCatching { it.cancel() } }
            activeCalls.clear()
        }
    }

    // ---------------- 公开工具方法 ----------------

    suspend fun listTools(): List<McpToolDef> = withContext(Dispatchers.IO) { listToolsInternal() }

    private fun listToolsInternal(): List<McpToolDef> {
        val all = mutableListOf<McpToolDef>()
        var cursor: String? = null
        var pages = 0
        do {
            val params = JSONObject()
            if (!cursor.isNullOrBlank()) params.put("cursor", cursor)
            val res = rpc("tools/list", params)
            val tools = res.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until tools.length()) {
                val t = tools.optJSONObject(i) ?: continue
                val name = t.optString("name").trim()
                if (name.isEmpty()) continue
                val schema = when (val s = t.opt("inputSchema")) {
                    is JSONObject -> s.toString()
                    is String -> s
                    else -> "{\"type\":\"object\",\"properties\":{}}"
                }
                all.add(McpToolDef(name, t.optString("description", "").trim(), schema))
            }
            cursor = res.optString("nextCursor", "").takeIf { it.isNotBlank() }
            pages++
        } while (cursor != null && pages < 20)
        return all
    }

    /**
     * 调用工具。返回 Triple(业务成功 success, 文本内容 text, 图片 base64+mime 列表 dataUrlList)。
     */
    suspend fun callTool(toolName: String, arguments: JSONObject): Triple<Boolean, String, List<Pair<String, String>>> =
        withContext(Dispatchers.IO) {
            val params = JSONObject()
            params.put("name", toolName)
            params.put("arguments", arguments)
            val res = rpc("tools/call", params)
            val isError = res.optBoolean("isError", false)
            val content = res.optJSONArray("content") ?: JSONArray()
            val texts = mutableListOf<String>()
            val images = mutableListOf<Pair<String, String>>()
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                when (item.optString("type")) {
                    "text" -> texts.add(item.optString("text"))
                    "image" -> {
                        val data = item.optString("data")
                        val mime = item.optString("mimeType", "image/png")
                        if (data.isNotBlank()) images.add(mime to data)
                    }
                    "resource" -> {
                        val r = item.optJSONObject("resource")
                        val t = r?.optString("text", "") ?: ""
                        if (t.isNotBlank()) texts.add(t)
                    }
                    "resource_link" -> texts.add(item.optString("uri", ""))
                    else -> {
                        if (item.has("text")) texts.add(item.optString("text"))
                    }
                }
            }
            if (texts.isEmpty() && images.isEmpty() && isError) {
                return@withContext Triple(false, "MCP 工具返回业务错误（未附文字说明）", images)
            }
            Triple(!isError, texts.joinToString("\n").trim(), images)
        }

    // ---------------- JSON-RPC 收发 ----------------

    private fun nextId(): Long = idSeq.getAndIncrement()

    private fun rpc(method: String, params: JSONObject): JSONObject {
        if (closed) throw McpProtocolException("MCP 连接已关闭")
        val id = nextId()
        val reqObj = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        return if (mode == "http") sendHttpRpc(reqObj, id, timeoutMs)
        else sendSseRpc(reqObj, id, timeoutMs)
    }

    private fun notify(method: String, params: JSONObject) {
        val obj = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }
        if (mode == "http") {
            runCatching { sendHttpRpc(obj, null, 15_000L) }
        } else {
            val endpoint = ssePostUrl ?: throw McpProtocolException("SSE endpoint 尚未就绪")
            postJsonBlocking(endpoint, obj.toString())
        }
    }

    private fun connectStreamable() {
        val initParams = JSONObject().apply {
            put("protocolVersion", "2025-03-26")
            put("capabilities", JSONObject())
            put("clientInfo", JSONObject().put("name", "AIBox").put("version", "1.0"))
        }
        val obj = JSONObject().apply {
            put("jsonrpc", "2.0"); put("id", nextId()); put("method", "initialize"); put("params", initParams)
        }
        val id = obj.getLong("id")
        val res = sendHttpRpc(obj, id, 20_000L)
        val negotiated = res.optString("protocolVersion", "").trim()
        if (negotiated.isNotBlank()) protocolVersion = negotiated
        mode = "http"
        runCatching { notify("notifications/initialized", JSONObject()) }
    }

    private fun connectLegacySse() {
        mode = "sse"
        val reqBuilder = Request.Builder().url(url).get()
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        val call = sseClient.newCall(reqBuilder.build())
        synchronized(activeCalls) { activeCalls.add(call) }
        val resp = try {
            call.execute()
        } catch (t: Throwable) {
            throw McpProtocolException("SSE 长连接建立失败：${t.message}", t)
        }
        if (!resp.isSuccessful) {
            val code = resp.code
            val bodyPreview = runCatching { resp.body?.string().orEmpty().take(240) }.getOrDefault("")
            resp.close()
            synchronized(activeCalls) { activeCalls.remove(call) }
            throw McpProtocolException("SSE GET 返回 HTTP $code：$bodyPreview")
        }
        val ct = resp.header("Content-Type").orEmpty().lowercase()
        if (!ct.contains("event-stream") && !ct.contains("text/plain") && ct.isNotBlank()) {
            resp.close()
            throw McpProtocolException("SSE GET 返回非事件流 Content-Type：$ct")
        }
        sseResponse = resp
        val reader = BufferedReader(InputStreamReader(resp.body!!.byteStream(), Charsets.UTF_8))
        val t = Thread {
            try {
                reader.use { r -> readSseLoop(r, onEvent = ::onSseEventLegacy) }
            } catch (_: Throwable) {
                // 连接关闭或网络中断时唤醒所有未完成请求
            } finally {
                if (!closed) {
                    synchronized(pending.values) {
                        pending.values.forEach { p -> if (p.latch.count > 0) { p.failure = "SSE 连接意外断开"; p.latch.countDown() } }
                    }
                }
            }
        }
        t.isDaemon = true
        t.name = "aibox-mcp-sse"
        sseThread = t
        t.start()

        val startDeadline = System.currentTimeMillis() + 15_000L
        while (!endpointReady && System.currentTimeMillis() < startDeadline) {
            Thread.sleep(80L)
        }
        if (!endpointReady || ssePostUrl == null) {
            throw McpProtocolException("SSE 已连接但 15 秒内未收到服务端 endpoint 事件（URL 是否填错？常见 SSE 地址形如 https://host/sse）")
        }

        val initParams = JSONObject().apply {
            put("protocolVersion", "2024-11-05")
            put("capabilities", JSONObject())
            put("clientInfo", JSONObject().put("name", "AIBox").put("version", "1.0"))
        }
        val initId = nextId()
        val initObj = JSONObject().apply {
            put("jsonrpc", "2.0"); put("id", initId); put("method", "initialize"); put("params", initParams)
        }
        sendSseRpc(initObj, initId, 20_000L)
        runCatching { notify("notifications/initialized", JSONObject()) }
    }

    private fun onSseEventLegacy(event: String, data: String) {
        if (event.equals("endpoint", ignoreCase = true) && data.isNotBlank()) {
            try {
                val base = runCatching { url.toHttpUrl() }.getOrNull()
                val resolved = base?.resolve(data.trim())
                ssePostUrl = resolved?.toString() ?: java.net.URL(url).let { java.net.URI(data.trim()).resolve(it.toURI()).toString() }
                endpointReady = true
            } catch (e: Throwable) {
                LogSystem.warn(TAG, "resolve SSE endpoint failed: ${e.message}")
            }
            return
        }
        handleIncomingData(data)
    }

    private fun handleIncomingData(data: String) {
        val trimmed = data.trim()
        if (trimmed.isEmpty() || trimmed == "[DONE]") return
        try {
            val parsed = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed)
                else -> return
            }
            if (parsed is JSONObject) dispatchRpcObject(parsed)
            else if (parsed is JSONArray) {
                for (i in 0 until parsed.length()) parsed.optJSONObject(i)?.let { dispatchRpcObject(it) }
            }
        } catch (e: Throwable) {
            LogSystem.debug(TAG, "ignore non-JSON SSE payload: ${trimmed.take(80)}")
        }
    }

    private fun dispatchRpcObject(obj: JSONObject) {
        if (!obj.has("id")) return // 服务端通知（如 tools/list_changed），暂不处理
        val idVal = obj.opt("id")
        val id: Long = when (idVal) {
            is Number -> idVal.toLong()
            is String -> idVal.toLongOrNull() ?: return
            else -> return
        }
        val p = pending[id] ?: return
        obj.optJSONObject("error")?.let { err ->
            val code = err.optInt("code", -1)
            val msg = err.optString("message", "未知错误")
            val data = if (err.has("data")) err.optString("data") else ""
            p.failure = "MCP JSON-RPC 错误 ($code)：$msg" + if (data.isNotBlank() && data != "null") "\n$data" else ""
        } ?: run {
            p.result = obj.optJSONObject("result") ?: JSONObject()
        }
        p.latch.countDown()
    }

    private fun sendHttpRpc(obj: JSONObject, expectedId: Long?, waitMs: Long): JSONObject {
        if (closed) throw McpProtocolException("MCP 连接已关闭")
        val p = expectedId?.let { Pending().also { pen -> pending[it] = pen } }
        try {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val rb = Request.Builder().url(url).post(obj.toString().toRequestBody(mediaType))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
            if (obj.optString("method") != "initialize") {
                rb.header("MCP-Protocol-Version", protocolVersion)
            }
            sessionId?.let { rb.header("Mcp-Session-Id", it) }
            headers.forEach { (k, v) -> rb.header(k, v) }

            val call = httpClient.newCall(rb.build())
            synchronized(activeCalls) { activeCalls.add(call) }
            try {
                call.execute().use { resp ->
                    val newSid = resp.header("Mcp-Session-Id")
                    if (!newSid.isNullOrBlank()) sessionId = newSid
                    val code = resp.code
                    if (expectedId == null && (code in 200..299)) return JSONObject()
                    if (code !in 200..299) {
                        val bodyTxt = runCatching { resp.body?.string().orEmpty().take(400) }.getOrDefault("")
                        throw McpProtocolException("HTTP $code：${bodyTxt.ifBlank { resp.message }}")
                    }
                    val ct = resp.header("Content-Type").orEmpty().lowercase()
                    val body = resp.body ?: throw McpProtocolException("MCP HTTP 响应缺少 body")
                    if (expectedId != null) {
                        if (ct.contains("text/event-stream")) {
                            readHttpSseUntilResponse(body.byteStream(), expectedId, waitMs)
                        } else {
                            val raw = body.string()
                            parseHttpBodyJson(raw, expectedId)?.let { handleIncomingData(it.toString()) }
                                ?: throw McpProtocolException("HTTP 200 响应体非预期 JSON-RPC：${raw.take(240)}")
                        }
                    }
                }
            } finally {
                synchronized(activeCalls) { activeCalls.remove(call) }
            }

            if (p != null) {
                val done = p.latch.await(waitMs, TimeUnit.MILLISECONDS)
                if (!done) throw McpProtocolException("等待 MCP 响应超时（${waitMs / 1000}s）")
                p.failure?.let { throw McpProtocolException(it) }
                return p.result ?: JSONObject()
            }
            return JSONObject()
        } catch (e: McpProtocolException) {
            throw e
        } catch (t: Throwable) {
            throw McpProtocolException(t.message ?: t.javaClass.simpleName, t)
        } finally {
            if (expectedId != null) pending.remove(expectedId)
        }
    }

    private fun sendSseRpc(obj: JSONObject, id: Long, waitMs: Long): JSONObject {
        val p = Pending()
        pending[id] = p
        try {
            val endpoint = ssePostUrl ?: throw McpProtocolException("SSE endpoint 为空")
            postJsonBlocking(endpoint, obj.toString())
            val done = p.latch.await(waitMs, TimeUnit.MILLISECONDS)
            if (!done) throw McpProtocolException("等待 MCP SSE 响应超时（${waitMs / 1000}s），方法：${obj.optString("method")}")
            p.failure?.let { throw McpProtocolException(it) }
            return p.result ?: JSONObject()
        } finally {
            pending.remove(id)
        }
    }

    private fun postJsonBlocking(endpoint: String, payload: String) {
        val rb = Request.Builder().url(endpoint)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Content-Type", "application/json")
        headers.forEach { (k, v) -> rb.header(k, v) }
        val call = httpClient.newCall(rb.build())
        synchronized(activeCalls) { activeCalls.add(call) }
        try {
            call.execute().use { resp ->
                if (resp.code !in 200..299) {
                    val txt = runCatching { resp.body?.string().orEmpty().take(300) }.getOrDefault("")
                    throw McpProtocolException("向 MCP 消息端点 POST 失败 HTTP ${resp.code}：$txt")
                }
            }
        } finally {
            synchronized(activeCalls) { activeCalls.remove(call) }
        }
    }

    private fun readHttpSseUntilResponse(stream: InputStream, expectedId: Long, waitMs: Long) {
        val p = pending[expectedId] ?: return
        val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
        val start = System.currentTimeMillis()
        var dataBuf = StringBuilder()
        fun dispatchBlock() {
            val d = dataBuf.toString()
            dataBuf.setLength(0)
            if (d.isNotBlank()) {
                handleIncomingData(d)
            }
        }
        while (System.currentTimeMillis() - start < waitMs) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) {
                dispatchBlock()
                if (p.latch.count == 0L) return
            } else if (line.startsWith("data:")) {
                if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                dataBuf.append(line.substring(5).removePrefix(" "))
            }
        }
        dispatchBlock()
    }

    private fun parseHttpBodyJson(raw: String, expectedId: Long): Any? {
        val t = raw.trim()
        if (t.startsWith("{")) {
            val o = JSONObject(t)
            if (o.optLong("id", Long.MIN_VALUE) == expectedId) return o
            return o // 服务端回单对象时直接信任（HTTP 同步一一对应）
        }
        if (t.startsWith("[")) {
            val arr = JSONArray(t)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optLong("id", Long.MIN_VALUE) == expectedId) return o
            }
        }
        return null
    }

    private fun readSseLoop(reader: BufferedReader, onEvent: (String, String) -> Unit) {
        var event = "message"
        val data = StringBuilder()
        while (!closed) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) {
                if (data.isNotEmpty()) {
                    onEvent(event, data.toString())
                    data.setLength(0)
                }
                event = "message"
            } else if (line.startsWith(":")) {
                continue // keep-alive 注释行
            } else if (line.startsWith("data:")) {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.substring(5).removePrefix(" "))
            } else if (line.startsWith("event:")) {
                event = line.substring(6).trim()
            }
        }
    }

    companion object {
        private const val TAG = "aibox.mcp.client"
    }
}
