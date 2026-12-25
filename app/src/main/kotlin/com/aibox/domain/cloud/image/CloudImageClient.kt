package com.aibox.domain.cloud.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import com.aibox.domain.cloud.CloudErrorParser
import com.aibox.domain.cloud.CloudRequestException
import com.aibox.domain.tool.builtin.ImageStore
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class ImageGenOutput(
    val paths: List<String>,
    val actualModel: String,
    val note: String = ""
)

/**
 * 云端生图 HTTP 客户端。
 *
 * - 文生图：OpenAI 兼容 `POST {baseUrl}/images/generations`（JSON）；
 * - 图生图：仅对白名单模型（`gpt-image-1*` / `dall-e-2`）走 `/images/edits` multipart；
 * - Agnes Image 2.5 / 2.1 Flash：同走 `/images/generations` JSON，参考图放 `extra_body.image`，
 *   `response_format` 绝不放顶层，`size` 用档位（`1K/2K/3K/4K`）+ `ratio`；5xx 可降级一次 2.1-flash；
 * - 非 2xx 统一走 [CloudErrorParser] 输出具体报错（标题 + providerMessage + 建议 + Request ID），不返回笼统失败。
 */
class CloudImageClient(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(240, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .callTimeout(300, TimeUnit.SECONDS)
        .build()

    @Volatile private var activeCall: Call? = null

    fun cancel() {
        runCatching { activeCall?.cancel() }
        activeCall = null
    }

    suspend fun generate(
        config: ResolvedImageConfig,
        prompt: String,
        ratio: String = config.ratio,
        sizeTier: String = config.sizeTier,
        referenceImages: List<String> = emptyList()
    ): Outcome<ImageGenOutput> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        try {
            if (config.baseUrl.isBlank() || config.model.isBlank()) {
                return@withContext Outcome.Failure("尚未配置默认生图接口（Base URL / 生图模型为空），请先在生图页或工具详情里配置默认生图模型。")
            }
            if (prompt.isBlank()) return@withContext Outcome.Failure("提示词（prompt）不能为空。")
            val hasRefs = referenceImages.isNotEmpty()
            if (hasRefs && !CloudImageSupport.supportsImg2Img(config.baseUrl, config.model)) {
                return@withContext Outcome.Failure(
                    "模型 ${config.model} 不在图生图参考图白名单内，不能带参考图。" +
                        "可换用 Agnes Image 2.5 Flash / gpt-image-1 / dall-e-2，或去掉参考图后做文生图。"
                )
            }
            if (config.apiKey.isBlank() && !config.baseUrl.contains("127.0.0.1") && !config.baseUrl.contains("localhost")) {
                return@withContext Outcome.Failure("当前生图来源未找到可用的 API Key，请在生图页检查所选供应商是否已填写 Key。")
            }

            val dataUris = if (hasRefs) {
                val list = referenceImages.mapNotNull { toDataUri(it) }
                if (list.isEmpty()) return@withContext Outcome.Failure("参考图读取失败或文件过大（请确认本地图片存在且小于 20MB）。")
                list
            } else emptyList()

            var modelUsed = config.model.trim()
            var note = ""
            var lastFailure: String? = null

            // 首轮（若 Agnes 2.5 5xx 或 extra_body 不兼容，下面分支处理降级）
            var attempt = executeOnce(config, modelUsed, prompt, ratio, sizeTier, dataUris, extraBodyImage = true)
            if (attempt.isFailure && dataUris.isNotEmpty() && CloudImageSupport.isAgnes(config.baseUrl, modelUsed)) {
                val f = attempt.failureText()
                if (f.contains("extra_body", true) || f.contains("image", true) || f.contains("400")) {
                    LogSystem.warn(TAG, "Agnes extra_body.image rejected, retry once with top-level image")
                    attempt = executeOnce(config, modelUsed, prompt, ratio, sizeTier, dataUris, extraBodyImage = false)
                    if (attempt.isSuccess) note = "上游未识别 extra_body.image，已回退顶层 image 参数成功生成"
                }
            }
            if (attempt.isFailure && modelUsed.contains("agnes-image-2.5", true)) {
                val httpCode = (attempt.exceptionOrNull() as? CloudRequestException)?.failure?.httpCode ?: 0
                if (httpCode in 500..599) {
                    modelUsed = "agnes-image-2.1-flash"
                    LogSystem.warn(TAG, "Agnes 2.5 5xx, fallback to 2.1-flash")
                    attempt = executeOnce(config, modelUsed, prompt, ratio, sizeTier, dataUris, extraBodyImage = true)
                    if (attempt.isSuccess) note = "2.5-flash 服务端异常，已自动降级到 agnes-image-2.1-flash 生成"
                }
            }

            if (attempt.isFailure) {
                lastFailure = attempt.failureText()
                return@withContext Outcome.Failure(lastFailure ?: "生图请求失败")
            }

            val bytesList = attempt.getOrThrow()
            coroutineContext.ensureActive()
            val saved = mutableListOf<String>()
            bytesList.forEachIndexed { idx, bytes ->
                val path = saveImageBytes(bytes, started + idx)
                if (path != null) saved += path
            }
            if (saved.isEmpty()) {
                return@withContext Outcome.Failure("生图接口返回成功，但图片下载或本地落盘失败（URL 可能已过期或网络中断）。")
            }
            Outcome.Success(ImageGenOutput(paths = saved, actualModel = modelUsed, note = note))
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            LogSystem.error(TAG, "generate failed: ${t.message}", t)
            Outcome.Failure("生图过程异常：${t.javaClass.simpleName}: ${t.message ?: "未知"}")
        }
    }

    private suspend fun executeOnce(
        config: ResolvedImageConfig,
        model: String,
        prompt: String,
        ratio: String,
        sizeTier: String,
        dataUris: List<String>,
        extraBodyImage: Boolean
    ): Result<List<ByteArray>> {
        val isAgnes = CloudImageSupport.isAgnes(config.baseUrl, model)
        val endpoint = config.baseUrl.trimEnd('/') + if (!isAgnes && dataUris.isNotEmpty()) "/images/edits" else "/images/generations"
        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/json")
        if (config.apiKey.isNotBlank()) reqBuilder.header("Authorization", "Bearer ${config.apiKey}")

        if (!isAgnes && dataUris.isNotEmpty()) {
            // OpenAI 兼容 multipart /images/edits（白名单模型）
            val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", model)
                .addFormDataPart("prompt", prompt)
                .addFormDataPart("size", mapPixelSize(model, ratio))
            dataUris.forEachIndexed { i, dataUri ->
                val bytes = Base64.decode(dataUri.substringAfter("base64,"), Base64.DEFAULT)
                val isJpg = dataUri.startsWith("data:image/jpeg")
                val field = if (model.lowercase().startsWith("dall-e-2")) "image" else "image[]"
                mp.addFormDataPart(field, "reference_$i.${if (isJpg) "jpg" else "png"}", bytes.toRequestBody((if (isJpg) "image/jpeg" else "image/png").toMediaType()))
            }
            reqBuilder.post(mp.build())
        } else {
            val json = buildJsonObject {
                put("model", model)
                put("prompt", prompt)
                if (isAgnes) {
                    val tier = sizeTier.uppercase().takeIf { it in listOf("1K", "2K", "3K", "4K") } ?: "1K"
                    put("size", tier)
                    val r = ratio.takeIf { it in listOf("1:1", "3:4", "4:3", "16:9", "9:16", "2:3", "3:2", "21:9") } ?: "1:1"
                    put("ratio", r)
                    if (dataUris.isNotEmpty()) {
                        if (extraBodyImage) {
                            putJsonObject("extra_body") {
                                putJsonArray("image") { dataUris.forEach { add(it) } }
                                put("response_format", "url")
                            }
                        } else {
                            putJsonArray("image") { dataUris.forEach { add(it) } }
                        }
                    }
                } else {
                    put("size", mapPixelSize(model, ratio))
                    put("n", 1)
                }
            }
            reqBuilder.post(json.toString().toRequestBody(JSON_MEDIA))
        }

        val call = client.newCall(reqBuilder.build())
        activeCall = call
        return try {
            val resp = call.execute()
            coroutineContext.ensureActive()
            val bodyStr = if (resp.headers["Content-Type"]?.contains("application/json") != false) {
                resp.body?.string().orEmpty()
            } else ""
            if (!resp.isSuccessful) {
                val raw = if (bodyStr.isNotBlank()) bodyStr else resp.body?.string().orEmpty()
                resp.close()
                val f = CloudErrorParser.fromHttpError(resp.code, raw, resp.headers, endpoint, model, config.apiKey)
                return Result.failure(CloudRequestException(f))
            }
            val root = runCatching { Json.parseToJsonElement(bodyStr).jsonObject }.getOrNull()
            if (root == null) {
                resp.close()
                return Result.failure(CloudRequestException(CloudErrorParser.fromThrowable(IOException("响应不是合法 JSON"), endpoint, model, config.apiKey)))
            }
            val errEl = root["error"]
            if (errEl != null && (errEl !is JsonObject || errEl.isNotEmpty())) {
                resp.close()
                return Result.failure(CloudRequestException(CloudErrorParser.fromStreamError(errEl, endpoint, model, config.apiKey, resp.code)))
            }
            val dataArr: JsonArray? = root["data"] as? JsonArray
            if (dataArr.isNullOrEmpty()) {
                val msg = root["message"]?.jsonPrimitive?.contentOrNull ?: root.toString().take(300)
                resp.close()
                val errObj = buildJsonObject { put("message", msg) }
                return Result.failure(CloudRequestException(CloudErrorParser.fromStreamError(errObj, endpoint, model, config.apiKey, 200)))
            }
            val results = mutableListOf<ByteArray>()
            for (el in dataArr) {
                val obj = el as? JsonObject ?: continue
                val b64 = obj["b64_json"]?.jsonPrimitive?.contentOrNull
                val url = obj["url"]?.jsonPrimitive?.contentOrNull
                when {
                    !b64.isNullOrBlank() -> results += Base64.decode(b64, Base64.DEFAULT)
                    !url.isNullOrBlank() -> downloadBytes(url)?.let { results += it }
                }
            }
            resp.close()
            if (results.isEmpty()) Result.failure(CloudRequestException(CloudErrorParser.fromThrowable(
                IOException("上游 data 中既没有可用 url 也没有 b64_json：${dataArr.toString().take(200)}"), endpoint, model, config.apiKey
            ))) else Result.success(results)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (call.isCanceled()) throw CancellationException("cancelled")
            if (t is CloudRequestException) Result.failure(t)
            else Result.failure(CloudRequestException(CloudErrorParser.fromThrowable(t, endpoint, model, config.apiKey), t))
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    private suspend fun downloadBytes(url: String): ByteArray? = suspendCancellableCoroutine { cont ->
        val req = Request.Builder().url(url).header("User-Agent", "AIBox-ImageGen/1.0").build()
        val call = client.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) {
                        cont.resumeWith(Result.failure(IOException("下载生成图失败 HTTP ${it.code}")))
                        return
                    }
                    val bytes = it.body?.bytes()
                    cont.resumeWith(Result.success(bytes))
                }
            }
        })
    }

    private fun saveImageBytes(bytes: ByteArray, stamp: Long): String? {
        if (bytes.size < 64) return null
        val ext = when {
            bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "png"
            bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"
            bytes.size >= 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "webp"
            else -> "png"
        }
        return runCatching {
            val dir = ImageStore(context).dir
            val f = File(dir, "gen_${stamp}_$ext") // 同毫秒可能多张：下面补随机后缀
            val file = if (f.exists()) File(dir, "gen_${stamp}_${(1000..9999).random()}.$ext") else f
            file.writeBytes(bytes)
            file.absolutePath
        }.getOrNull()
    }

    /** 把本地文件 / content URI 转为压缩后的 data URI（最长边 ≤1536，避免参考图 base64 超大）。 */
    private fun toDataUri(pathOrUri: String): String? {
        if (pathOrUri.startsWith("data:")) return pathOrUri
        return runCatching {
            val raw = if (pathOrUri.startsWith("content://")) {
                context.contentResolver.openInputStream(Uri.parse(pathOrUri))?.use { it.readBytes() }
            } else {
                File(pathOrUri).takeIf { it.exists() && it.length() < 20 * 1024 * 1024 }?.readBytes()
            } ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > 2048) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return raw.let { bytes ->
                val mime = if (pathOrUri.endsWith(".png", true)) "image/png" else "image/jpeg"
                "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
            val out = ByteArrayOutputStream()
            val resized = if (maxOf(bmp.width, bmp.height) > 1536) {
                val scale = 1536f / maxOf(bmp.width, bmp.height)
                Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
            } else bmp
            resized.compress(Bitmap.CompressFormat.JPEG, 88, out)
            "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    private fun mapPixelSize(model: String, ratio: String): String {
        val m = model.lowercase()
        if (m.startsWith("dall-e-2")) return "1024x1024"
        val landscape = ratio in setOf("4:3", "16:9", "3:2", "21:9")
        val portrait = ratio in setOf("3:4", "9:16", "2:3")
        if (m.startsWith("gpt-image")) {
            return when {
                landscape -> "1536x1024"
                portrait -> "1024x1536"
                else -> "1024x1024"
            }
        }
        if (m.startsWith("dall-e-3")) {
            return when {
                landscape -> "1792x1024"
                portrait -> "1024x1792"
                else -> "1024x1024"
            }
        }
        return when {
            landscape -> if (ratio == "16:9") "1280x720" else "1152x864"
            portrait -> if (ratio == "9:16") "720x1280" else "864x1152"
            else -> "1024x1024"
        }
    }

    private fun Result<List<ByteArray>>.failureText(): String {
        val e = exceptionOrNull()
        if (e is CloudRequestException) return e.failure.diagnosticText()
        return e?.message ?: "生图请求失败"
    }

    private companion object {
        const val TAG = "aibox.cloud.image"
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
