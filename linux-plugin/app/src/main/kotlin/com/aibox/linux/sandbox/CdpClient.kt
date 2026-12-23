package com.aibox.linux.sandbox

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 极简 CDP（Chrome DevTools Protocol）客户端，连接 proot 内 headed Chromium 的回环调试端口。
 *
 * 遵循决策文档 §5：DOM 为主、截图为辅；不做「看图猜坐标」。
 * 会话仲裁由 [SessionArbiter] 控制：HUMAN_OWNED 时拒绝 AI 输入。
 */
class CdpClient(
    private val port: Int = SandboxConfig.CDP_PORT,
    private val arbiter: SessionArbiter,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    private class Pending(val latch: CountDownLatch, var result: JSONObject? = null, var error: String? = null)

    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, Pending>()
    @Volatile
    private var ws: WebSocket? = null

    /** 连接第一个可用 page target。 */
    fun connect(): Boolean {
        if (ws != null) return true
        return try {
            val pages = http.newCall(
                Request.Builder().url("http://127.0.0.1:$port/json/list").build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return false
                JSONArray(resp.body!!.string())
            }
            val pageUrl = (0 until pages.length())
                .map { pages.getJSONObject(it) }
                .firstOrNull { it.optString("type") == "page" }
                ?.optString("webSocketDebuggerUrl")
                ?: return false

            val latch = CountDownLatch(1)
            // WebSocket 长连接必须用 readTimeout=0 的独立 client，否则共用 20s 超时会被动断开
            val wsClient = http.newBuilder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
            wsClient.newWebSocket(
                Request.Builder().url(pageUrl).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        ws = webSocket
                        latch.countDown()
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        try {
                            val msg = JSONObject(text)
                            val id = msg.optInt("id", -1)
                            val p = pending[id] ?: return
                            if (msg.has("error")) p.error = msg.getJSONObject("error").optString("message")
                            else p.result = msg.optJSONObject("result")
                            p.latch.countDown()
                        } catch (_: Exception) { /* 忽略事件消息 */ }
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        ws = null
                        pending.values.forEach { it.latch.countDown() }
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        ws = null
                    }
                }
            )
            val connected = latch.await(5, TimeUnit.SECONDS) && ws != null
            if (connected) {
                // 启用 Page/Runtime 域，确保 captureScreenshot / evaluate 可用
                call("Page.enable")
                call("Runtime.enable")
            }
            connected
        } catch (_: Exception) {
            false
        }
    }

    private fun call(method: String, params: JSONObject = JSONObject(), timeoutSec: Long = 15): JSONObject? {
        if (ws == null && !connect()) return null
        val socket = ws ?: return null
        val id = nextId.getAndIncrement()
        val p = Pending(CountDownLatch(1))
        pending[id] = p
        return try {
            socket.send(JSONObject().apply {
                put("id", id)
                put("method", method)
                put("params", params)
            }.toString())
            if (!p.latch.await(timeoutSec, TimeUnit.SECONDS)) null else p.result
        } finally {
            pending.remove(id)
        }
    }

    /** 导航（仅 AI_OWNED 时允许）。 */
    fun navigate(url: String): String? {
        if (!arbiter.isInputAllowed(CapabilityManager.Actor.AI)) return "会话由人接管中，AI 输入已暂停"
        val result = call("Page.navigate", JSONObject().put("url", url))
        return result?.optString("errorText")?.takeIf { it.isNotEmpty() }
    }

    /** 取 DOM 快照（主决策依据，§5）。 */
    fun getDomSnapshot(maxChars: Int = 60_000): String? {
        val result = call("Runtime.evaluate", JSONObject().apply {
            put("expression", "document.documentElement.outerHTML")
            put("returnByValue", true)
        }) ?: return null
        return result.optJSONObject("result")?.optString("value")?.take(maxChars)
    }

    /** CDP 截图，返回 base64 PNG（人看的原图留档；给 AI 需降分辨率）。 */
    fun screenshotBase64(): String? =
        call("Page.captureScreenshot", JSONObject().put("format", "png"), 20)?.optString("data")

    /** 执行点击/输入等 DOM 操作（仅 AI_OWNED）。 */
    fun evaluateJs(expression: String): String? {
        if (!arbiter.isInputAllowed(CapabilityManager.Actor.AI)) return "会话由人接管中，AI 输入已暂停"
        val result = call("Runtime.evaluate", JSONObject().apply {
            put("expression", expression)
            put("returnByValue", true)
            put("awaitPromise", true)
        }) ?: return null
        return result.optJSONObject("result")?.optString("value")
    }

    fun close() {
        ws?.close(1000, "closing")
        ws = null
    }
}
