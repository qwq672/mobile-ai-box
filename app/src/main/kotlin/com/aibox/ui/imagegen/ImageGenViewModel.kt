package com.aibox.ui.imagegen

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aibox.AIBoxApp
import com.aibox.data.repo.CloudModelProfile
import com.aibox.domain.cloud.image.CloudImageClient
import com.aibox.domain.cloud.image.CloudImagePrefs
import com.aibox.domain.cloud.image.CloudImageSettings
import com.aibox.domain.cloud.image.CloudImageSupport
import com.aibox.domain.cloud.image.ResolvedImageConfig
import com.aibox.domain.module.DiscoveredModule
import com.aibox.domain.module.ModuleDiscoveryService
import com.aibox.domain.module.ModuleType
import com.aibox.domain.tool.builtin.ImageStore
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class ImageHistoryEntry(
    val paths: List<String>,
    val prompt: String,
    val model: String,
    val ratio: String,
    val createdAt: Long = System.currentTimeMillis(),
    val note: String = ""
)

data class LocalModuleUiState(
    val module: DiscoveredModule? = null,
    val scanning: Boolean = false,
    val mnnModule: DiscoveredModule? = null
)

data class CloudImageUiState(
    val sources: List<CloudModelProfile> = emptyList(),
    val selectedProfileId: Long = 0L,
    val baseUrl: String = "",
    val model: String = "",
    val ratio: String = "1:1",
    val sizeTier: String = "1K",
    val prompt: String = "",
    val references: List<String> = emptyList(),
    val generating: Boolean = false,
    val stage: String = "",
    val error: String? = null,
    val notice: String? = null,
    val history: List<ImageHistoryEntry> = emptyList(),
    val hasSavedKey: Boolean = false
)

/**
 * 图像生成页 ViewModel：云端工作台（真实 HTTP 生图 + 历史持久化）与本地模块发现（如实展示未就绪）。
 */
class ImageGenViewModel : ViewModel() {
    private val context: Context get() = AIBoxApp.instance.applicationContext
    private val container get() = AIBoxApp.instance.container
    private val imageSettings: CloudImageSettings get() = container.cloudImageSettings
    private val client: CloudImageClient get() = container.cloudImageClient
    private val historyFile: File get() = File(context.filesDir, "image_gen_history.json")
    private val json = Json { ignoreUnknownKeys = true }

    private val _localUi = MutableStateFlow(LocalModuleUiState())
    val localUi: StateFlow<LocalModuleUiState> = _localUi.asStateFlow()

    private val _cloud = MutableStateFlow(CloudImageUiState())
    val cloud: StateFlow<CloudImageUiState> = _cloud.asStateFlow()

    private var genJob: Job? = null

    val sdCppVersion: String by lazy {
        runCatching { com.aibox.infra.jni.SdCppBridge.sdVersion() }.getOrDefault("sd.cpp 未编译进本包")
    }
    val sdCppAvailable: Boolean by lazy {
        runCatching { com.aibox.infra.jni.SdCppBridge.sdAvailable() }.getOrDefault(false)
    }

    init {
        rescan()
        refreshSources()
        loadHistory()
    }

    fun rescan() {
        if (_localUi.value.scanning) return
        _localUi.value = _localUi.value.copy(scanning = true)
        viewModelScope.launch {
            try {
                val modules = withContext(Dispatchers.IO) { ModuleDiscoveryService(context).discoverAll() }
                _localUi.value = LocalModuleUiState(
                    module = modules.firstOrNull { it.type == ModuleType.IMAGE_GEN_MODULE },
                    scanning = false,
                    mnnModule = modules.firstOrNull { isMnnFramework(it) }
                )
            } catch (t: Throwable) {
                LogSystem.warn(TAG, "rescan failed: ${t.message}", t)
                _localUi.value = _localUi.value.copy(scanning = false)
            }
        }
    }

    fun refreshSources() {
        viewModelScope.launch {
            val profiles = withContext(Dispatchers.IO) { imageSettings.candidateSourceProfiles() }
            val saved = imageSettings.currentPrefs()
            val resolved = imageSettings.resolve()
            _cloud.value = _cloud.value.copy(
                sources = profiles,
                selectedProfileId = if (saved.profileId != 0L) saved.profileId else {
                    // 若默认是自动借用的来源，同步显示该 profile id（便于下拉高亮）
                    profiles.firstOrNull { it.baseUrl == resolved.baseUrl }?.id ?: 0L
                },
                baseUrl = resolved.baseUrl,
                model = resolved.model,
                ratio = saved.ratio.ifBlank { "1:1" },
                sizeTier = saved.sizeTier.ifBlank { "1K" },
                hasSavedKey = resolved.apiKey.isNotBlank()
            )
        }
    }

    fun selectSourceProfile(profileId: Long) {
        viewModelScope.launch {
            val old = imageSettings.currentPrefs()
            val profile = _cloud.value.sources.firstOrNull { it.id == profileId }
            val baseUrl = profile?.baseUrl ?: old.manualBaseUrl
            val defaultModel = CloudImageSupport.suggestedModels(baseUrl).first()
            val next = old.copy(
                profileId = profileId,
                model = defaultModel,
                sizeTier = if (CloudImageSupport.isAgnes(baseUrl, defaultModel)) "1K" else old.sizeTier
            )
            imageSettings.save(next)
            refreshSources()
        }
    }

    fun setManualBaseUrl(url: String) {
        _cloud.value = _cloud.value.copy(baseUrl = url.trim(), selectedProfileId = 0L)
        viewModelScope.launch {
            val old = imageSettings.currentPrefs()
            imageSettings.save(old.copy(profileId = 0L, manualBaseUrl = url.trim(), model = _cloud.value.model.trim()))
        }
    }

    fun setModel(model: String) {
        _cloud.value = _cloud.value.copy(model = model.trim())
        persistPrefsDebounced()
    }

    fun setRatio(ratio: String) {
        _cloud.value = _cloud.value.copy(ratio = ratio)
        persistPrefsDebounced()
    }

    fun setSizeTier(tier: String) {
        _cloud.value = _cloud.value.copy(sizeTier = tier)
        persistPrefsDebounced()
    }

    fun setPrompt(text: String) {
        _cloud.value = _cloud.value.copy(prompt = text)
    }

    private fun persistPrefsDebounced() {
        val s = _cloud.value
        viewModelScope.launch {
            val old = imageSettings.currentPrefs()
            imageSettings.save(old.copy(model = s.model.trim(), ratio = s.ratio, sizeTier = s.sizeTier, profileId = s.selectedProfileId))
        }
    }

    /** 保存提示词等默认配置，让对话工具 generate_image 立即与页面选择一致。 */
    fun saveAsDefaultForTools(onDone: (Boolean) -> Unit = {}) {
        val s = _cloud.value
        viewModelScope.launch {
            runCatching {
                val old = imageSettings.currentPrefs()
                imageSettings.save(old.copy(profileId = s.selectedProfileId, model = s.model.trim(), ratio = s.ratio, sizeTier = s.sizeTier))
            }.onSuccess {
                _cloud.value = _cloud.value.copy(notice = "已同步为对话默认生图模型（generate_image 工具将使用同一配置）", error = null)
                onDone(true)
            }.onFailure { onDone(false) }
        }
    }

    fun addReference(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("无法读取所选图片")
                val f = File(ImageStore(context).dir, "ref_${System.currentTimeMillis()}.jpg")
                f.writeBytes(bytes)
                withContext(Dispatchers.Main) {
                    if (_cloud.value.references.size >= 4) {
                        _cloud.value = _cloud.value.copy(error = "最多同时添加 4 张参考图")
                    } else {
                        _cloud.value = _cloud.value.copy(references = _cloud.value.references + f.absolutePath, error = null)
                    }
                }
            }.onFailure {
                _cloud.value = _cloud.value.copy(error = "添加参考图失败：${it.message}")
            }
        }
    }

    fun removeReference(path: String) {
        _cloud.value = _cloud.value.copy(references = _cloud.value.references.filterNot { it == path })
    }

    /** 把历史图用作参考图继续生成（图生图）；若当前模型不支持则明确报错提示换模型。 */
    fun useForImg2Img(path: String) {
        val s = _cloud.value
        if (!CloudImageSupport.supportsImg2Img(s.baseUrl, s.model)) {
            _cloud.value = s.copy(error = "当前模型 ${s.model} 不支持图生图参考图；请先把生图模型换成 Agnes Image 2.5 Flash 或 gpt-image-1。")
            return
        }
        _cloud.value = s.copy(
            references = (listOf(path) + s.references.filterNot { it == path }).take(4),
            error = null,
            notice = "已加入参考图槽，填写修改提示词后点生成即可"
        )
    }

    fun clearMessage() {
        _cloud.value = _cloud.value.copy(error = null, notice = null)
    }

    fun generate() {
        val s = _cloud.value
        if (s.generating || s.prompt.isBlank()) return
        if (s.baseUrl.isBlank() || s.model.isBlank()) {
            _cloud.value = s.copy(error = "请先选择生图来源与模型（若还没添加 Agnes/OpenAI 供应商，请先在模型页添加或配置来源）。")
            return
        }
        genJob?.cancel()
        _cloud.value = s.copy(generating = true, stage = "正在准备请求…", error = null, notice = null)
        val job = viewModelScope.launch {
            try {
                val old = imageSettings.currentPrefs()
                imageSettings.save(old.copy(profileId = s.selectedProfileId, model = s.model.trim(), ratio = s.ratio, sizeTier = s.sizeTier))
                val cfg = imageSettings.resolve()
                _cloud.value = _cloud.value.copy(stage = "上游模型生成中（Agnes / 生图接口可能需 10~60 秒）…")
                val res = withContext(Dispatchers.IO) {
                    client.generate(cfg, s.prompt.trim(), ratio = s.ratio, sizeTier = s.sizeTier, referenceImages = s.references)
                }
                if (res is com.aibox.util.outcome.Outcome.Success) {
                    val out = res.value
                    val entry = ImageHistoryEntry(
                        paths = out.paths, prompt = s.prompt.trim(), model = out.actualModel, ratio = s.ratio, note = out.note
                    )
                    val nextHistory = (listOf(entry) + _cloud.value.history).take(60)
                    saveHistory(nextHistory)
                    _cloud.value = _cloud.value.copy(
                        generating = false, stage = "", history = nextHistory,
                        notice = out.note.ifBlank { "生成成功" }, error = null
                    )
                } else {
                    val reason = (res as? com.aibox.util.outcome.Outcome.Failure)?.reason ?: "生图失败"
                    _cloud.value = _cloud.value.copy(generating = false, stage = "", error = reason)
                }
            } catch (c: CancellationException) {
                _cloud.value = _cloud.value.copy(generating = false, stage = "", notice = "已取消本次生成")
            } catch (t: Throwable) {
                _cloud.value = _cloud.value.copy(generating = false, stage = "", error = "生成异常：${t.message ?: t.javaClass.simpleName}")
            }
        }
        genJob = job
    }

    fun cancelGeneration() {
        genJob?.cancel()
        client.cancel()
        _cloud.value = _cloud.value.copy(generating = false, stage = "", notice = "已取消本次生成")
    }

    private fun loadHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = runCatching {
                if (historyFile.exists()) json.decodeFromString<List<ImageHistoryEntry>>(historyFile.readText())
                else emptyList()
            }.getOrDefault(emptyList()).filter { e -> e.paths.any { File(it).exists() } }
            _cloud.value = _cloud.value.copy(history = list)
        }
    }

    private suspend fun saveHistory(list: List<ImageHistoryEntry>) {
        withContext(Dispatchers.IO) {
            runCatching { historyFile.writeText(json.encodeToString(list)) }
        }
    }

    override fun onCleared() {
        genJob?.cancel()
        client.cancel()
        super.onCleared()
    }

    companion object {
        private const val TAG = "aibox.ui.imagegen"

        internal fun isMnnFramework(m: DiscoveredModule): Boolean {
            val text = "${m.packageName} ${m.name} ${m.displayName}".lowercase()
            return (m.type == ModuleType.BACKEND_PLUGIN || text.contains("backend")) && text.contains("mnn")
        }
    }
}
