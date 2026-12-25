package com.aibox.domain.audio

import android.content.Context
import android.media.MediaPlayer
import com.aibox.data.repo.CloudModelRepository
import com.aibox.domain.cloud.CloudErrorParser
import com.aibox.domain.cloud.CloudRequestException
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * 云端 HTTP 语音合成（OpenAI `/audio/speech` 兼容协议）。
 *
 * - 下载 mp3 到 `cacheDir/tts/` 后用 [MediaPlayer] 播放；进度桥接 [TtsProgress.Started] → [TtsProgress.Done] / [TtsProgress.Failed]；
 * - `stop()` 幂等：取消下载 Call、释放 MediaPlayer，并保证会话进度 Flow 收尾；
 * - 音色规则：
 *   - OpenAI：`tts-1` / `tts-1-hd` / `gpt-4o-mini-tts` + `alloy/nova/echo/fable/onyx/shimmer` 等；
 *   - 硅基流动 `FunAudioLLM/CosyVoice2-0.5B`：`voice` 必须带模型前缀 `FunAudioLLM/CosyVoice2-0.5B:alex`，未带冒号时自动拼接；
 * - 非 2xx 响应统一经 [CloudErrorParser] 转成含 HTTP 码、供应商 message、错误码的具体报错。
 */
class CloudHttpTtsProvider(
    private val appContext: Context,
    private val voiceSettings: CloudVoiceSettings = CloudVoiceSettings(appContext),
    private val modelRepo: CloudModelRepository = CloudModelRepository(appContext)
) : TtsProvider {

    override val id: String = CloudVoiceSettings.CLOUD_TTS_ID
    override val displayName: String = "云端 HTTP 语音合成"
    override val supportedLanguages: List<String> = listOf("zh-CN", "en-US", "en-GB", "ja-JP", "ko-KR")
    override val isStreaming: Boolean = false
    override val requiresNetwork: Boolean = true

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    override fun isAvailable(): Boolean = true

    override suspend fun listVoices(): List<TtsVoice> {
        val st = voiceSettings.snapshot()
        val model = st.ttsModel
        return voiceSettings.presetVoicesForModel(model, isSilicon = st.ttsModel.contains("CosyVoice", true))
    }

    override suspend fun startSynthesis(config: TtsConfig): Outcome<TtsSession> {
        val text = config.text.trim()
        if (text.isBlank()) return Outcome.failure("请输入要朗读的文本")
        if (text.length > 4096) {
            return Outcome.failure("云端 TTS 单次文本过长（${text.length} 字），OpenAI 兼容接口上限约 4096 字符，请分段合成。")
        }
        val ep = when (val r = voiceSettings.resolveTtsEndpoint(modelRepo)) {
            is Outcome.Success -> r.value
            is Outcome.Failure -> return Outcome.failure(r.reason)
        }
        if (ep.apiKey.isBlank() && !isLoopback(ep.baseUrl)) {
            return Outcome.failure("所选供应商「${ep.profileLabel}」未配置 API Key，无法调用云端语音合成。")
        }

        val st = voiceSettings.snapshot()
        val rawVoice = config.voiceId?.takeIf { it.isNotBlank() }
            ?: st.ttsVoice.ifBlank { voiceSettings.defaultVoice(ep.isSiliconFlow || ep.model.contains("CosyVoice", true)) }
        val isCosy = ep.model.contains("CosyVoice", ignoreCase = true) || ep.isSiliconFlow
        val voiceParam = if (isCosy && !rawVoice.contains(':')) "$ep.model:$rawVoice" else rawVoice
        val modelToUse = if (isCosy && rawVoice.contains(':') && rawVoice.substringBefore(':').isNotBlank()) {
            rawVoice.substringBefore(':')
        } else ep.model

        val sessionId = UUID.randomUUID().toString()
        val utteranceId = "cloud_tts_$sessionId"
        val stopped = AtomicBoolean(false)
        val callRef = AtomicReference<okhttp3.Call?>(null)
        val playerRef = AtomicReference<MediaPlayer?>(null)
        val activeCont = AtomicReference<CancellableContinuation<Unit>?>(null)

        val progress: Flow<TtsProgress> = flow {
            emit(TtsProgress.Started(utteranceId))
            var outFile: File? = null
            try {
                val bytes = withContext(Dispatchers.IO) {
                    downloadSpeech(ep, modelToUse, voiceParam, text, config.speechRate, callRef)
                }
                if (stopped.get()) {
                    emit(TtsProgress.Done(utteranceId, true))
                    return@flow
                }
                if (bytes.size < 64) {
                    emit(TtsProgress.Failed(utteranceId, "云端 TTS 返回的音频文件为空或过小（${bytes.size} 字节）"))
                    return@flow
                }
                val dir = File(appContext.cacheDir, "tts").apply { mkdirs() }
                val file = File(dir, "tts_${System.currentTimeMillis()}.mp3")
                file.writeBytes(bytes)
                outFile = file

                withContext(Dispatchers.Main) {
                    playFile(file, playerRef, activeCont, stopped)
                }
                if (stopped.get()) {
                    emit(TtsProgress.Done(utteranceId, true))
                } else {
                    emit(TtsProgress.Done(utteranceId, true))
                }
            } catch (ce: CancellationException) {
                runCatching { playerRef.get()?.let { if (it.isPlaying) it.stop(); it.release() } }
                playerRef.set(null)
                throw ce
            } catch (t: Throwable) {
                if (stopped.get()) {
                    emit(TtsProgress.Done(utteranceId, true))
                } else {
                    emit(TtsProgress.Failed(utteranceId, t.message ?: "云端语音播放异常"))
                }
            } finally {
                runCatching { outFile?.delete() }
            }
        }

        return Outcome.success(
            TtsSession(
                sessionId = sessionId,
                providerId = id,
                config = config,
                progress = progress,
                stop = {
                    if (stopped.compareAndSet(false, true)) {
                        runCatching { callRef.get()?.cancel() }
                        val p = playerRef.getAndSet(null)
                        runCatching { p?.let { if (it.isPlaying) it.stop(); it.release() } }
                        val cont = activeCont.getAndSet(null)
                        if (cont != null && cont.isActive) cont.resume(Unit)
                    }
                }
            )
        )
    }

    private fun isLoopback(baseUrl: String): Boolean =
        baseUrl.contains("127.0.0.1") || baseUrl.contains("localhost")

    private fun downloadSpeech(
        ep: com.aibox.domain.audio.ResolvedVoiceEndpoint,
        model: String,
        voice: String,
        text: String,
        speechRate: Float,
        callRef: AtomicReference<okhttp3.Call?>
    ): ByteArray {
        val url = ep.baseUrl.trimEnd('/') + "/audio/speech"
        val bodyJson = JSONObject()
            .put("model", model)
            .put("input", text)
            .put("voice", voice)
            .put("response_format", "mp3")
        val rate = speechRate.coerceIn(0.25f, 4.0f)
        if (kotlin.math.abs(rate - 1.0f) > 0.01f) bodyJson.put("speed", rate.toDouble())

        val rb = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "audio/mpeg, audio/*")
        if (ep.apiKey.isNotBlank()) rb.header("Authorization", "Bearer ${ep.apiKey}")
        rb.post(bodyJson.toString().toRequestBody("application/json".toMediaType()))

        val call = client.newCall(rb.build())
        callRef.set(call)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val raw = resp.body?.string().orEmpty()
                    val f = CloudErrorParser.fromHttpError(
                        httpCode = resp.code,
                        body = raw,
                        headers = resp.headers,
                        baseUrl = url,
                        model = model,
                        apiKey = ep.apiKey
                    )
                    throw CloudRequestException(f)
                }
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                return bytes
            }
        } catch (t: Throwable) {
            if (call.isCanceled() || t is CancellationException) throw CancellationException("cancelled")
            if (t is CloudRequestException) throw t
            val f = CloudErrorParser.fromThrowable(t, url, model, ep.apiKey)
            throw CloudRequestException(f, t)
        }
    }

    private suspend fun playFile(
        file: File,
        playerRef: AtomicReference<MediaPlayer?>,
        activeCont: AtomicReference<CancellableContinuation<Unit>?>,
        stopped: AtomicBoolean
    ) = suspendCancellableCoroutine<Unit> { cont ->
        val mp = MediaPlayer()
        playerRef.set(mp)
        activeCont.set(cont)
        var finished = false
        fun finishOk() {
            if (finished) return
            finished = true
            runCatching { mp.release() }
            playerRef.compareAndSet(mp, null)
            activeCont.compareAndSet(cont, null)
            if (cont.isActive) cont.resume(Unit)
        }
        try {
            mp.setDataSource(file.absolutePath)
            mp.setOnPreparedListener { player -> player.start() }
            mp.setOnCompletionListener { finishOk() }
            mp.setOnErrorListener { _, what, extra ->
                if (!finished) {
                    finished = true
                    runCatching { mp.release() }
                    playerRef.compareAndSet(mp, null)
                    activeCont.compareAndSet(cont, null)
                    if (cont.isActive && !stopped.get()) {
                        cont.resumeWith(Result.failure(IllegalStateException("音频播放解码失败（MediaPlayer what=$what, extra=$extra）")))
                    } else if (cont.isActive) {
                        cont.resume(Unit)
                    }
                }
                true
            }
            cont.invokeOnCancellation {
                runCatching { mp.release() }
                playerRef.compareAndSet(mp, null)
                activeCont.compareAndSet(cont, null)
            }
            mp.prepareAsync()
        } catch (t: Throwable) {
            runCatching { mp.release() }
            if (cont.isActive) cont.resumeWith(Result.failure(t))
        }
    }

    companion object {
        private const val TAG = "aibox.audio.tts.cloud"
    }
}
