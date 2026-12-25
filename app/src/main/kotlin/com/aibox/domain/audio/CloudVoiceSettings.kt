package com.aibox.domain.audio

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aibox.data.repo.CloudModelProfile
import com.aibox.data.repo.CloudModelRepository
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.cloudVoiceDataStore by preferencesDataStore("cloud_voice_settings")

data class CloudVoiceState(
    val preferredTtsId: String = "system",
    val preferredAsrId: String = "system",
    val ttsProfileId: Long = 0L,
    val ttsModel: String = "",
    val ttsVoice: String = "",
    val asrProfileId: Long = 0L,
    val asrModel: String = ""
)

data class VoiceSourceOption(val id: Long, val label: String, val baseUrl: String, val providerId: String)

data class ResolvedVoiceEndpoint(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val isSiliconFlow: Boolean,
    val profileLabel: String
)

/**
 * 云端 TTS / ASR 首选引擎与模型/音色配置持久化（DataStore `cloud_voice_settings`）。
 *
 * Key 不在这里重复存：直接复用「模型」页已添加的 [CloudModelProfile] 中的 `apiKey` 与 `baseUrl`（AES-GCM 加密存储），
 * 因此只要用户在模型管理页加过 OpenAI 或硅基流动等 Key，就能直接在语音页选为云端音色/识别来源。
 */
class CloudVoiceSettings(private val context: Context) {

    companion object {
        const val SYSTEM_ID = "system"
        const val CLOUD_TTS_ID = "cloud_http_tts"
        const val CLOUD_ASR_ID = "cloud_http_asr"
        const val SILICON_TTS_MODEL = "FunAudioLLM/CosyVoice2-0.5B"
        const val SILICON_ASR_MODEL = "FunAudioLLM/SenseVoiceSmall"
    }

    private val kPrefTts = stringPreferencesKey("preferred_tts_id")
    private val kPrefAsr = stringPreferencesKey("preferred_asr_id")
    private val kTtsProfile = longPreferencesKey("tts_profile_id")
    private val kTtsModel = stringPreferencesKey("tts_model")
    private val kTtsVoice = stringPreferencesKey("tts_voice")
    private val kAsrProfile = longPreferencesKey("asr_profile_id")
    private val kAsrModel = stringPreferencesKey("asr_model")

    val flow: Flow<CloudVoiceState> = context.cloudVoiceDataStore.data.map { p ->
        CloudVoiceState(
            preferredTtsId = p[kPrefTts] ?: SYSTEM_ID,
            preferredAsrId = p[kPrefAsr] ?: SYSTEM_ID,
            ttsProfileId = p[kTtsProfile] ?: 0L,
            ttsModel = p[kTtsModel].orEmpty(),
            ttsVoice = p[kTtsVoice].orEmpty(),
            asrProfileId = p[kAsrProfile] ?: 0L,
            asrModel = p[kAsrModel].orEmpty()
        )
    }

    suspend fun snapshot(): CloudVoiceState = flow.first()

    suspend fun setPreferredTts(id: String) {
        context.cloudVoiceDataStore.edit { it[kPrefTts] = id }
    }

    suspend fun setPreferredAsr(id: String) {
        context.cloudVoiceDataStore.edit { it[kPrefAsr] = id }
    }

    suspend fun updateTts(profileId: Long? = null, model: String? = null, voice: String? = null) {
        context.cloudVoiceDataStore.edit { p ->
            if (profileId != null) p[kTtsProfile] = profileId
            if (model != null) p[kTtsModel] = model.trim()
            if (voice != null) p[kTtsVoice] = voice.trim()
        }
    }

    suspend fun updateAsr(profileId: Long? = null, model: String? = null) {
        context.cloudVoiceDataStore.edit { p ->
            if (profileId != null) p[kAsrProfile] = profileId
            if (model != null) p[kAsrModel] = model.trim()
        }
    }

    fun isSiliconHost(baseUrl: String): Boolean {
        val b = baseUrl.lowercase()
        return b.contains("siliconflow.cn") || b.contains("siliconflow.com")
    }

    suspend fun candidateSources(modelRepo: CloudModelRepository): List<VoiceSourceOption> =
        withContext(Dispatchers.IO) {
            modelRepo.list()
                .filter { it.apiKey.isNotBlank() || it.baseUrl.contains("127.0.0.1") || it.baseUrl.contains("localhost") }
                .distinctBy { "${it.providerId}|${it.baseUrl.trim().removeSuffix("/")}" }
                .map { p ->
                    VoiceSourceOption(
                        id = p.id,
                        label = "${p.displayProviderName.ifBlank { p.name }} · ${p.model}",
                        baseUrl = p.baseUrl,
                        providerId = p.providerId
                    )
                }
        }

    private suspend fun pickProfile(
        modelRepo: CloudModelRepository,
        profileId: Long
    ): CloudModelProfile? {
        val all = modelRepo.list().filter {
            it.apiKey.isNotBlank() || it.baseUrl.contains("127.0.0.1") || it.baseUrl.contains("localhost")
        }
        if (profileId > 0L) all.firstOrNull { it.id == profileId }?.let { return it }
        return all.firstOrNull { isSiliconHost(it.baseUrl) } ?: all.firstOrNull()
    }

    suspend fun resolveTtsEndpoint(modelRepo: CloudModelRepository): Outcome<ResolvedVoiceEndpoint> {
        val st = snapshot()
        val p = pickProfile(modelRepo, st.ttsProfileId)
            ?: return Outcome.failure(
                "未找到可用于云端 TTS 的供应商凭据。请先在「模型」页添加带 API Key 的 OpenAI 或硅基流动配置，然后在「语音合成」页选择它。"
            )
        val isSilicon = isSiliconHost(p.baseUrl)
        var model = st.ttsModel.ifBlank {
            if (isSilicon) SILICON_TTS_MODEL else "tts-1"
        }.trim()
        if (isSilicon && model in listOf("tts-1", "tts-1-hd", "gpt-4o-mini-tts")) model = SILICON_TTS_MODEL
        if (!isSilicon && model == SILICON_TTS_MODEL) model = "tts-1"
        return Outcome.success(
            ResolvedVoiceEndpoint(
                baseUrl = p.baseUrl.trim().removeSuffix("/"),
                apiKey = p.apiKey.trim(),
                model = model,
                isSiliconFlow = isSilicon,
                profileLabel = p.displayProviderName.ifBlank { p.name }
            )
        )
    }

    suspend fun resolveAsrEndpoint(modelRepo: CloudModelRepository): Outcome<ResolvedVoiceEndpoint> {
        val st = snapshot()
        val p = pickProfile(modelRepo, st.asrProfileId)
            ?: return Outcome.failure(
                "未找到可用于云端 ASR 的供应商凭据。请先在「模型」页添加带 API Key 的 OpenAI 或硅基流动配置，然后在「语音识别」页选择它。"
            )
        val isSilicon = isSiliconHost(p.baseUrl)
        var model = st.asrModel.ifBlank {
            if (isSilicon) SILICON_ASR_MODEL else "whisper-1"
        }.trim()
        if (isSilicon && model in listOf("whisper-1", "gpt-4o-mini-transcribe")) model = SILICON_ASR_MODEL
        if (!isSilicon && model == SILICON_ASR_MODEL) model = "whisper-1"
        return Outcome.success(
            ResolvedVoiceEndpoint(
                baseUrl = p.baseUrl.trim().removeSuffix("/"),
                apiKey = p.apiKey.trim(),
                model = model,
                isSiliconFlow = isSilicon,
                profileLabel = p.displayProviderName.ifBlank { p.name }
            )
        )
    }

    fun suggestedTtsModels(baseUrl: String, isSilicon: Boolean): List<String> =
        if (isSilicon || isSiliconHost(baseUrl)) listOf(SILICON_TTS_MODEL)
        else listOf("tts-1", "tts-1-hd", "gpt-4o-mini-tts")

    fun suggestedAsrModels(isSilicon: Boolean): List<String> =
        if (isSilicon) listOf(SILICON_ASR_MODEL)
        else listOf("whisper-1", "gpt-4o-mini-transcribe")

    fun defaultVoice(isSilicon: Boolean): String = if (isSilicon) "alex" else "alloy"

    /** 按当前 TTS 模型返回预置音色列表。 */
    fun presetVoicesForModel(model: String, isSilicon: Boolean): List<TtsVoice> {
        val siliconModel = isSilicon || model.contains("CosyVoice", ignoreCase = true)
        return if (siliconModel) {
            listOf(
                TtsVoice("alex", "alex（沉稳男声）", "zh-CN", "male", true),
                TtsVoice("benjamin", "benjamin（磁性男声）", "zh-CN", "male", true),
                TtsVoice("charles", "charles（阳光男声）", "zh-CN", "male", true),
                TtsVoice("david", "david（浑厚男声）", "zh-CN", "male", true),
                TtsVoice("anna", "anna（温柔女声）", "zh-CN", "female", true),
                TtsVoice("bella", "bella（甜美女声）", "zh-CN", "female", true),
                TtsVoice("claire", "claire（知性女声）", "zh-CN", "female", true),
                TtsVoice("diana", "diana（活力女声）", "zh-CN", "female", true)
            )
        } else {
            listOf(
                TtsVoice("alloy", "alloy（均衡中性）", "multi", null, true),
                TtsVoice("nova", "nova（清亮女声）", "multi", "female", true),
                TtsVoice("shimmer", "shimmer（柔和女声）", "multi", "female", true),
                TtsVoice("coral", "coral（温暖女声）", "multi", "female", true),
                TtsVoice("echo", "echo（年轻男声）", "multi", "male", true),
                TtsVoice("onyx", "onyx（低沉男声）", "multi", "male", true),
                TtsVoice("fable", "fable（叙事男声）", "multi", "male", true),
                TtsVoice("sage", "sage（沉稳女声）", "multi", "female", true)
            )
        }
    }
}
