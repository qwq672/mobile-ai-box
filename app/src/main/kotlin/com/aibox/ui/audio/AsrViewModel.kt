package com.aibox.ui.audio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aibox.AIBoxApp
import com.aibox.data.repo.CloudModelRepository
import com.aibox.domain.audio.AsrConfig
import com.aibox.domain.audio.AsrSession
import com.aibox.domain.audio.AudioProviderRegistry
import com.aibox.domain.audio.CloudVoiceSettings
import com.aibox.domain.audio.VoiceSourceOption
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 语音识别页 ViewModel（D1 + v24 云端 HTTP ASR）。
 *
 * 关键修复（v24）：非流式 ASR（`isStreaming == false`，如云端 HTTP ASR）在用户点停止后才真正上传音频并出结果，
 * 因此 [stop] **绝不能立刻取消 `collectJob`**——否则最终结果永远收不到、报错也会丢。
 * 只有流式系统 ASR 在停止监听后立刻收尾；非流式等结果 Flow 自然完成或异常后由 `finally` 收尾。
 */
class AsrViewModel(
    private val registry: AudioProviderRegistry,
    private val voiceSettings: CloudVoiceSettings = AIBoxApp.instance.container.cloudVoiceSettings,
    private val modelRepo: CloudModelRepository = AIBoxApp.instance.container.cloudModelRepository
) : ViewModel() {

    data class UiState(
        val providerId: String = "",
        val available: Boolean = true,
        val isListening: Boolean = false,
        /** 已停止录音、正在等待非流式后端返回最终识别文本。 */
        val isTranscribing: Boolean = false,
        val partialText: String = "",
        val finalText: String = "",
        val language: String = "zh-CN",
        val error: String? = null,
        val cloudProfileId: Long = 0L,
        val cloudModel: String = "",
        val cloudSources: List<VoiceSourceOption> = emptyList(),
        val suggestedModels: List<String> = listOf("whisper-1", "gpt-4o-mini-transcribe"),
        val modelBusy: Boolean = false,
        val modelProgress: Int = 0,
        val modelNotice: String? = null,
        val modelReadyFlag: Boolean = false
    )

    data class ProviderOption(val id: String, val displayName: String, val available: Boolean)
    private val _providers = MutableStateFlow<List<ProviderOption>>(emptyList())
    val providers: StateFlow<List<ProviderOption>> = _providers.asStateFlow()

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private var session: AsrSession? = null
    private var collectJob: Job? = null

    init {
        refreshProviders()
        refreshOnnxStatus()
        viewModelScope.launch {
            val st = voiceSettings.snapshot()
            val sources = voiceSettings.candidateSources(modelRepo)
            val ep = voiceSettings.resolveAsrEndpoint(modelRepo).getOrNull()
            val isSilicon = ep?.isSiliconFlow ?: true
            _ui.value = _ui.value.copy(
                cloudProfileId = st.asrProfileId,
                cloudModel = st.asrModel.ifBlank { ep?.model.orEmpty() },
                cloudSources = sources,
                suggestedModels = voiceSettings.suggestedAsrModels(isSilicon)
            )
        }
    }

    private fun refreshProviders() {
        val list = registry.listAsrProviders().map {
            ProviderOption(it.id, it.displayName, it.isAvailable())
        }
        _providers.value = list
        val current = _ui.value.providerId
        if (current.isEmpty() || list.none { it.id == current }) {
            val def = registry.getDefaultAsrProvider()
            _ui.value = _ui.value.copy(
                providerId = def?.id ?: "",
                available = def?.isAvailable() ?: false
            )
        } else {
            // 修复：已选中的 provider 在下载/导入模型后可用状态也要同步刷新
            val avail = list.firstOrNull { it.id == current }?.available ?: false
            _ui.value = _ui.value.copy(
                available = avail,
                error = if (avail) null else _ui.value.error
            )
        }
    }

    fun refreshOnnxStatus() {
        val ready = com.aibox.domain.audio.OnnxAsrModelInstaller.isReady(
            java.io.File(AIBoxApp.instance.filesDir, "sherpa-asr")
        )
        _ui.value = _ui.value.copy(modelReadyFlag = ready)
        refreshProviders()
    }

    fun downloadOnnxModel() {
        if (_ui.value.modelBusy) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _ui.value = _ui.value.copy(modelBusy = true, modelProgress = 0, modelNotice = null, error = null)
            val res = com.aibox.domain.audio.OnnxAsrModelInstaller.downloadDefault(
                AIBoxApp.instance.applicationContext
            ) { pct -> _ui.value = _ui.value.copy(modelProgress = pct) }
            res.fold(
                onSuccess = {
                    _ui.value = _ui.value.copy(
                        modelBusy = false, modelProgress = 100, modelReadyFlag = true,
                        modelNotice = "模型下载并安装成功，现在可以直接点击录音试试离线识别。"
                    )
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { refreshOnnxStatus() }
                },
                onFailure = { e ->
                    _ui.value = _ui.value.copy(
                        modelBusy = false,
                        modelNotice = "下载失败：${e.message.orEmpty()}（可检查网络后重试，或用「导入模型包」）"
                    )
                }
            )
        }
    }

    fun importOnnxModel(uri: android.net.Uri) {
        if (_ui.value.modelBusy) return
        val ctx = AIBoxApp.instance.applicationContext
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _ui.value = _ui.value.copy(modelBusy = true, modelNotice = null, error = null)
            val name = runCatching {
                ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
            val res = com.aibox.domain.audio.OnnxAsrModelInstaller.importFromUri(ctx, uri, name)
            res.fold(
                onSuccess = {
                    _ui.value = _ui.value.copy(
                        modelBusy = false, modelReadyFlag = true,
                        modelNotice = "模型包导入成功，现在可以点击录音进行离线识别。"
                    )
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { refreshOnnxStatus() }
                },
                onFailure = { e ->
                    _ui.value = _ui.value.copy(
                        modelBusy = false,
                        modelNotice = "导入失败：${e.message.orEmpty()}"
                    )
                }
            )
        }
    }

    fun selectProvider(id: String) {
        cancelSessionImmediately()
        val p = registry.getAsrProvider(id)
        registry.preferredAsrId = id
        viewModelScope.launch { runCatching { voiceSettings.setPreferredAsr(id) } }
        _ui.value = _ui.value.copy(
            providerId = id,
            available = p?.isAvailable() ?: false,
            isListening = false,
            isTranscribing = false,
            error = if (p?.isAvailable() == false) providerUnavailableHint(id) else null
        )
    }

    fun selectCloudProfile(profileId: Long) {
        viewModelScope.launch {
            val st = voiceSettings.snapshot()
            val ep = voiceSettings.resolveAsrEndpoint(modelRepo)
            // 若显式选了新 profile，按该 profile 重算推荐模型
            val profile = modelRepo.get(profileId)
            val isSilicon = profile?.let { voiceSettings.isSiliconHost(it.baseUrl) } ?: (ep.getOrNull()?.isSiliconFlow ?: true)
            val model = if (profile != null && (st.asrModel.isBlank() || st.asrProfileId != profileId)) {
                voiceSettings.suggestedAsrModels(isSilicon).first()
            } else st.asrModel.ifBlank { voiceSettings.suggestedAsrModels(isSilicon).first() }
            voiceSettings.updateAsr(profileId = profileId, model = model)
            _ui.value = _ui.value.copy(
                cloudProfileId = profileId,
                cloudModel = model,
                suggestedModels = voiceSettings.suggestedAsrModels(isSilicon)
            )
        }
    }

    fun setCloudModel(model: String) {
        val m = model.trim()
        viewModelScope.launch { voiceSettings.updateAsr(model = m) }
        _ui.value = _ui.value.copy(cloudModel = m)
    }

    fun refreshCloudSources() {
        viewModelScope.launch {
            val sources = voiceSettings.candidateSources(modelRepo)
            _ui.value = _ui.value.copy(cloudSources = sources)
        }
    }

    private fun providerUnavailableHint(id: String): String = when (id) {
        "onnx" -> "离线 ONNX 模型尚未就绪：请在本页下方点击「下载离线中文模型」（约 52MB），或「导入模型包」选择已下载的 .tar.bz2 模型包。"
        CloudVoiceSettings.CLOUD_ASR_ID -> "云端 ASR 暂不可用"
        else -> "该语音识别后端在当前设备不可用"
    }

    fun setLanguage(lang: String) {
        _ui.value = _ui.value.copy(language = lang)
    }

    fun start() {
        if (_ui.value.isListening || _ui.value.isTranscribing) return
        cancelSessionImmediately()
        val p = registry.getAsrProvider(_ui.value.providerId)
            ?: registry.getDefaultAsrProvider()
            ?: run {
                _ui.value = _ui.value.copy(error = "无可用 ASR 引擎")
                return
            }
        if (!p.isAvailable()) {
            _ui.value = _ui.value.copy(error = providerUnavailableHint(p.id))
            return
        }
        _ui.value = _ui.value.copy(
            isListening = true,
            isTranscribing = false,
            partialText = "",
            finalText = "",
            error = null
        )
        viewModelScope.launch {
            val cfg = AsrConfig(language = _ui.value.language)
            when (val r = p.startRecognition(cfg)) {
                is Outcome.Success -> {
                    session = r.value
                    collectJob = viewModelScope.launch {
                        try {
                            r.value.partialResults.collect { partial ->
                                if (partial.isNotBlank()) {
                                    _ui.value = _ui.value.copy(partialText = partial, finalText = partial)
                                }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            LogSystem.error(TAG, "partialResults error: ${t.message}", t)
                            _ui.value = _ui.value.copy(error = t.message ?: "云端语音识别失败")
                        } finally {
                            _ui.value = _ui.value.copy(isListening = false, isTranscribing = false)
                            session = null
                        }
                    }
                }
                is Outcome.Failure -> {
                    LogSystem.error(TAG, "startRecognition failed: ${r.reason}", r.cause)
                    _ui.value = _ui.value.copy(isListening = false, isTranscribing = false, error = r.reason)
                }
            }
        }
    }

    fun stop() {
        val s = session
        if (s == null) {
            _ui.value = _ui.value.copy(isListening = false)
            return
        }
        runCatching { s.stop() }
        if (s.providerId == CloudVoiceSettings.CLOUD_ASR_ID) {
            // 非流式：保留 collectJob 等待上传识别结果；provider 会在此之后完成 partialResults Flow
            _ui.value = _ui.value.copy(isListening = false, isTranscribing = true)
        } else {
            collectJob?.cancel()
            session = null
            _ui.value = _ui.value.copy(isListening = false, isTranscribing = false)
        }
    }

    private fun cancelSessionImmediately() {
        collectJob?.cancel()
        collectJob = null
        runCatching { session?.stop() }
        session = null
        _ui.value = _ui.value.copy(isListening = false, isTranscribing = false)
    }

    fun clearText() {
        _ui.value = _ui.value.copy(partialText = "", finalText = "")
    }

    fun clearError() {
        _ui.value = _ui.value.copy(error = null)
    }

    override fun onCleared() {
        cancelSessionImmediately()
        super.onCleared()
    }

    companion object {
        private const val TAG = "aibox.ui.audio.asr"
    }
}
