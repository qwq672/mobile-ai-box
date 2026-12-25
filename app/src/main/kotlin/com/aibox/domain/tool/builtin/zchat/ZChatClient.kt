package com.aibox.domain.tool.builtin.zchat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * ZChat（AppDoge 巨信）会话与协议客户端（v24 合并批）。
 *
 * 已核实的公开契约（来自 ZeroID 登录页、官方 zchat.js 与公开接口文档小程序 499343e5fbb75a66）：
 * - 登录：GET `https://zchat.appdoge.cn/login`（302 跳 `https://zeroid.appdoge.cn/?app=zchat`），
 *   解析登录表单 hidden 字段（`form_action=login`、`csrf`、`app=zchat` 等），
 *   POST 到表单 action（`https://zeroid.appdoge.cn/index.php`）带 `username/password/remember=1`，
 *   OkHttp 自动跟随 302 ticket 回调回 ZChat 拿 Cookie；
 * - 主页 HTML 内嵌 `CSRF_TOKEN`；业务接口统一 POST `/` 表单 `action` + `csrf_token`，返回 `{success,data,msg}`；
 * - 聊天图片：POST form `upload_private_image`/`upload_group_image`（`image_data`=dataURL + 目标 id）→ `data.url`；
 * - WS：`wsUrl + "?token=" + wsToken`，帧 `{type:"send_private"|"send_group", msg_type, content, client_seq, receiver_id|group_id}`，
 *   成功回执 `type=="ack"` 且 `client_seq` 匹配（携带 `msg_id` / `message`）。
 *
 * 安全红线：
 * - 账密只从工具 options 读取（不落代码库、不打日志、不进 LLM 参数）；日志与报错统一脱敏；
 * - 写操作绝不因登录失效/超时/断线自动重放；只读操作仅在明确登录失效时重登并重试一次；
 * - WS 不进断线队列、不重连重发：12 秒无匹配 ack 即关闭并如实报「可能未送达」。
 */
class ZChatClient private constructor(private val appContext: Context) {

    companion object {
        private const val TAG = "aibox.zchat"
        private const val USER_AGENT = "AIBox-Android/24 (ZChat tool)"
        const val BASE_URL = "https://zchat.appdoge.cn"
        private const val DEFAULT_WS_URL = "wss://zchat.appdoge.cn:9060/ws"

        @Volatile
        private var instance: ZChatClient? = null

        fun get(context: Context): ZChatClient =
            instance ?: synchronized(this) {
                instance ?: ZChatClient(context.applicationContext).also { instance = it }
            }
    }

    /** 持久化 CookieJar（按 domain/path 匹配，重启 App 免反复登录触发新设备验证）。 */
    private class PersistentCookieJar(context: Context) : CookieJar {
        private val prefs = context.getSharedPreferences("zchat_cookie_jar", Context.MODE_PRIVATE)
        private val lock = Any()
        private val entries = mutableListOf<Pair<String, String>>() // originUrl to cookie.toString()
        private var loaded = false

        private fun ensureLoaded() {
            if (loaded) return
            loaded = true
            runCatching {
                val arr = JSONArray(prefs.getString("entries", "[]"))
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val origin = o.optString("origin")
                    val raw = o.optString("raw")
                    if (origin.isNotBlank() && raw.isNotBlank()) entries.add(origin to raw)
                }
            }
        }

        private fun persist() {
            val arr = JSONArray()
            entries.forEach { (origin, raw) ->
                arr.put(JSONObject().put("origin", origin).put("raw", raw))
            }
            prefs.edit().putString("entries", arr.toString()).apply()
        }

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            synchronized(lock) {
                ensureLoaded()
                val now = System.currentTimeMillis()
                val it = entries.iterator()
                while (it.hasNext()) {
                    val (originStr, raw) = it.next()
                    val old = runCatching { Cookie.parse(originStr.toHttpUrlOrNull() ?: return@runCatching null, raw) }.getOrNull()
                    if (old == null || old.expiresAt < now) {
                        it.remove()
                        continue
                    }
                    for (c in cookies) {
                        if (old.name == c.name && old.domain == c.domain && old.path == c.path) {
                            it.remove()
                            break
                        }
                    }
                }
                val origin = url.toString()
                cookies.forEach { c ->
                    if (c.expiresAt >= now) entries.add(origin to c.toString())
                }
                persist()
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            synchronized(lock) {
                ensureLoaded()
                val now = System.currentTimeMillis()
                val out = mutableListOf<Cookie>()
                val it = entries.iterator()
                while (it.hasNext()) {
                    val (originStr, raw) = it.next()
                    val base = originStr.toHttpUrlOrNull()
                    if (base == null) { it.remove(); continue }
                    val c = runCatching { Cookie.parse(base, raw) }.getOrNull()
                    if (c == null || c.expiresAt < now) {
                        it.remove()
                    } else if (c.matches(url)) {
                        out.add(c)
                    }
                }
                return out
            }
        }
    }

    data class ZChatSession(
        val uid: String,
        val username: String,
        val csrfToken: String,
        val wsUrl: String,
        val wsToken: String,
        val dogeBalance: Long,
        val muted: Boolean,
        val muteUntil: String,
        val rawData: JSONObject
    )

    data class ApiResponse(
        val success: Boolean,
        val msg: String,
        val data: JSONObject?,
        val httpCode: Int,
        val rawPreview: String,
        /** 部分接口（get_private_msgs / get_group_msgs 等）的 data 直接是 JSON 数组，单独保存在此，绝不丢成 null。 */
        val dataArray: JSONArray? = null
    )

    private val cookieJar = PersistentCookieJar(appContext)

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** 专用于 WS 的客户端：无自动重连、无消息排队。 */
    private val wsClient: OkHttpClient = httpClient.newBuilder()
        .pingInterval(0, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val sessionMutex = Mutex()
    @Volatile private var cachedCsrf: String = ""
    @Volatile private var cachedSession: ZChatSession? = null

    @Volatile private var lastPassword: String = ""
    @Volatile private var lastWsToken: String = ""

    fun redact(text: String?): String {
        var s = text ?: return ""
        if (lastPassword.isNotBlank()) s = s.replace(lastPassword, "***")
        if (cachedCsrf.isNotBlank()) s = s.replace(cachedCsrf, "***")
        if (lastWsToken.isNotBlank()) s = s.replace(lastWsToken, "***")
        s = s.replace(Regex("(?i)(csrf_token|wsToken|password|PHPSESSID)([\\s:=\\\\\"']+)[^\\s\\\\\"'&]+"), "$1$2***")
        return s.take(6000)
    }

    private fun csrfFromHtml(html: String): String {
        Regex("""CSRF_TOKEN\s*=\s*['"]([^'"]+)['"]""").find(html)?.let { return it.groupValues[1] }
        Regex("""ZC_CSRF\s*=\s*['"]([^'"]+)['"]""").find(html)?.let { return it.groupValues[1] }
        Regex("""name=["']csrf_token["'][^>]*value=["']([^"']+)["']""").find(html)?.let { return it.groupValues[1] }
        Regex("""value=["']([^"']+)["'][^>]*name=["']csrf_token["']""").find(html)?.let { return it.groupValues[1] }
        Regex("""name=["']csrf["'][^>]*value=["']([^"']+)["']""").find(html)?.let { return it.groupValues[1] }
        Regex("""value=["']([^"']+)["'][^>]*name=["']csrf["']""").find(html)?.let { return it.groupValues[1] }
        return ""
    }

    /** 仅提取主站会话 CSRF（CSRF_TOKEN / window.ZC_CSRF / csrf_token input），不拿 ZeroID 登录表单自身 csrf 充当登录成功依据。 */
    private fun siteCsrfFromHtml(html: String): String {
        Regex("""CSRF_TOKEN\s*=\s*['"]([^'"]+)['"]""").find(html)?.let { return it.groupValues[1] }
        Regex("""ZC_CSRF\s*=\s*['"]([^'"]+)['"]""").find(html)?.let { return it.groupValues[1] }
        Regex("""name=["']csrf_token["'][^>]*value=["']([^"']+)["']""").find(html)?.let { return it.groupValues[1] }
        Regex("""value=["']([^"']+)["'][^>]*name=["']csrf_token["']""").find(html)?.let { return it.groupValues[1] }
        return ""
    }

    /** ZeroID 登录失败时通过 window.ZC_FLASH_ERR 返回明确原因（如「账号或密码不正确」）。 */
    private fun flashErrorFromHtml(html: String): String {
        Regex("""window\.ZC_FLASH_ERR\s*=\s*"([^"]*)"""").find(html)?.let { return it.groupValues[1].trim() }
        Regex("""ZC_FLASH_ERR\s*=\s*'([^']*)'""").find(html)?.let { return it.groupValues[1].trim() }
        return ""
    }

    private fun unescapeHtml(s: String): String = s
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    /** 确保会话可用；失败时返回脱敏后的具体原因。 */
    suspend fun ensureSession(username: String, password: String, forceRelogin: Boolean = false): Outcome<ZChatSession> =
        withContext(Dispatchers.IO) {
            val u = username.trim()
            if (u.isBlank() || password.isBlank()) {
                return@withContext Outcome.failure(
                    "尚未配置 ZChat 账号或密码。请打开「工具」→「ZChat」任一工具的详情，在选项中填写 ZeroID 用户名/邮箱与密码" +
                        "（四个 ZChat 工具共用，密码加密保存在本机）。建议先用测试小号，勿直接用主号。"
                )
            }
            lastPassword = password
            sessionMutex.withLock {
                try {
                    if (!forceRelogin && cachedCsrf.isNotBlank()) {
                        val cached = cachedSession
                        val probe = rawApiOnce("get_initial_data", emptyMap(), cachedCsrf)
                        if (probe != null && probe.success && probe.data != null) {
                            val s = buildSession(probe.data, cachedCsrf)
                            cachedSession = s
                            return@withContext Outcome.success(s)
                        }
                    }
                    // 先尝试凭持久化 Cookie 直接拿主页 CSRF（免重新走 ZeroID 账密）
                    if (!forceRelogin) {
                        val fromCookie = tryCookieSession()
                        if (fromCookie != null) return@withContext Outcome.success(fromCookie)
                    }
                    val logged = zeroIdLogin(u, password)
                    if (logged is Outcome.Success) cachedSession = logged.value
                    logged
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    Outcome.failure("ZChat 登录异常：${t.javaClass.simpleName}: ${redact(t.message)}")
                }
            }
        }

    private fun tryCookieSession(): ZChatSession? {
        return try {
            val req = Request.Builder().url("$BASE_URL/").header("User-Agent", USER_AGENT).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val finalHost = resp.request.url.host
                val html = resp.body?.string().orEmpty()
                if (finalHost.contains("zeroid.appdoge.cn")) return null
                val csrf = csrfFromHtml(html).ifBlank { cachedCsrf }
                if (csrf.isBlank()) return null
                val probe = rawApiOnce("get_initial_data", emptyMap(), csrf) ?: return null
                if (!probe.success || probe.data == null) return null
                cachedCsrf = csrf
                buildSession(probe.data, csrf)
            }
        } catch (t: Throwable) {
            LogSystem.warn(TAG, "cookie session probe failed: ${redact(t.message)}")
            null
        }
    }

    private fun zeroIdLogin(username: String, password: String): Outcome<ZChatSession> {
        // 1. 跟随跳转到 ZeroID 登录页
        val getLogin = Request.Builder().url("$BASE_URL/login").header("User-Agent", USER_AGENT).build()
        val landingHtml: String
        val landingUrl: HttpUrl
        try {
            httpClient.newCall(getLogin).execute().use { resp ->
                if (!resp.isSuccessful) return Outcome.failure("打开 ZChat 登录页失败：HTTP ${resp.code}")
                landingHtml = resp.body?.string().orEmpty()
                landingUrl = resp.request.url
            }
        } catch (t: Throwable) {
            return Outcome.failure("连接 ZeroID 登录页网络失败：${t.javaClass.simpleName}: ${redact(t.message)}")
        }

        // 2. 找含 password 输入框的 form，提取其 action 与所有 hidden input
        val formMatch = Regex("""<form\b[^>]*>[\s\S]*?</form>""", RegexOption.IGNORE_CASE).findAll(landingHtml)
            .map { it.value }.firstOrNull { it.contains("name=\"password\"") || it.contains("name='password'") || it.contains("name=password") }
            ?: return Outcome.failure("在登录页（${landingUrl.host}）未找到密码登录表单，页面结构可能已变更。")
        val formTag = formMatch.takeWhile { it != '>' } + ">"
        val actionRaw = Regex("""action\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(formTag)?.groupValues?.get(1) ?: "index.php"
        val postUrl = landingUrl.resolve(unescapeHtml(actionRaw)) ?: landingUrl.resolve("index.php")
        ?: return Outcome.failure("无法解析 ZeroID 表单提交地址。")

        val bodyBuilder = FormBody.Builder()
        var sawCsrf = false
        val inputRe = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
        for (im in inputRe.findAll(formMatch)) {
            val tag = im.value
            val name = Regex("""name\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(tag)?.groupValues?.get(1) ?: continue
            val type = Regex("""type\s*=\s*["']?([a-zA-Z]+)""", RegexOption.IGNORE_CASE)
                .find(tag)?.groupValues?.get(1)?.lowercase() ?: "text"
            val value = Regex("""value\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
                .find(tag)?.groupValues?.get(1)?.let(::unescapeHtml) ?: ""
            when {
                type == "hidden" -> {
                    bodyBuilder.add(name, value)
                    if (name == "csrf") sawCsrf = true
                }
                name == "username" -> bodyBuilder.add("username", username)
                name == "password" -> bodyBuilder.add("password", password)
                name == "remember" -> bodyBuilder.add("remember", value.ifBlank { "1" })
            }
        }
        if (!sawCsrf) {
            return Outcome.failure("ZeroID 登录表单缺少 csrf 隐藏字段，已停止提交（保护账号不触发异常风控）。")
        }

        // 3. 提交账密（密码绝不进日志）
        val postRespText: String
        val postFinalUrl: HttpUrl
        try {
            val req = Request.Builder()
                .url(postUrl)
                .header("User-Agent", USER_AGENT)
                .header("Origin", "https://zeroid.appdoge.cn")
                .header("Referer", "https://zeroid.appdoge.cn/?app=zchat")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .post(bodyBuilder.build())
                .build()
            httpClient.newCall(req).execute().use { resp ->
                postFinalUrl = resp.request.url
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return Outcome.failure("ZeroID 登录提交失败：HTTP ${resp.code} ${redact(text.take(160))}")
                postRespText = text
            }
        } catch (t: Throwable) {
            return Outcome.failure("ZeroID 登录请求网络异常：${t.javaClass.simpleName}: ${redact(t.message)}")
        }

        val flashErr = flashErrorFromHtml(postRespText)
        if (flashErr.isNotBlank()) {
            LogSystem.warn(TAG, "zeroid login flash error: ${redact(flashErr)}")
            return Outcome.failure("ZeroID 登录被拒绝：${redact(flashErr)}（请核对用户名/邮箱与密码；若提示需新设备验证，请先在浏览器登录一次完成验证）")
        }
        val stillOnZeroId = postFinalUrl.host.contains("zeroid.appdoge.cn") ||
            (postRespText.contains("name=\"password\"") && postRespText.contains("form_action")) ||
            siteCsrfFromHtml(postRespText).isBlank()
        if (stillOnZeroId) {
            val hint = when {
                postRespText.contains("邮箱验证") || postRespText.contains("新设备") || postRespText.contains("设备验证") ->
                    "该账号在新设备登录需要邮箱验证码。请先用手机浏览器正常登录一次完成设备验证，或更换已验证设备会话后再试。"
                postRespText.contains("验证码") -> "登录页要求图形验证码，本工具不支持 OCR，请先在浏览器登录。"
                else -> extractLoginError(postRespText).ifBlank { "用户名或密码错误，或被 ZeroID 风控拦截。" }
            }
            LogSystem.warn(TAG, "zeroid login rejected: $hint (finalHost=${postFinalUrl.host})")
            return Outcome.failure("ZeroID 登录未成功：$hint")
        }

        // 4. 优先使用登录回调页已有的主站 CSRF（实测登录成功 302 回 https://zchat.appdoge.cn/ 已含 CSRF_TOKEN），提不到再 GET 主页
        var csrf = siteCsrfFromHtml(postRespText)
        if (csrf.isBlank()) {
            val homeHtml: String
            try {
                httpClient.newCall(
                    Request.Builder().url("$BASE_URL/").header("User-Agent", USER_AGENT)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8").build()
                ).execute().use { resp ->
                    if (!resp.isSuccessful) return Outcome.failure("登录后获取 ZChat 主页失败：HTTP ${resp.code}")
                    homeHtml = resp.body?.string().orEmpty()
                }
            } catch (t: Throwable) {
                return Outcome.failure("登录后读取 ZChat 主页网络失败：${redact(t.message)}")
            }
            csrf = siteCsrfFromHtml(homeHtml).ifBlank { csrfFromHtml(homeHtml) }
        }
        if (csrf.isBlank()) {
            return Outcome.failure("登录回调后未在 ZChat 主页提取到 CSRF_TOKEN（可能登录态未生效或被跳转）。")
        }
        cachedCsrf = csrf
        val init = rawApiOnce("get_initial_data", emptyMap(), csrf)
        if (init == null || !init.success || init.data == null) {
            return Outcome.failure("登录后 get_initial_data 失败：${redact(init?.msg ?: "网络异常")}")
        }
        val session = buildSession(init.data, csrf)
        lastWsToken = session.wsToken
        LogSystem.info(TAG, "ZChat login ok uid=${session.uid} user=${session.username}")
        return Outcome.success(session)
    }

    private fun extractLoginError(html: String): String {
        val patterns = listOf(
            """class=["'][^"']*(?:alert|error|err-msg|login-error|toast)[^"']*["'][^>]*>([\s\S]{2,200}?)</""",
            """showToast\(['"]([^'"]{2,120})['"]"""
        )
        for (p in patterns) {
            Regex(p, RegexOption.IGNORE_CASE).find(html)?.let { m ->
                val t = m.groupValues[1].replace(Regex("<[^>]+>"), "").trim()
                if (t.isNotBlank() && !t.contains("placeholder")) return redact(t).take(160)
            }
        }
        return ""
    }

    private fun buildSession(d: JSONObject, csrf: String): ZChatSession = ZChatSession(
        uid = d.opt("uid")?.toString().orEmpty(),
        username = d.optString("username", ""),
        csrfToken = csrf,
        wsUrl = d.optString("wsUrl", "").ifBlank { DEFAULT_WS_URL },
        wsToken = d.optString("wsToken", ""),
        dogeBalance = d.optLong("dogeBalance", 0L),
        muted = when (val m = d.opt("muted")) {
            is Boolean -> m
            is Number -> m.toInt() != 0
            is String -> m == "1" || m.equals("true", true)
            else -> false
        },
        muteUntil = d.opt("muteUntil")?.toString().orEmpty(),
        rawData = d
    )

    private class RawHttpResult(val status: Int, val finalHost: String, val isHtml: Boolean, val body: String)

    private fun rawHttpPost(url: String, formBody: FormBody? = null, multipart: MultipartBody? = null): RawHttpResult {
        val rb = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Origin", BASE_URL)
            .header("Referer", "$BASE_URL/")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
        when {
            formBody != null -> rb.post(formBody)
            multipart != null -> rb.post(multipart)
        }
        httpClient.newCall(rb.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val ct = resp.header("Content-Type").orEmpty().lowercase()
            val isHtml = ct.contains("text/html") || text.trimStart().startsWith("<!DOCTYPE", ignoreCase = true) || text.trimStart().startsWith("<html", ignoreCase = true)
            return RawHttpResult(resp.code, resp.request.url.host, isHtml, text)
        }
    }

    private fun parseApiResult(r: RawHttpResult): ApiResponse {
        if (r.isHtml) {
            val loginPage = r.finalHost.contains("zeroid.appdoge.cn") || (r.body.contains("name=\"password\"") && r.body.contains("form_action"))
            return ApiResponse(false, if (loginPage) "SESSION_EXPIRED" else "HTTP ${r.status} 返回非 JSON 页面", null, r.status, r.body.take(300))
        }
        val obj = runCatching { JSONObject(r.body) }.getOrNull()
            ?: return ApiResponse(false, "响应非 JSON（HTTP ${r.status}）：${r.body.take(120)}", null, r.status, r.body.take(200))
        val ok = when (val sv = obj.opt("success")) {
            is Boolean -> sv
            is Number -> sv.toInt() != 0
            is String -> sv == "true" || sv == "1"
            else -> false
        }
        val rawData = obj.opt("data")
        return ApiResponse(
            success = ok,
            msg = obj.optString("msg", ""),
            data = rawData as? JSONObject,
            httpCode = r.status,
            rawPreview = rawData?.toString().orEmpty().take(500),
            dataArray = rawData as? JSONArray
        )
    }

    private fun rawApiOnce(action: String, params: Map<String, String>, csrf: String): ApiResponse? {
        return try {
            val fb = FormBody.Builder().add("action", action).add("csrf_token", csrf)
            params.forEach { (k, v) -> fb.add(k, v) }
            parseApiResult(rawHttpPost("$BASE_URL/", formBody = fb.build()))
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            LogSystem.warn(TAG, "rawApiOnce $action io fail: ${redact(t.message)}")
            null
        }
    }

    private fun looksLoggedOut(r: ApiResponse): Boolean =
        r.httpCode == 401 || r.msg == "SESSION_EXPIRED" ||
            (!r.success && Regex("未登录|请先登录|登录已过期|登录失效|会话已过期|session.*expired", RegexOption.IGNORE_CASE).containsMatchIn(r.msg))

    /**
     * 调 ZChat HTTP action。
     * - [isWrite]=true：永不因网络异常、超时、登录失效重登后重放（防重复发送/重复扣积分）。
     * - [isWrite]=false：明确登录失效时重登一次并重试一次。
     */
    suspend fun callAction(
        action: String,
        params: Map<String, String>,
        isWrite: Boolean,
        username: String,
        password: String
    ): Outcome<ApiResponse> = withContext(Dispatchers.IO) {
        val s0 = when (val s = ensureSession(username, password)) {
            is Outcome.Success -> s.value
            is Outcome.Failure -> return@withContext Outcome.failure(s.reason)
        }
        val first: ApiResponse? = runCatching { rawHttpOnce(action, params, s0.csrfToken) }
            .getOrElse { t ->
                if (t is CancellationException) throw t
                null
            }
        if (first != null) {
            if (!looksLoggedOut(first)) {
                if (!first.success && first.msg.isNotBlank()) return@withContext Outcome.success(first)
                return@withContext Outcome.success(first)
            }
            if (isWrite) {
                return@withContext Outcome.failure(
                    "登录态在请求时已失效，本次写操作未重登、未重发（防止重复发送或重复扣积分）。请先调用 zchat_query 核实状态后再决定。服务端：${redact(first.msg)}"
                )
            }
            // 只读：强制重登一次并重试一次
            val s1 = when (val s = ensureSession(username, password, forceRelogin = true)) {
                is Outcome.Success -> s.value
                is Outcome.Failure -> return@withContext Outcome.failure("会话过期且重新登录失败：${s.reason}")
            }
            val retry = runCatching { rawHttpOnce(action, params, s1.csrfToken) }.getOrNull()
                ?: return@withContext Outcome.failure("重登后重试只读请求网络失败（action=$action）。")
            return@withContext Outcome.success(retry)
        }

        // 网络异常 / 超时：写操作绝不自动重试
        if (isWrite) {
            return@withContext Outcome.failure(
                "网络异常或超时，无法确认本次写操作（$action）是否已在服务端生效；为防重复发送/重复扣积分未自动重试。请先到 ZChat 客户端核实。"
            )
        }
        val retryRead = runCatching { rawHttpOnce(action, params, s0.csrfToken) }.getOrNull()
        if (retryRead != null) return@withContext Outcome.success(retryRead)
        Outcome.failure("网络请求失败（action=$action）：连接超时或服务器无响应，未返回结果。")
    }

    private fun rawHttpOnce(action: String, params: Map<String, String>, csrf: String): ApiResponse {
        val fb = FormBody.Builder().add("action", action).add("csrf_token", csrf)
        params.forEach { (k, v) -> fb.add(k, v) }
        return parseApiResult(rawHttpPost("$BASE_URL/", formBody = fb.build()))
    }

    /** 官方小程序多文件 multipart：files[] 与 paths[] 严格逐文件相邻交替。 */
    suspend fun callMiniAppMultipart(
        action: String,
        name: String,
        intro: String,
        kind: String,
        rid: String,
        files: List<Pair<String, File>>?, // null = 不带文件（metadata_only）；非空 = 按顺序相邻交替上传
        singleHtml: Boolean,
        username: String,
        password: String
    ): Outcome<ApiResponse> = withContext(Dispatchers.IO) {
        val s0 = when (val s = ensureSession(username, password)) {
            is Outcome.Success -> s.value
            is Outcome.Failure -> return@withContext Outcome.failure(s.reason)
        }
        try {
            val mb = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("action", action)
                .addFormDataPart("csrf_token", s0.csrfToken)
            if (action == "miniapp_update" && rid.isNotBlank()) mb.addFormDataPart("rid", rid)
            mb.addFormDataPart("name", name)
            mb.addFormDataPart("intro", intro)
            mb.addFormDataPart("kind", kind)
            if (files != null) {
                if (singleHtml) {
                    val f = files.firstOrNull()?.second
                    if (f != null) {
                        mb.addFormDataPart("file", "index.html", okhttp3.RequestBody.create("text/html; charset=utf-8".toMediaType(), f))
                    }
                } else {
                    val htmlType = "text/html; charset=utf-8".toMediaType()
                    val octet = "application/octet-stream".toMediaType()
                    for ((relPath, file) in files) {
                        val base = file.name
                        val mt = if (filenameIsText(filename = base)) htmlType else octet
                        mb.addFormDataPart("files[]", base, okhttp3.RequestBody.create(mt, file))
                        mb.addFormDataPart("paths[]", relPath)
                    }
                }
            }
            val r = parseApiResult(rawHttpPost("$BASE_URL/", multipart = mb.build()))
            if (looksLoggedOut(r)) {
                Outcome.failure("会话失效，本次小程序上传未完成且未重登重放（防止重复创建）：${redact(r.msg)}")
            } else {
                Outcome.success(r)
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Outcome.failure("小程序上传网络异常：${redact(t.message)}。无法确认服务端是否已创建/更新，未自动重试，请先用 my_miniapps 查询核实。")
        }
    }

    private fun filenameIsText(filename: String): Boolean =
        listOf("html", "htm", "css", "js", "json", "txt", "md", "svg").any { filename.endsWith(".$it", true) }

    /** 上传聊天图片（官方 form 模式：image_data=dataURL）。 */
    suspend fun uploadChatImage(
        isGroup: Boolean,
        targetId: String,
        imagePath: String,
        username: String,
        password: String
    ): Outcome<String> {
        val dataUrl = imageToJpegDataUrl(appContext, imagePath, maxSide = 1280, quality = 85)
            ?: return Outcome.failure("无法读取或压缩图片：$imagePath（支持本地文件路径或 content:// URI）")
        val action = if (isGroup) "upload_group_image" else "upload_private_image"
        val targetKey = if (isGroup) "group_id" else "receiver_id"
        return when (val r = callAction(action, mapOf(targetKey to targetId, "image_data" to dataUrl), isWrite = true, username = username, password = password)) {
            is Outcome.Success -> {
                val url = r.value.data?.optString("url").orEmpty()
                if (r.value.success && url.isNotBlank()) Outcome.success(url)
                else Outcome.failure("聊天图片上传失败：${redact(r.value.msg).ifBlank { "未返回 data.url" }}")
            }
            is Outcome.Failure -> Outcome.failure(r.reason)
        }
    }

    /**
     * 上传巨博图片（已用测试账号真机实测验证）：urlencoded 表单 `image_data=data:image/jpeg;base64,...`，
     * 返回 `data.url`（形如 `storage/jubo/<uid>/xxx.jpg` 的相对路径）。该相对路径原样回传给 jubo_post.images / jubo_comment.image 即可。
     * 写上传失败绝不自动重试或重登重放。
     */
    suspend fun uploadJuboImage(imagePath: String, username: String, password: String): Outcome<String> {
        val dataUrl = imageToJpegDataUrl(appContext, imagePath, maxSide = 1280, quality = 85)
            ?: return Outcome.failure("无法读取或压缩图片：$imagePath（支持本地文件路径或 content:// URI）")
        return when (val r = callAction("jubo_upload_image", mapOf("image_data" to dataUrl), isWrite = true, username = username, password = password)) {
            is Outcome.Failure -> Outcome.failure(r.reason)
            is Outcome.Success -> {
                val api = r.value
                val url = api.data?.optString("url").orEmpty().trim()
                if (api.success && url.isNotBlank()) Outcome.success(url)
                else Outcome.failure(
                    "巨博图片上传被服务端拒绝：${redact(api.msg).ifBlank { "未返回 data.url" }}" +
                        (api.data?.optString("msg")?.takeIf { it.isNotBlank() }?.let { "（data.msg=$it）" } ?: "")
                )
            }
        }
    }

    /**
     * 单次 WS 发消息并等匹配 client_seq 的 ack（12s 超时）。
     * 绝不重连、绝不重发；超时或 error 立即关闭连接并如实报错。
     */
    suspend fun sendWsMessage(
        session: ZChatSession,
        isGroup: Boolean,
        targetId: String,
        msgType: String,
        content: String
    ): Outcome<String> = withContext(Dispatchers.IO) {
        val token = session.wsToken.ifBlank {
            return@withContext Outcome.failure("get_initial_data 未返回 wsToken，无法建立 WebSocket 连接。")
        }
        lastWsToken = token
        val baseWs = session.wsUrl.trim().ifBlank { DEFAULT_WS_URL }
        val url = baseWs + (if ("?" in baseWs) "&token=" else "?token=") + java.net.URLEncoder.encode(token, "UTF-8")
        val seq = (System.currentTimeMillis() % 1_000_000_000L).toInt()
        val frame = JSONObject()
            .put("type", if (isGroup) "send_group" else "send_private")
            .put("msg_type", msgType)
            .put("content", content)
            .put("client_seq", seq)
        if (isGroup) putLooseId(frame, "group_id", targetId) else putLooseId(frame, "receiver_id", targetId)
        val frameText = frame.toString()

        val done = AtomicBoolean(false)
        var wsRef: WebSocket? = null

        val result = withTimeoutOrNull(12_000L) {
            suspendCancellableCoroutine<Outcome<String>> { cont ->
                fun completeOnce(o: Outcome<String>, closeWs: Boolean = true) {
                    if (done.compareAndSet(false, true)) {
                        if (closeWs) runCatching { wsRef?.close(1000, "done") }
                        cont.resume(o)
                    }
                }
                val listener = object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        // 官方 onopen 立即 flushQueue；此处只发一次，绝不进队列重发
                        val ok = webSocket.send(frameText)
                        if (!ok) completeOnce(Outcome.failure("WebSocket 发送队列已关闭，消息未发出（未重试）。"), false)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
                        val type = obj.optString("type", "")
                        when (type) {
                            "ack" -> {
                                val ackSeq = obj.opt("client_seq")?.toString().orEmpty()
                                if (ackSeq == seq.toString()) {
                                    val m = obj.optJSONObject("message")
                                    val msgId = obj.opt("msg_id")?.toString()
                                        ?: m?.opt("id")?.toString() ?: ""
                                    val created = m?.optString("created_at").orEmpty()
                                    completeOnce(
                                        Outcome.success(
                                            "已收到服务端 ack 回执：msg_id=$msgId" +
                                                (if (created.isNotBlank()) "，created_at=$created" else "") +
                                                "。${if (isGroup) "群消息" else "私聊消息"}（target=$targetId）已提交。"
                                        )
                                    )
                                }
                            }
                            "error" -> completeOnce(
                                Outcome.failure("服务端返回 error（发送失败）：${redact(obj.optString("msg").ifBlank { text.take(200) })}")
                            )
                            "session_kicked" -> completeOnce(
                                Outcome.failure("账号触发多端互踢或会话被吊销（session_kicked）：${redact(obj.optString("msg"))}。消息未确认送达，未重发。")
                            )
                            "banned" -> completeOnce(
                                Outcome.failure("账号已被封禁（banned）：${redact(obj.optString("msg"))}。消息未发送。")
                            )
                            "ping" -> runCatching { webSocket.send("{\"type\":\"pong\"}") }
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        completeOnce(
                            Outcome.failure(
                                "WebSocket 连接失败：${t.javaClass.simpleName}: ${redact(t.message)}" +
                                    (response?.let { "（HTTP ${it.code}）" } ?: "") + "。消息未确认送达，未自动重发。"
                            )
                        )
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (!done.get()) {
                            completeOnce(
                                Outcome.failure("WebSocket 在收到 ack 前关闭（code=$code, reason=${redact(reason)}），无法确认消息是否送达，未重发。"),
                                false
                            )
                        }
                    }
                }
                try {
                    val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
                    wsRef = wsClient.newWebSocket(req, listener)
                    cont.invokeOnCancellation {
                        done.compareAndSet(false, true)
                        runCatching { wsRef?.cancel() }
                    }
                } catch (t: Throwable) {
                    completeOnce(Outcome.failure("创建 WebSocket 异常：${redact(t.message)}"), false)
                }
            }
        }
        if (result == null) {
            runCatching { wsRef?.close(1000, "ack_timeout") }
            return@withContext Outcome.failure(
                "12 秒内未收到服务端 ack，无法确认消息是否已送达。已主动关闭 WebSocket 且绝不自动重发；" +
                    "请先在 ZChat 会话中核实消息是否出现，再决定是否重发。"
            )
        }
        result
    }

    private fun putLooseId(obj: JSONObject, key: String, value: String) {
        val asLong = value.trim().toLongOrNull()
        if (asLong != null) obj.put(key, asLong) else obj.put(key, value.trim())
    }

}

internal fun imageToJpegBytes(context: Context, pathOrUri: String, maxSide: Int, quality: Int): ByteArray? {
    return try {
        val input = if (pathOrUri.startsWith("content://", ignoreCase = true)) {
            context.contentResolver.openInputStream(Uri.parse(pathOrUri))
        } else {
            val f = File(pathOrUri)
            if (!f.exists() || !f.isFile) return null
            FileInputStream(f)
        } ?: return null
        val raw = input.use { it.readBytes() }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / (sample * 2) > maxSide * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return null
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
                .also { if (it !== bmp) bmp.recycle() }
        } else bmp
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        scaled.recycle()
        out.toByteArray()
    } catch (t: Throwable) {
        null
    }
}

internal fun imageToJpegDataUrl(context: Context, pathOrUri: String, maxSide: Int, quality: Int): String? {
    val bytes = imageToJpegBytes(context, pathOrUri, maxSide, quality) ?: return null
    return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
}
