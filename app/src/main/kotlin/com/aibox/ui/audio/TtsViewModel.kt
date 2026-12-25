package com.aibox.ui.audio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aibox.AIBoxApp
import com.aibox.data.repo.CloudModelRepository
import com.aibox.domain.audio.AudioProviderRegistry
import com.aibox.domain.audio.CloudVoiceSettings
import com.aibox.domain.audio.TtsConfig
import com.aibox.domain.audio.TtsProgress
import com.aibox.domain.audio.TtsSession
import com.aibox.domain.audio.TtsVoice
import com.aibox.domain.audio.VoiceSourceOption
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 语音合成页 ViewModel（D2 + v24 云端 HTTP TTS）。
 *
 * - [play] 使用当前下拉选中的 [UiState.providerId] 对应引擎（修复旧版写死 `getDefaultTtsProvider()` 的 bug）；
 * - 支持选择首选引擎并持久化（同步 `AudioProviderRegistry.preferredTtsId`，聊天朗读同步生效）；
 * - 云端模式支持选择来源供应商 profile、TTS 模型、预置音色与音色试听；试听与正式播放共用 `TtsSession` 进度模型。
 */
class TtsViewModel(
    private val registry: AudioProviderRegistry,
    private val voiceSettings: CloudVoiceSettings = AIBoxApp.instance.container.cloudVoiceSettings,
    private val modelRepo: CloudModelRepository = AIBoxApp.instance.container.cloudModelRepository
) : ViewModel() {

    data class ProviderOption(val id: String, val displayName: String, val available: Boolean)

    data class UiState(
        val providerId: String = "",
        val text: String = "",
        val language: String = "zh-CN",
        val speechRate: Float = 1.0f,
        val pitch: Float = 1.0f,
        val isPlaying: Boolean = false,
        val available: Boolean = true,
        val error: String? = null,
        val voices: List<TtsVoice> = emptyList(),
        val voiceId: String = "",
        val cloudProfileId: Long = 0L,
        val cloudModel: String = "",
        val cloudSources: List<VoiceSourceOption> = emptyList(),
        val suggestedModels: List<String> = listOf("tts-1", "tts-1-hd", "gpt-4o-mini-tts")
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val _providers = MutableStateFlow<List<ProviderOption>>(emptyList())
    val providers: StateFlow<List<ProviderOption>> = _providers.asStateFlow()

    private var session: TtsSession? = null
    private var collectJob: Job? = null

    init {
        val list = registry.listTtsProviders().map { ProviderOption(it.id, it.displayName, it.isAvailable()) }
        _providers.value = list
        val p = registry.getDefaultTtsProvider()
        if (p != null) {
            _ui.value = _ui.value.copy(providerId = p.id, available = p.isAvailable())
        } else {
            _ui.value = _ui.value.copy(available = false, error = "无可用 TTS 提供者")
        }
        viewModelScope.launch {
            val st = voiceSettings.snapshot()
            val sources = voiceSettings.candidateSources(modelRepo)
            val ep = voiceSettings.resolveTtsEndpoint(modelRepo).getOrNull()
            val isSilicon = ep?.isSiliconFlow ?: (st.ttsModel.contains("CosyVoice", true))
            val model = st.ttsModel.ifBlank { ep?.model.orEmpty() }
            val voices = p?.listVoices()?.takeIf { it.isNotEmpty() && p.id != CloudVoiceSettings.CLOUD_TTS_ID }
                ?: voiceSettings.presetVoicesForModel(model, isSilicon)
            _ui.value = _ui.value.copy(
                cloudProfileId = st.ttsProfileId,
                cloudModel = model,
                cloudSources = sources,
                voiceId = st.ttsVoice.ifBlank { voiceSettings.defaultVoice(isSilicon) },
                voices = if (_ui.value.providerId == CloudVoiceSettings.CLOUD_TTS_ID) {
                    voiceSettings.presetVoicesForModel(model, isSilicon)
                } else voices,
                suggestedModels = voiceSettings.suggestedTtsModels(ep?.baseUrl.orEmpty(), isSilicon)
            )
        }
    }

    fun selectProvider(id: String) {
        stop()
        val p = registry.getTtsProvider(id)
        registry.preferredTtsId = id
        viewModelScope.launch { voiceSettings.setPreferredTts(id) }
        _ui.value = _ui.value.copy(
            providerId = id,
            available = p?.isAvailable() ?: false,
            isPlaying = false,
            error = null
        )
        viewModelScope.launch {
            if (id == CloudVoiceSettings.CLOUD_TTS_ID) {
                val st = voiceSettings.snapshot()
                val model = _ui.value.cloudModel.ifBlank { st.ttsModel.ifBlank { "tts-1" } }
                val isSilicon = model.contains("CosyVoice", true)
                val voices = voiceSettings.presetVoicesForModel(model, isSilicon)
                val v = _ui.value.voiceId.takeIf { sel -> voices.any { it.id == sel } }
                    ?: voiceSettings.defaultVoice(isSilicon)
                voiceSettings.updateTts(model = model, voice = v)
                _ui.value = _ui.value.copy(voices = voices, voiceId = v)
            } else {
                val voices = runCatching { p?.listVoices().orEmpty() }.getOrDefault(emptyList())
                _ui.value = _ui.value.copy(voices = voices)
            }
        }
    }

    fun selectVoice(voiceId: String) {
        _ui.value = _ui.value.copy(voiceId = voiceId)
        if (_ui.value.providerId == CloudVoiceSettings.CLOUD_TTS_ID) {
            viewModelScope.launch { voiceSettings.updateTts(voice = voiceId) }
        }
    }

    fun selectCloudProfile(profileId: Long) {
        viewModelScope.launch {
            val profile = modelRepo.get(profileId)
            val isSilicon = profile?.let { voiceSettings.isSiliconHost(it.baseUrl) }
                ?: voiceSettings.resolveTtsEndpoint(modelRepo).getOrNull()?.isSiliconFlow ?: true
            val model = voiceSettings.suggestedTtsModels(profile?.baseUrl.orEmpty(), isSilicon).first()
            val voice = voiceSettings.defaultVoice(isSilicon)
            voiceSettings.updateTts(profileId = profileId, model = model, voice = voice)
            _ui.value = _ui.value.copy(
                cloudProfileId = profileId,
                cloudModel = model,
                voiceId = voice,
                voices = voiceSettings.presetVoicesForModel(model, isSilicon),
                suggestedModels = voiceSettings.suggestedTtsModels(profile?.baseUrl.orEmpty(), isSilicon)
            )
        }
    }

    fun setCloudModel(model: String) {
        val m = model.trim()
        val isSilicon = m.contains("CosyVoice", true) || voiceSettings.isSiliconHost(_ui.value.cloudModel)
        val voices = voiceSettings.presetVoicesForModel(m, m.contains("CosyVoice", true))
        val keepVoice = _ui.value.voiceId.takeIf { cur -> voices.any { it.id == cur } } ?: voices.first().id
        viewModelScope.launch { voiceSettings.updateTts(model = m, voice = keepVoice) }
        _ui.value = _ui.value.copy(cloudModel = m, voiceId = keepVoice, voices = voices)
    }

    fun refreshCloudSources() {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(cloudSources = voiceSettings.candidateSources(modelRepo))
        }
    }

    fun setText(v: String) { _ui.value = _ui.value.copy(text = v) }
    fun setLanguage(v: String) { _ui.value = _ui.value.copy(language = v) }
    fun setSpeechRate(v: Float) { _ui.value = _ui.value.copy(speechRate = v) }
    fun setPitch(v: Float) { _ui.value = _ui.value.copy(pitch = v) }

    fun play() {
        val text = _ui.value.text.trim()
        if (text.isEmpty()) {
            _ui.value = _ui.value.copy(error = "请输入要合成的文本")
            return
        }
        startPlay(text, _ui.value.voiceId.ifBlank { null })
    }

    fun previewVoice() {
        val isCloud = _ui.value.providerId == CloudVoiceSettings.CLOUD_TTS_ID
        val defaultText = if (isCloud) {
            if (_ui.value.cloudModel.contains("CosyVoice", true)) "你好，这是当前音色的语音试听。"
            else "Hello, this is a preview of the selected voice."
        } else "你好，这是当前音色的语音试听。"
        val sample = _ui.value.text.trim().take(120).ifBlank { defaultText }
        startPlay(sample, _ui.value.voiceId.ifBlank { null })
    }

    private fun startPlay(text: String, voiceId: String?) {
        if (_ui.value.isPlaying) stop()
        val p = registry.getTtsProvider(_ui.value.providerId) ?: run {
            _ui.value = _ui.value.copy(error = "未找到选中的 TTS 引擎")
            return
        }
        if (!p.isAvailable()) {
            _ui.value = _ui.value.copy(error = "当前 TTS 引擎不可用")
            return
        }
        _ui.value = _ui.value.copy(isPlaying = true, error = null)
        viewModelScope.launch {
            val cfg = TtsConfig(
                text = text,
                language = _ui.value.language,
                voiceId = voiceId,
                speechRate = _ui.value.speechRate,
                pitch = _ui.value.pitch
            )
            when (val r = p.startSynthesis(cfg)) {
                is Outcome.Success -> {
                    session = r.value
                    collectJob = viewModelScope.launch {
                        try {
                            r.value.progress.collect { progress ->
                                when (progress) {
                                    is TtsProgress.Started -> {}
                                    is TtsProgress.Done -> _ui.value = _ui.value.copy(isPlaying = false)
                                    is TtsProgress.Failed -> _ui.value = _ui.value.copy(
                                        isPlaying = false,
                                        error = progress.reason
                                    )
                                }
                            }
                        } catch (t: Throwable) {
                            if (t is kotlinx.coroutines.CancellationException) throw t
                            _ui.value = _ui.value.copy(isPlaying = false, error = t.message ?: "播放异常")
                        } finally {
                            _ui.value = _ui.value.copy(isPlaying = false)
                            session = null
                        }
                    }
                }
                is Outcome.Failure -> {
                    LogSystem.error(TAG, "startSynthesis failed: ${r.reason}", r.cause)
                    _ui.value = _ui.value.copy(isPlaying = false, error = r.reason)
                }
            }
        }
    }

    fun stop() {
        collectJob?.cancel()
        collectJob = null
        runCatching { session?.stop() }
        session = null
        _ui.value = _ui.value.copy(isPlaying = false)
    }

    fun clearError() {
        _ui.value = _ui.value.copy(error = null)
    }

    override fun onCleared() {
        stop()
        super.onCleared()
    }

    companion object {
        private const val TAG = "aibox.ui.audio.tts"
    }
}
