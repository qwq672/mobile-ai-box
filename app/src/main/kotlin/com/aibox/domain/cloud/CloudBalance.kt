package com.aibox.domain.cloud

import com.aibox.util.log.LogSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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
 * 供应商余额查询（只读，失败静默降级为 null，绝不影响对话）。
 *
 * - DeepSeek：`GET https://api.deepseek.com/user/balance`（注意在 `/v1` 之外），
 *   解析 `is_available` + `balance_infos[0].total_balance`。
 * - OpenRouter：`GET {base}/auth/key`，解析 `data.limit` / `data.usage`。
 * - 其余供应商：尝试 `{base}/user/balance` 通用格式，取 `balance`/`data.balance` 等。
 *
 * 不做 OAuth、不代管 Key、不缓存——每次由用户手动触发「刷新余额」，避免后台常驻请求。
 */
object CloudBalance {

    /** 余额结果：一行摘要 + 是否可用。 */
    data class Balance(
        val available: Boolean,
        val summary: String
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private const val TAG = "aibox.cloud.balance"

    /**
     * 查询余额。
     * @param profileId 供应商 id（决定端点形态）
     * @param baseUrl 用户填写的 baseUrl
     * @param apiKey 明文 Key（调用方已从仓库解密）
     * @return 成功返回 [Balance]；不支持/失败返回 null，由 UI 显示「该供应商暂不支持余额查询」。
     */
    suspend fun query(profileId: String, baseUrl: String, apiKey: String): Balance? =
        withContext(Dispatchers.IO) {
            val url = when (profileId) {
                "deepseek" -> deepSeekBalanceUrl(baseUrl)
                "openrouter" -> baseUrl.trim().trimEnd('/') + "/auth/key"
                else -> baseUrl.trim().trimEnd('/') + "/user/balance"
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
                    LogSystem.warn(TAG, "balance HTTP ${response.code} for $profileId")
                    return@withContext null
                }
                parse(profileId, text)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                LogSystem.warn(TAG, "balance query failed for $profileId: ${t.message}")
                null
            }
        }

    /** DeepSeek 余额端点在域名根，不在 /v1 下。 */
    private fun deepSeekBalanceUrl(base: String): String {
        val trimmed = base.trim().trimEnd('/')
        val root = if (trimmed.endsWith("/v1")) trimmed.removeSuffix("/v1")
        else if (trimmed.endsWith("/v1/")) trimmed.removeSuffix("/v1/").trimEnd('/')
        else trimmed
        return "$root/user/balance"
    }

    private fun parse(profileId: String, text: String): Balance? {
        val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        return when (profileId) {
            "deepseek" -> parseDeepSeek(root)
            "openrouter" -> parseOpenRouter(root)
            else -> parseGeneric(root)
        }
    }

    private fun parseDeepSeek(root: JsonObject): Balance? {
        val available = (root["is_available"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: true
        val infos = root["balance_infos"] as? kotlinx.serialization.json.JsonArray
        val first = infos?.firstOrNull() as? JsonObject
        val total = (first?.get("total_balance") as? JsonPrimitive)?.contentOrNull
            ?: (root["balance"] as? JsonPrimitive)?.contentOrNull
            ?: return null
        val currency = (first?.get("currency") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val unit = if (currency.isBlank()) "" else " $currency"
        return Balance(
            available = available && (total.toDoubleOrNull() ?: 0.0) > 0.0,
            summary = if (available) "余额 $total$unit" else "余额不足（$total$unit）"
        )
    }

    private fun parseOpenRouter(root: JsonObject): Balance? {
        val data = root["data"] as? JsonObject ?: return null
        val limit = (data["limit"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return null
        val usage = (data["usage"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
        val remain = limit - usage
        val limitText = String.format("%.2f", limit)
        val remainText = String.format("%.2f", remain)
        return Balance(
            available = remain > 0.0,
            summary = if (remain > 0.0) "余额 \$$remainText（额度 \$$limitText）"
            else "额度已用完（\$$limitText）"
        )
    }

    private fun parseGeneric(root: JsonObject): Balance? {
        val data = (root["data"] as? JsonObject) ?: root
        val value = (data["balance"] as? JsonPrimitive)?.contentOrNull
            ?: (data["total_balance"] as? JsonPrimitive)?.contentOrNull
            ?: (data["remaining"] as? JsonPrimitive)?.contentOrNull
            ?: return null
        return Balance(available = true, summary = "余额 $value")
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
