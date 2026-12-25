package com.aibox.domain.cloud

import com.aibox.util.log.LogSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 供应商余额查询（只读，失败不影响对话）。
 *
 * 重做动机（模型页共识 §6）：旧实现只按 providerId 猜端点，旧配置 providerId=custom
 * 但显示 DeepSeek 时会拼成 /v1/user/balance（404），再被糊成"暂不支持"。
 * 现在按"余额适配器"逐家处理，识别顺序：
 *   显式 balancePath → providerId → providerName → baseUrl host → 默认不支持。
 *
 * 官方文档核实（2026-12-12）：
 * - DeepSeek  GET {root}/user/balance        is_available + balance_infos[].total_balance
 * - OpenRouter GET {base}/api/v1/key          data.limit_remaining（旧 /auth/key 仍可用）
 * - Kimi      GET {base}/v1/users/me/balance  code==0 && status==true, data.available_balance
 * - Silicon   GET {base}/v1/user/info         code==20000, data.balance/chargeBalance/totalBalance
 * - OpenAI/Anthropic/智谱/百炼/Ollama 普通 Key 无余额接口 → 明确"需在控制台查看"
 */
object CloudBalance {

    /** 失败原因，UI 据此给可操作提示，不再一律糊成"不支持"。 */
    enum class Reason {
        OK, UNSUPPORTED, HTTP_401, HTTP_402, HTTP_404, HTTP_OTHER,
        TIMEOUT, PARSE, NETWORK
    }

    data class Balance(
        val available: Boolean,
        val summary: String,
        val reason: Reason = Reason.OK,
        /** 具体诊断原因（HTTP 码 / 供应商 message / 网络异常说明），非空时优先展示。 */
        val detail: String = "",
        /** 数值化余额（可用于低额阈值比较）；解析不到为 null。 */
        val amount: Double? = null,
        /** 币种代码（CNY / USD / …）或符号。 */
        val currency: String = ""
    ) {
        /** 低额提醒展示用的短文本（带币种符号）。 */
        fun shortAmountText(): String? {
            val a = amount ?: return null
            val sym = when (currency.uppercase()) {
                "CNY", "RMB", "¥", "" -> "¥"
                "USD", "$" -> "$"
                else -> "$currency "
            }
            return sym + String.format(java.util.Locale.US, "%.2f", a)
        }
        /** 给用户的一句话提示（区分原因并附具体报错）。 */
        val hint: String
            get() {
                if (reason == Reason.OK) return summary
                if (detail.isNotBlank()) return detail
                return when (reason) {
                    Reason.HTTP_401 -> "API Key 无效或与平台不匹配（如国内/国际站 Key 不互通）"
                    Reason.HTTP_402 -> "账户余额或额度不足"
                    Reason.HTTP_404 -> "该供应商未提供余额端点（HTTP 404）"
                    Reason.TIMEOUT -> "查询余额网络超时，请重试"
                    Reason.NETWORK -> "网络不可达，请检查网络或代理"
                    Reason.PARSE -> "接口返回格式无法识别（非预期 JSON）"
                    Reason.UNSUPPORTED -> "该供应商需在控制台查看余额"
                    Reason.OK -> summary
                    Reason.HTTP_OTHER -> "余额查询失败"
                }
            }
    }

    private sealed interface Adapter {
        /** 端点；null 表示明确不支持（不发起请求）。 */
        fun endpoint(baseUrl: String, balancePath: String): String?
        fun parse(root: JsonObject): Balance?
    }

    private object DeepSeek : Adapter {
        override fun endpoint(baseUrl: String, balancePath: String): String {
            val t = baseUrl.trim().trimEnd('/')
            val root = if (t.endsWith("/v1")) t.removeSuffix("/v1").trimEnd('/') else t
            return "$root/user/balance"
        }
        override fun parse(root: JsonObject): Balance? {
            val available = (root["is_available"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: true
            val infos = root["balance_infos"] as? JsonArray
            val first = infos?.firstOrNull() as? JsonObject
            val total = (first?.get("total_balance") as? JsonPrimitive)?.contentOrNull
                ?: (root["balance"] as? JsonPrimitive)?.contentOrNull ?: return null
            val currency = (first?.get("currency") as? JsonPrimitive)?.contentOrNull.orEmpty()
            val unit = if (currency.isBlank()) "" else " $currency"
            val num = total.toDoubleOrNull()
            val ok = available && (num ?: 0.0) > 0.0
            return Balance(ok, if (ok) "余额 $total$unit" else "余额不足（$total$unit）", amount = num, currency = currency.ifBlank { "CNY" })
        }
    }

    private object OpenRouter : Adapter {
        override fun endpoint(baseUrl: String, balancePath: String): String {
            val t = baseUrl.trim().trimEnd('/')
            val base = if (t.endsWith("/api/v1")) t else if (t.endsWith("/v1")) t.removeSuffix("/v1").trimEnd('/') + "/api/v1" else "$t/api/v1"
            return "$base/key"
        }
        override fun parse(root: JsonObject): Balance? {
            val data = root["data"] as? JsonObject ?: return null
            // 优先官方 limit_remaining；回退 limit-usage
            val remaining = (data["limit_remaining"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                ?: run {
                    val limit = (data["limit"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return null
                    val usage = (data["usage"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
                    limit - usage
                }
            val total = (data["limit"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: remaining
            val ok = remaining > 0.0
            return Balance(
                ok,
                if (ok) "余额 $${"%.2f".format(remaining)}（额度 $${"%.2f".format(total)}）"
                else "额度已用完（$${"%.2f".format(total)}）",
                amount = remaining,
                currency = "USD"
            )
        }
    }

    private object Moonshot : Adapter {
        override fun endpoint(baseUrl: String, balancePath: String): String {
            val t = baseUrl.trim().trimEnd('/')
            val base = if (t.endsWith("/v1")) t else "$t/v1"
            return "$base/users/me/balance"
        }
        override fun parse(root: JsonObject): Balance? {
            val code = (root["code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: -1
            val status = (root["status"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            if (code != 0 || !status) return null
            val data = root["data"] as? JsonObject ?: return null
            val v = (data["available_balance"] as? JsonPrimitive)?.contentOrNull ?: return null
            val num = v.toDoubleOrNull()
            val ok = (num ?: 0.0) > 0.0
            return Balance(ok, if (ok) "余额 ¥$v" else "余额不足（¥$v）", amount = num, currency = "CNY")
        }
    }

    private object SiliconFlow : Adapter {
        override fun endpoint(baseUrl: String, balancePath: String): String {
            val t = baseUrl.trim().trimEnd('/')
            val base = if (t.endsWith("/v1")) t else "$t/v1"
            return "$base/user/info"
        }
        override fun parse(root: JsonObject): Balance? {
            val code = (root["code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: -1
            if (code != 20000) return null
            val data = root["data"] as? JsonObject ?: return null
            val v = (data["balance"] as? JsonPrimitive)?.contentOrNull
                ?: (data["totalBalance"] as? JsonPrimitive)?.contentOrNull
                ?: (data["chargeBalance"] as? JsonPrimitive)?.contentOrNull ?: return null
            val num = v.toDoubleOrNull()
            val ok = (num ?: 0.0) > 0.0
            return Balance(ok, if (ok) "余额 ¥$v" else "余额不足（¥$v）", amount = num, currency = "CNY")
        }
    }

    /** 用户自定义余额路径：相对 baseUrl，取 data.balance / balance 等通用字段。 */
    private object Custom : Adapter {
        override fun endpoint(baseUrl: String, balancePath: String): String? {
            if (balancePath.isBlank()) return null
            val t = baseUrl.trim().trimEnd('/')
            return if (balancePath.startsWith("http")) balancePath else t + balancePath
        }
        override fun parse(root: JsonObject): Balance? {
            val data = root["data"] as? JsonObject ?: root
            val v = (data["balance"] as? JsonPrimitive)?.contentOrNull
                ?: (data["total_balance"] as? JsonPrimitive)?.contentOrNull
                ?: (data["available_balance"] as? JsonPrimitive)?.contentOrNull
                ?: (data["remaining"] as? JsonPrimitive)?.contentOrNull ?: return null
            val num = v.toDoubleOrNull()
            val ok = (num ?: 0.0) > 0.0
            return Balance(ok, if (ok) "余额 $v" else "余额不足（$v）", amount = num, currency = "CNY")
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private const val TAG = "aibox.cloud.balance"

    /**
     * 查询余额。签名保持向后兼容（只传前三参数即可）。
     *
     * @param profileId  providerId
     * @param providerName 显示名（用于 custom 时兜底识别）
     * @param balancePath 显式余额路径（CloudModelProfile.balancePath 持久化后传入）
     */
    suspend fun query(
        profileId: String,
        baseUrl: String,
        apiKey: String,
        providerName: String = "",
        balancePath: String = ""
    ): Balance? = withContext(Dispatchers.IO) {
        val id = profileId.lowercase()
        val nm = providerName.lowercase()
        val host = runCatching { java.net.URI(baseUrl).host?.lowercase() ?: "" }.getOrDefault("")

        // 识别顺序：内置 id/name/host 适配器优先（避免预设持久化的 balancePath 把内置适配器挤成通用 Custom），
        // 内置都不命中但填了 balancePath 时走 Custom 通用解析。
        val adapter: Adapter? = when {
            id == "deepseek" || nm.contains("deepseek") || host.contains("deepseek") -> DeepSeek
            id == "openrouter" || nm.contains("openrouter") || host.contains("openrouter") -> OpenRouter
            id == "moonshot" || id == "kimi" || nm.contains("kimi") || nm.contains("moonshot") || host.contains("moonshot") -> Moonshot
            id == "siliconflow" || nm.contains("硅基") || nm.contains("siliconflow") || host.contains("siliconflow") -> SiliconFlow
            balancePath.isNotBlank() -> Custom
            else -> null
        }
        if (adapter == null) {
            LogSystem.info(TAG, "no balance adapter for id=$id name=$nm host=$host")
            return@withContext Balance(false, "需在控制台查看余额", Reason.UNSUPPORTED)
        }
        val url = adapter.endpoint(baseUrl, balancePath)
        if (url == null) {
            return@withContext Balance(false, "需在控制台查看余额", Reason.UNSUPPORTED)
        }
        try {
            val req = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json")
                .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                .build()
            val response = client.newCall(req).await()
            val text = try {
                response.body?.string().orEmpty()
            } finally {
                runCatching { response.close() }
            }
            if (!response.isSuccessful) {
                val reason = when (response.code) {
                    401 -> Reason.HTTP_401
                    402 -> Reason.HTTP_402
                    404 -> Reason.HTTP_404
                    else -> Reason.HTTP_OTHER
                }
                LogSystem.warn(TAG, "balance HTTP ${response.code} for $id @ $url")
                val parsed = runCatching { CloudErrorParser.fromHttpError(response.code, text, response.headers, url, "") }.getOrNull()
                val detailText = buildString {
                    append("HTTP ${response.code}")
                    parsed?.providerMessage?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it.take(120)) }
                }
                return@withContext Balance(false, detailText, reason, detailText)
            }
            val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            if (root == null) {
                return@withContext Balance(false, "返回格式无法识别", Reason.PARSE, "返回非 JSON：${text.take(80)}")
            }
            adapter.parse(root) ?: Balance(false, "返回格式无法识别", Reason.PARSE, "接口返回结构不含余额字段：${text.take(80)}")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val f = CloudErrorParser.fromThrowable(t, url, "")
            val reason = if (f.kind == com.aibox.data.model.FailureInfo.Kind.TIMEOUT) Reason.TIMEOUT else Reason.NETWORK
            LogSystem.warn(TAG, "balance query failed for $id: ${t.message}")
            val detailText = if (f.kind == com.aibox.data.model.FailureInfo.Kind.NO_NETWORK)
                "无法连接 ${f.host}（DNS 解析失败或网络不可达）"
            else "${f.title}${if (f.providerMessage.isNotBlank()) "：${f.providerMessage.take(80)}" else ""}"
            Balance(false, detailText, reason, detailText)
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else runCatching { response.close() }
            }
        })
        cont.invokeOnCancellation { runCatching { cancel() } }
    }
}
