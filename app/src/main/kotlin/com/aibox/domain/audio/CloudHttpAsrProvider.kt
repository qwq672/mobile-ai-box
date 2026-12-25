package com.aibox.domain.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.aibox.data.repo.CloudModelRepository
import com.aibox.domain.cloud.CloudErrorParser
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 云端 HTTP 语音识别（OpenAI `/audio/transcriptions` multipart 兼容协议）。
 *
 * 非流式工作方式：
 * 1. `startRecognition` 立即启动 [AudioRecord]（16kHz 单声道 PCM16）后台线程录音；
 * 2. `partialResults` Flow 挂起等待录音结束（`stop()` 或达到 `maxDurationSeconds`），封装 WAV 后上传；
 * 3. 识别成功后 emit 完整文本并结束 Flow；识别失败抛出携带 `diagnosticText()` 的异常给收集方捕获显示。
 *
 * 供应商细节：
 * - 硅基流动 `FunAudioLLM/SenseVoiceSmall`：multipart **只传 `file` + `model`**（传多余参数可能被拒）；
 * - OpenAI `whisper-1` / `gpt-4o-mini-transcribe`：传 `file` + `model` + `language`（2 位语言码）+ `response_format=json`。
 */
class CloudHttpAsrProvider(
    private val appContext: Context,
    private val voiceSettings: CloudVoiceSettings = CloudVoiceSettings(appContext),
    private val modelRepo: CloudModelRepository = CloudModelRepository(appContext)
) : AsrProvider {

    override val id: String = CloudVoiceSettings.CLOUD_ASR_ID
    override val displayName: String = "云端 HTTP 语音识别"
    override val supportedLanguages: List<String> = listOf("zh-CN", "en-US", "en-GB", "ja-JP", "ko-KR")
    override val isStreaming: Boolean = false
    override val requiresNetwork: Boolean = true

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    override fun isAvailable(): Boolean = true

    override suspend fun startRecognition(config: AsrConfig): Outcome<AsrSession> {
        val perm = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO)
        if (perm != PackageManager.PERMISSION_GRANTED) {
            return Outcome.failure("缺少麦克风录音权限（RECORD_AUDIO），请先在系统弹窗或系统设置中授予权限。")
        }
        val ep = when (val r = voiceSettings.resolveAsrEndpoint(modelRepo)) {
            is Outcome.Success -> r.value
            is Outcome.Failure -> return Outcome.failure(r.reason)
        }
        if (ep.apiKey.isBlank() && !ep.baseUrl.contains("127.0.0.1") && !ep.baseUrl.contains("localhost")) {
            return Outcome.failure("所选供应商「${ep.profileLabel}」未配置 API Key，无法调用云端语音识别。")
        }

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return Outcome.failure("当前设备不支持 16kHz 单声道录音配置（AudioRecord 初始化失败）。")

        val recorder = try {
            createRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate, minBuf * 2)
                ?: createRecorder(MediaRecorder.AudioSource.MIC, sampleRate, minBuf * 2)
                ?: return Outcome.failure("AudioRecord 初始化失败（状态非 INITIALIZED）")
        } catch (se: SecurityException) {
            return Outcome.failure("录音权限被系统拒绝（SecurityException），请检查麦克风权限。")
        }

        val recording = AtomicBoolean(true)
        val pcmDeferred = CompletableDeferred<ByteArray>()
        val callRef = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)

        val worker = Thread {
            val pcm = ByteArrayOutputStream()
            val buf = ByteArray(minBuf.coerceAtLeast(2048))
            val startedAt = System.currentTimeMillis()
            try {
                recorder.startRecording()
                while (recording.get()) {
                    val n = recorder.read(buf, 0, buf.size)
                    if (n > 0) pcm.write(buf, 0, n)
                    else if (n < 0) {
                        LogSystem.warn(TAG, "AudioRecord read error=$n")
                        break
                    }
                    if (System.currentTimeMillis() - startedAt >= config.maxDurationSeconds.coerceIn(5, 300) * 1000L) {
                        LogSystem.info(TAG, "ASR maxDuration reached, auto stopping")
                        break
                    }
                }
            } catch (t: Throwable) {
                LogSystem.error(TAG, "AudioRecord worker error: ${t.message}", t)
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                pcmDeferred.complete(pcm.toByteArray())
            }
        }.apply { name = "CloudHttpAsrRecorder"; isDaemon = true; start() }

        val stopOnce: () -> Unit = {
            if (recording.compareAndSet(true, false)) {
                runCatching {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
                }
                runCatching { worker.join(1500) }
            }
            callRef.get()?.let { runCatching { it.cancel() } }
            Unit
        }

        val sessionId = UUID.randomUUID().toString()
        val results: Flow<String> = flow {
            val pcm = try {
                pcmDeferred.await()
            } catch (t: Throwable) {
                if (t is CancellationException) {
                    recording.set(false)
                    runCatching { recorder.release() }
                }
                throw t
            }
            if (pcm.size < sampleRate / 4) { // 少于约 0.125 秒（PCM16 2 字节/采样）
                throw IllegalStateException("录音时长过短或未采集到声音（PCM ${pcm.size} 字节），请按住说话至少 1 秒后重试。")
            }
            val wav = wrapWav(pcm, sampleRate)
            val text = withContext(Dispatchers.IO) { transcribe(wav, ep, config.language, callRef) }
            emit(text)
        }

        return Outcome.success(
            AsrSession(
                sessionId = sessionId,
                providerId = id,
                config = config,
                partialResults = results,
                stop = stopOnce
            )
        )
    }

    private fun createRecorder(source: Int, sampleRate: Int, bufSize: Int): AudioRecord? {
        return try {
            val ar = AudioRecord(source, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)
            if (ar.state == AudioRecord.STATE_INITIALIZED) ar else {
                runCatching { ar.release() }
                null
            }
        } catch (t: Throwable) {
            null
        }
    }

    private fun transcribe(
        wav: ByteArray,
        ep: ResolvedVoiceEndpoint,
        language: String,
        callRef: java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>
    ): String {
        val url = ep.baseUrl.trimEnd('/') + "/audio/transcriptions"
        val fileBody = wav.toRequestBody("audio/wav".toMediaType())
        val mb = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.wav", fileBody)
            .addFormDataPart("model", ep.model)
        if (!ep.isSiliconFlow) {
            val lang = language.lowercase().take(2)
            if (lang.length == 2) mb.addFormDataPart("language", lang)
            mb.addFormDataPart("response_format", "json")
        }

        val rb = Request.Builder().url(url)
        if (ep.apiKey.isNotBlank()) rb.header("Authorization", "Bearer ${ep.apiKey}")
        rb.post(mb.build())

        val call = client.newCall(rb.build())
        callRef.set(call)
        try {
            call.execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val f = CloudErrorParser.fromHttpError(resp.code, raw, resp.headers, url, ep.model, ep.apiKey)
                    throw IllegalStateException(f.diagnosticText())
                }
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                val text = obj?.optString("text")?.trim().orEmpty()
                if (obj != null && text.isBlank() && obj.has("error")) {
                    throw IllegalStateException("云端 ASR 返回错误：$raw")
                }
                if (text.isNotBlank()) return text
                val fallback = raw.trim()
                if (obj == null && fallback.isNotBlank() && fallback.length < 4000) return fallback
                throw IllegalStateException("未识别到语音内容（可能环境太安静、说话时间过短或麦克风未采集到声音）。")
            }
        } catch (t: Throwable) {
            if (call.isCanceled() || t is CancellationException) throw CancellationException("已取消")
            if (t is IllegalStateException) throw t
            val f = CloudErrorParser.fromThrowable(t, url, ep.model, ep.apiKey)
            throw IllegalStateException(f.diagnosticText(), t)
        }
    }

    private fun wrapWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val totalLen = pcm.size + 36
        val buf = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(totalLen)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign.toShort())
        buf.putShort(bitsPerSample.toShort())
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(pcm.size)
        buf.put(pcm)
        return buf.array()
    }

    companion object {
        private const val TAG = "aibox.audio.asr.cloud"
    }
}
