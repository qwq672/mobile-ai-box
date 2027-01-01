package com.aibox.ui.models

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aibox.AIBoxApp
import com.aibox.data.model.ModelInfo
import com.aibox.data.repo.SettingsRepository
import com.aibox.domain.inference.InferenceConfig
import com.aibox.domain.inference.InferenceConfigV2
import com.aibox.domain.inference.InferenceEngine
import com.aibox.domain.inference.LoadedModel
import com.aibox.domain.inference.ModelFormatRouter
import com.aibox.domain.inference.qnn.QnnModelBundle
import com.aibox.domain.inference.qnn.QnnNativeBridge
import com.aibox.domain.inference.qnn.QnnRuntimeManager
import com.aibox.domain.inference.qnn.QnnHtpBackend
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

class ModelsViewModel : ViewModel() {

    private val container get() = AIBoxApp.instance.container
    private val repo get() = container.modelRepository
    private val engine: InferenceEngine get() = container.inferenceEngine
    private val settings: SettingsRepository get() = container.settingsRepository

    /** 当前激活的 V2 模型句柄(若走 V2 路径)。V1 路径下为 null。 */
    @Volatile private var activeV2Handle: LoadedModel? = null
    /** 当前激活的 V2 后端名(若走 V2 路径)。 */
    @Volatile private var activeV2BackendName: String? = null
    /** 任务条「取消加载」置位：加载返回后据此丢弃结果 + 卸载，避免把已取消的模型激活。 */
    @Volatile private var loadCancelRequested = false
    private var loadTaskId = -1L

    data class UiState(
        val models: List<ModelInfo> = emptyList(),
        val cloudModels: List<com.aibox.data.repo.CloudModelProfile> = emptyList(),
        val activeCloudId: Long = 0,
        val activeId: Long? = null,
        val loading: Boolean = false,
        val error: String? = null,
        val importing: Boolean = false,
        /** 检测到配套 mmproj 的本地模型：modelId -> 视觉组件字节数（仅作提示，不代表已加载） */
        val visionCompanions: Map<Long, Long> = emptyMap()
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            repo.observeAll().collectLatest { list ->
                // mmproj 是视觉组件，不是可加载的 LLM，不应出现在模型列表里
                val visible = list.filterNot { m ->
                    com.aibox.domain.inference.MmprojStore.looksLikeMmproj(File(m.filePath).name)
                }
                val companions = withContext(Dispatchers.IO) {
                    visible.mapNotNull { m ->
                        com.aibox.domain.inference.MmprojStore
                            .findForModel(AIBoxApp.instance, m.filePath)
                            ?.let { m.id to it.length() }
                    }.toMap()
                }
                _ui.value = _ui.value.copy(models = visible, visionCompanions = companions)
            }
        }
        viewModelScope.launch {
            container.cloudModelRepository.profiles.collectLatest { list ->
                _ui.value = _ui.value.copy(cloudModels = list)
            }
        }
        viewModelScope.launch {
            container.cloudModelRepository.activeId.collectLatest { id ->
                _ui.value = _ui.value.copy(activeCloudId = id)
            }
        }
        viewModelScope.launch {
            engine.state.collectLatest { st ->
                val active = _ui.value.models.firstOrNull { it.filePath == st.modelPath }
                _ui.value = _ui.value.copy(
                    activeId = active?.id,
                    error = if (st.loaded) null else (st.error ?: _ui.value.error)
                )
            }
        }
    }

    fun importFromUri(uri: Uri) {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(importing = true)
            LogSystem.info("aibox.ui.models", "ModelsViewModel: importing from uri=$uri")
            runCatching { repo.importFromUri(uri) }
                .onFailure {
                    LogSystem.error("aibox.ui.models", "import failed", it)
                    _ui.value = _ui.value.copy(error = "导入失败: ${it.message}")
                }
            _ui.value = _ui.value.copy(importing = false)
        }
    }

    /**
     * 加载(激活)模型。
     * 自动按模型格式路由:
     *  - GGUF/.bin → V1 路径(engine.loadModel)
     *  - .tflite/.litertlm → V2 路径(LiteRT 插件)
     *  - .onnx/.mnn → V2 路径(对应插件)
     * 设 90s 超时防止 native 卡死导致 UI 永久 loading。
     */
    fun activate(id: Long) {
        viewModelScope.launch {
            if (_ui.value.loading) return@launch
            // 切回本地模型时先关云端，否则 completionChat 会继续走云端
            runCatching { engine.setCloudEnabled(false) }
            container.cloudModelRepository.setActive(0)
            val m = repo.getById(id) ?: run {
                _ui.value = _ui.value.copy(error = "模型不存在 (id=$id)")
                return@launch
            }
            _ui.value = _ui.value.copy(loading = true, error = null)
            LogSystem.info("aibox.ui.models", "ModelsViewModel: activating ${m.name} (${m.filePath})")

            // 任务条：可取消。取消请求只置位；真正丢弃结果在 loadV1/loadV2 返回后检查。
            // native llama_model_load_from_file 是同步调用，无法在内部中断，任务条会在点
            // 取消时立即消失、状态复位，加载线程返回后发现取消标志就 unload 不激活。
            loadCancelRequested = false
            loadTaskId = com.aibox.util.task.TaskCenter.begin(
                title = "正在加载 ${m.name}",
                cancellable = true,
                onCancel = {
                    loadCancelRequested = true
                    runCatching { engine.interrupt() }
                }
            )
            com.aibox.util.task.TaskCenter.progress(loadTaskId, 8)

            // 告诉启动预加载"让路"，别再插一次 load 把用户选择的模型覆盖掉
            com.aibox.domain.optimization.TtftOptimizer.markUserActivated()

            // 卸载上一个(V1 或 V2)
            unloadCurrentSilently()

            val config = settings.config.firstOrNull() ?: InferenceConfig()
            // 推理优化页的「强制 FlashAttention」是唯一需要传入加载流程的 TG 开关：
            // 只有 FA 打开时，量化 KV（q8_0/q4_0）才不会被 native 降级成 f16。
            val opt = runCatching {
                withContext(Dispatchers.IO) { container.optimizationSettingsRepository.settingsFlow.first() }
            }.getOrNull()
            val effectiveConfig = if (opt != null) {
                config.copy(
                    forceFlashAttention = opt.forceFlashAttention,
                    // Hexagon 虚拟会话：大模型多会话层切分，突破单会话 3.5GB 窗口。
                    // auto 时 count 由 NpuBackend 按模型体积解析，这里只传模式；
                    // manual 时把用户设定的会话数一并传入。
                    npuSessionMode = opt.htpSessionMode,
                    npuSessionCount = if (opt.htpSessionMode == com.aibox.domain.power.HtpSessionMode.MANUAL)
                        opt.htpSessionCount else 0
                )
            } else config
            // 低电量档：只削峰值功率（批大小），不改上下文与 KV，避免静默影响质量。
            val powerMode = container.powerController.mode.value
            val powerCapped = when (powerMode) {
                com.aibox.domain.power.PowerMode.SAVER -> effectiveConfig.copy(
                    physicalBatch = minOf(effectiveConfig.physicalBatch, 256),
                    batch = minOf(effectiveConfig.batch, 1024)
                )
                com.aibox.domain.power.PowerMode.SURVIVAL -> effectiveConfig.copy(
                    physicalBatch = minOf(effectiveConfig.physicalBatch, 128),
                    batch = minOf(effectiveConfig.batch, 512)
                )
                com.aibox.domain.power.PowerMode.NORMAL -> effectiveConfig
            }
            // HTP 档位：v28 起直接下发 GGML_HEXAGON_POWER_MODE 到 DSP 性能档（性能档不再只削批大小）。
            // 均衡/省电档保留适度批大小上限以降低峰值功率，DSP 本身也切到对应电源档。
            val htp = container.powerController.effectiveHtp.value
            val htpBase = powerCapped.copy(htpPowerMode = htp)
            val loadedConfig = when (htp) {
                com.aibox.domain.power.HtpPerfMode.BALANCED -> htpBase.copy(
                    physicalBatch = minOf(htpBase.physicalBatch, 512),
                    batch = minOf(htpBase.batch, 1024)
                )
                com.aibox.domain.power.HtpPerfMode.POWERSAVE -> htpBase.copy(
                    physicalBatch = minOf(htpBase.physicalBatch, 256),
                    batch = minOf(htpBase.batch, 512)
                )
                else -> htpBase
            }
            // Hexagon 大模型（>2.4GB 会拆成多个虚拟会话分摊 IOVA 窗口）把 n_ubatch 收回 512；
            // 小模型（如 Qwen3.5-2B Q4_0 ≈1.13GiB）保留 1024 以吃满 HMX / head-split FA 的 prefill 吞吐。
            val effectiveBatchConfig = if (
                loadedConfig.backend == com.aibox.domain.inference.BackendType.NPU &&
                runCatching { java.io.File(m.filePath).length() }.getOrDefault(0L) > 2.4 * 1024 * 1024 * 1024
            ) {
                loadedConfig.copy(physicalBatch = minOf(loadedConfig.physicalBatch, 512))
            } else loadedConfig
            if (effectiveBatchConfig != effectiveConfig) {
                LogSystem.info(
                    "aibox.power",
                    "loading: mode=${powerMode.name} htp=$htp physicalBatch=${effectiveBatchConfig.physicalBatch} batch=${effectiveBatchConfig.batch}"
                )
            }
            // 插件可能刚安装，或启动时的后台同步还没跑完；加载前再同步一次，
            // 避免「已安装 LiteRT 插件却提示未安装」。
            withContext(Dispatchers.IO) {
                runCatching { container.pluginManager.syncInstalledBackendPlugins() }
                    .onFailure { LogSystem.warn("aibox.ui.models", "sync plugins failed: ${it.message}", it) }
            }
            try {
                com.aibox.util.task.TaskCenter.progress(loadTaskId, 20)
                val isQnn = com.aibox.domain.inference.qnn.QnnModelBundle.isQnnBundleModel(m.filePath)
                if (isQnn) {
                    LogSystem.info("aibox.ui.models", "ModelsVM: QNN bundle detected, forcing BackendType.QNN")
                    loadV1(m, effectiveBatchConfig.copy(backend = com.aibox.domain.inference.BackendType.QNN), id)
                } else {
                val route = ModelFormatRouter.route(
                    m.filePath,
                    container.backendManager.listActive()
                )
                when (route) {
                    is ModelFormatRouter.RouteResult.V1Path -> {
                        LogSystem.info("aibox.ui.models", "ModelsVM: route to V1 (format=${route.format})")
                        loadV1(m, effectiveBatchConfig, id)
                    }
                    is ModelFormatRouter.RouteResult.V2Path -> {
                        LogSystem.info("aibox.ui.models", "ModelsVM: route to V2 backend '${route.backendName}' (format=${route.format})")
                        loadV2(m, route.backendName, id)
                    }
                    is ModelFormatRouter.RouteResult.NoBackend -> {
                        LogSystem.error("aibox.ui.models", "ModelsVM: no backend for ${route.format}: ${route.reason}")
                        _ui.value = _ui.value.copy(error = route.reason)
                    }
                }
                }
            } catch (t: Throwable) {
                LogSystem.error("aibox.ui.models", "ModelsViewModel: activate threw", t)
                _ui.value = _ui.value.copy(error = "加载异常: ${t.message}")
            } finally {
                // 无论成功/失败/取消都要把 loading 复位，否则第二次点「加载」会被
                // 开头的 `if (loading) return` 直接吞掉，表现就是永远停在「正在加载模型」。
                _ui.value = _ui.value.copy(loading = false)
                com.aibox.util.task.TaskCenter.finish(loadTaskId)
                loadTaskId = -1L
            }
        }
    }

    /** 走 V1 路径(llama.cpp 内置)加载模型。 */
    private suspend fun loadV1(m: ModelInfo, config: InferenceConfig, id: Long) {
        try {
            com.aibox.util.task.TaskCenter.progress(loadTaskId, 55)
            val isQnn = config.backend == com.aibox.domain.inference.BackendType.QNN ||
                com.aibox.domain.inference.qnn.QnnModelBundle.isQnnBundleModel(m.filePath)
            val timeoutMs = if (isQnn) 300_000L else 90_000L
            withTimeoutOrNull(timeoutMs) { engine.loadModel(m.filePath, config) }
                ?.onSuccess {
                    if (loadCancelRequested) {
                        // 用户在加载期间点了取消：卸载刚加载的模型，不激活、不提示。
                        runCatching { engine.unload() }
                        LogSystem.info("aibox.ui.models", "ModelsVM: ${m.name} load cancelled, unloaded")
                        return@onSuccess
                    }
                    com.aibox.util.task.TaskCenter.progress(loadTaskId, 100)
                    settings.setLastModel(id)
                    repo.touchUsed(id)
                    com.aibox.util.notify.InAppNotifier.show("已加载 ${m.name}")
                    LogSystem.info("aibox.ui.models", "ModelsVM: ${m.name} loaded via V1")
                }
                ?.onFailure {
                    LogSystem.error("aibox.ui.models", "ModelsVM: V1 load failed", it)
                    _ui.value = _ui.value.copy(error = "加载失败: ${it.message}")
                }
                ?: run {
                    LogSystem.error("aibox.ui.models", "ModelsVM: V1 load timeout ${timeoutMs}ms")
                    try { engine.unload() } catch (_: Throwable) {}
                    _ui.value = _ui.value.copy(
                        error = if (isQnn)
                            "QNN 模型加载超时(300s)：HTP 反序列化 context binary 失败或卡住，请查看日志并用 QNN 面板的「查看 .bin 图签名」核对产物"
                        else "加载超时(90s),模型可能过大或后端初始化失败,请尝试切到 CPU 后端或减小上下文"
                    )
                }
        } catch (t: Throwable) {
            _ui.value = _ui.value.copy(error = "V1 加载异常: ${t.message}")
        }
    }

    /** 走 V2 路径(插件后端)加载模型。 */
    private suspend fun loadV2(m: ModelInfo, backendName: String, id: Long) {
        try {
            com.aibox.util.task.TaskCenter.progress(loadTaskId, 55)
            val bm = container.backendManager
            val backend = bm.getBackend(backendName)
            if (backend == null) {
                _ui.value = _ui.value.copy(error = "后端 '$backendName' 不可用(可能插件未启用)")
                return
            }
            val v2Config = InferenceConfigV2(
                taskType = com.aibox.domain.inference.TaskType.TEXT_GENERATION
            )
            val outcome = withContext(Dispatchers.IO) {
                withTimeoutOrNull(90_000L) {
                    backend.loadModel(m.filePath, v2Config)
                }
            } ?: run {
                _ui.value = _ui.value.copy(error = "V2 加载超时(90s),插件可能初始化失败")
                return
            }
            val loaded = outcome.getOrNull()
            if (loaded == null) {
                val reason = outcome.reasonOrNull() ?: "未知错误"
                LogSystem.error("aibox.ui.models", "ModelsVM: V2 load failed: $reason")
                _ui.value = _ui.value.copy(error = "插件加载失败: $reason")
                return
            }
            if (loadCancelRequested) {
                // 加载期间点了取消：不注册、不激活，记录日志由调用方 finally 复位状态。
                LogSystem.info("aibox.ui.models", "ModelsVM: ${m.name} V2 load cancelled")
                return
            }
            com.aibox.util.task.TaskCenter.progress(loadTaskId, 100)
            // 注册到 BackendManager 让 EnergyOptimizer 能管
            bm.trackLoaded(backendName, loaded)
            activeV2Handle = loaded
            activeV2BackendName = backendName
            // 同步到 InferenceEngine 的 V2 状态,让 ChatViewModel 能感知 + 推理
            engine.setV2Active(
                activate = true,
                modelPath = m.filePath,
                backendLabel = backendName,
                delegate = { messages, thinkingMode, onToken, onStop ->
                    runCatchingV2(backend, loaded, messages, thinkingMode, onToken, onStop)
                }
            )
            settings.setLastModel(id)
            repo.touchUsed(id)
            com.aibox.util.notify.InAppNotifier.show("已加载 ${m.name}")
            LogSystem.info("aibox.ui.models", "ModelsVM: ${m.name} loaded via V2 backend '$backendName'")
        } catch (t: Throwable) {
            _ui.value = _ui.value.copy(error = "V2 加载异常: ${t.message}")
        }
    }

    /** V2 推理委托(用 V2 后端的 streamInfer 模拟 completionChat)。 */
    private suspend fun runCatchingV2(
        backend: com.aibox.domain.inference.InferenceBackendV2,
        loaded: com.aibox.domain.inference.LoadedModel,
        messages: List<com.aibox.infra.jni.NativeBridge.ChatMsg>,
        thinkingMode: Boolean,
        onToken: (String) -> Unit,
        onStop: (String) -> Unit
    ) {
        try {
            // 把 messages 拼成单条 prompt(简化,不调模型 chat template,由插件自己处理)
            val prompt = buildString {
                for (m in messages) {
                    when (m.role) {
                        "system" -> append("[System] ").append(m.content).append("\n")
                        "user" -> append("[User] ").append(m.content).append("\n")
                        "assistant" -> append("[Assistant] ").append(m.content).append("\n")
                        else -> append(m.content).append("\n")
                    }
                }
            }
            val req = com.aibox.domain.inference.InferenceRequest(
                taskId = java.util.UUID.randomUUID().toString(),
                taskType = com.aibox.domain.inference.TaskType.TEXT_GENERATION,
                modelId = loaded.id,
                inputs = listOf(com.aibox.domain.inference.ModalityInput.Text(prompt)),
                config = loaded.config,
                stream = true
            )
            backend.streamInfer(req, loaded).collect { chunk ->
                val text = (chunk.partial as? com.aibox.domain.inference.ModalityOutput.Text)?.content.orEmpty()
                if (text.isNotEmpty()) onToken(text)
                if (chunk.done) {
                    onStop("stop")
                }
            }
        } catch (t: Throwable) {
            com.aibox.util.log.LogSystem.error("aibox.ui.models", "V2 inference threw", t)
            onStop("exception: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    /** 静默卸载当前激活的模型(V1 或 V2),不抛错。 */
    private suspend fun unloadCurrentSilently() = withContext(Dispatchers.IO) {
        // V2 卸载
        val v2BackendName = activeV2BackendName
        val v2Handle = activeV2Handle
        if (v2BackendName != null && v2Handle != null) {
            try {
                val backend = container.backendManager.getBackend(v2BackendName)
                backend?.unload(v2Handle)
                container.backendManager.untrackLoaded(v2BackendName, v2Handle)
            } catch (t: Throwable) {
                LogSystem.warn("aibox.ui.models", "unloadCurrentSilently: V2 unload failed: ${t.message}")
            }
            activeV2Handle = null
            activeV2BackendName = null
            // 清空 InferenceEngine 的 V2 状态
            engine.setV2Active(activate = false)
        }
        // V1 卸载
        try {
            if (engine.state.value.loaded) engine.unload()
        } catch (t: Throwable) {
            LogSystem.warn("aibox.ui.models", "unloadCurrentSilently: V1 unload failed: ${t.message}")
        }
        // 启动预加载可能绕过本 VM 直接调了 V1BackendAdapter，registry 里会留下
        // 指向已被释放的 native 模型的句柄；这里统一清掉，避免后续误用。
        runCatching {
            container.backendManager.listLoadedModels().forEach { (name, model) ->
                container.backendManager.untrackLoaded(name, model)
            }
        }
    }

    /** 卸载当前模型 */
    fun unload() {
        viewModelScope.launch {
            unloadCurrentSilently()
            LogSystem.info("aibox.ui.models", "ModelsViewModel: unloaded current model")
            _ui.value = _ui.value.copy(activeId = null, error = null)
        }
    }

    fun delete(m: ModelInfo) {
        viewModelScope.launch {
            // 如果正在激活同一个模型,先卸载
            val activePath = activeV2Handle?.modelPath ?: engine.state.value.modelPath
            if (activePath == m.filePath) unloadCurrentSilently()
            LogSystem.info("aibox.ui.models", "ModelsViewModel: deleting ${m.name}")
            runCatching { repo.delete(m) }
                .onFailure { LogSystem.error("aibox.ui.models", "delete failed", it) }
        }
    }

    /** note 10：重命名本地模型（只改显示名）。 */
    fun rename(m: com.aibox.data.model.ModelInfo, newName: String) {
        viewModelScope.launch {
            runCatching { repo.rename(m.id, newName) }
                .onFailure { LogSystem.error("aibox.ui.models", "rename failed", it) }
        }
    }


    // ================= QNN (HTP AOT) 运行时与模型包管理 =================

    data class QnnUiState(
        val arch: Int = QnnRuntimeManager.DEFAULT_ARCH,
        val runtimeReady: Boolean = false,
        val inspectReady: Boolean = false,
        val mode: String = "auto",
        val burst: Boolean = true,
        val busy: Boolean = false,
        val progress: Int = 0,
        val stage: String = "",
        val targetModelPath: String? = null,
        val inspectDialogVisible: Boolean = false,
        val inspectTitle: String = "",
        val inspectPretty: String = "",
        val inspectRaw: String = "",
        val inspectReport: String = ""
    )

    private val _qnn = MutableStateFlow(QnnUiState())
    val qnn: StateFlow<QnnUiState> = _qnn.asStateFlow()

    init {
        refreshQnnStatus()
    }

    fun refreshQnnStatus() {
        val app = AIBoxApp.instance.applicationContext
        val mgr = QnnRuntimeManager.get(app)
        val prefs = QnnHtpBackend.prefs(app)
        val arch = prefs.getInt(QnnHtpBackend.KEY_ARCH, QnnRuntimeManager.DEFAULT_ARCH)
        val qnnModels = _ui.value.models.filter { QnnModelBundle.isQnnBundleModel(it.filePath) }
        val prevTarget = _qnn.value.targetModelPath
        val target = prevTarget?.takeIf { p -> qnnModels.any { it.filePath == p } }
            ?: qnnModels.firstOrNull()?.filePath
        _qnn.value = _qnn.value.copy(
            arch = arch,
            runtimeReady = mgr.isReady(arch),
            inspectReady = mgr.isInspectRuntimeReady(arch),
            mode = prefs.getString(QnnHtpBackend.KEY_MODE, "auto") ?: "auto",
            burst = prefs.getBoolean(QnnHtpBackend.KEY_BURST, true),
            targetModelPath = target
        )
    }

    private fun updateQnnProgress(pct: Int, stage: String) {
        _qnn.value = _qnn.value.copy(progress = pct, stage = stage)
    }

    fun qnnSelectArch(arch: Int) {
        val app = AIBoxApp.instance.applicationContext
        QnnHtpBackend.prefs(app).edit().putInt(QnnHtpBackend.KEY_ARCH, arch).apply()
        refreshQnnStatus()
    }

    fun qnnSetMode(mode: String) {
        val app = AIBoxApp.instance.applicationContext
        QnnHtpBackend.prefs(app).edit().putString(QnnHtpBackend.KEY_MODE, mode).apply()
        refreshQnnStatus()
    }

    fun qnnSetBurst(on: Boolean) {
        val app = AIBoxApp.instance.applicationContext
        QnnHtpBackend.prefs(app).edit().putBoolean(QnnHtpBackend.KEY_BURST, on).apply()
        refreshQnnStatus()
    }

    private fun launchQnnTask(label: String, block: suspend (QnnRuntimeManager, QnnModelBundle, Int) -> Unit) {
        if (_qnn.value.busy) return
        viewModelScope.launch {
            val app = AIBoxApp.instance.applicationContext
            val mgr = QnnRuntimeManager.get(app)
            val bundle = QnnModelBundle(app)
            val arch = _qnn.value.arch
            _qnn.value = _qnn.value.copy(busy = true, progress = 0, stage = label)
            try {
                block(mgr, bundle, arch)
                refreshQnnStatus()
                com.aibox.util.notify.InAppNotifier.show(label)
            } catch (t: Throwable) {
                LogSystem.error("aibox.ui.models", "QNN task failed: $label", t)
                _ui.value = _ui.value.copy(error = "$label 失败：${t.message ?: t.javaClass.simpleName}")
            } finally {
                _qnn.value = _qnn.value.copy(busy = false, stage = "")
            }
        }
    }

    fun qnnDownloadRuntime() {
        val arch = _qnn.value.arch
        launchQnnTask("QNN 运行时就绪 (v$arch)") { mgr, _, _ ->
            mgr.downloadFromOfficialZip(arch) { p, s -> updateQnnProgress(p, s) }
        }
    }

    fun qnnImportRuntimeZip(uri: Uri) {
        val arch = _qnn.value.arch
        launchQnnTask("QNN 运行时导入完成") { mgr, _, _ ->
            mgr.importFromZipUri(uri, arch) { p, s -> updateQnnProgress(p, s) }
        }
    }

    fun qnnImportRuntimeTree(treeUri: Uri) {
        val arch = _qnn.value.arch
        launchQnnTask("QNN 运行时目录导入完成") { mgr, _, _ ->
            mgr.importFromTreeUri(treeUri, arch) { p, s -> updateQnnProgress(p, s) }
        }
    }

    fun qnnImportModelTree(treeUri: Uri) {
        launchQnnTask("QNN 模型包导入完成") { _, bundle, _ ->
            val m = bundle.importFromTree(treeUri, repo) { p, s -> updateQnnProgress(p, s) }
            _qnn.value = _qnn.value.copy(targetModelPath = m.filePath)
        }
    }

    fun qnnImportModelZip(uri: Uri) {
        launchQnnTask("QNN 模型 ZIP 导入完成") { _, bundle, _ ->
            val m = bundle.importFromZip(uri, repo) { p, s -> updateQnnProgress(p, s) }
            _qnn.value = _qnn.value.copy(targetModelPath = m.filePath)
        }
    }

    fun qnnImportSingleBin(uri: Uri) {
        launchQnnTask("QNN .bin 导入完成") { _, bundle, _ ->
            val m = bundle.importSingleBin(uri, repo) { p, s -> updateQnnProgress(p, s) }
            _qnn.value = _qnn.value.copy(targetModelPath = m.filePath)
        }
    }

    fun qnnAttachTokenizer(uri: Uri) {
        val target = _qnn.value.targetModelPath ?: run {
            _ui.value = _ui.value.copy(error = "请先导入一个 QNN 模型包，再为其补充 tokenizer.json")
            return
        }
        launchQnnTask("tokenizer.json 已更新") { _, bundle, _ ->
            bundle.attachTokenizer(target, uri)
        }
    }

    fun qnnInspectBundle(modelPath: String) {
        launchQnnTask("图签名读取完成") { mgr, bundle, arch ->
            val info = bundle.resolve(modelPath)
            if (!mgr.isInspectRuntimeReady(arch)) {
                throw IllegalStateException("读取图签名需要运行时的 libQnnSystem.so。请先点上方「在线下载运行时」或「本地 ZIP / 目录导入」。")
            }
            val labels = info.relNames
            val pathsHandle = bundle.openBinPaths(info)
            try {
                val perBinResults = ArrayList<Pair<String, String>>()
                val runtimeDir = mgr.runtimeDir(arch).absolutePath
                for (i in pathsHandle.paths.indices) {
                    updateQnnProgress(10 + 80 * i / maxOf(1, pathsHandle.paths.size), "解析 ${labels.getOrElse(i) { "bin$i" }} …")
                    val raw = QnnNativeBridge.safeInspect(runtimeDir, arrayOf(pathsHandle.paths[i]))
                    perBinResults.add(labels.getOrElse(i) { "bin_$i.bin" } to raw)
                }
                val reportExtras = buildBundleTextExtras(info)
                emitInspectResult(labels.firstOrNull() ?: "QNN 模型包", perBinResults, reportExtras)
            } finally {
                pathsHandle.close()
            }
        }
    }

    fun qnnInspectPickedFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        launchQnnTask("图签名读取完成") { mgr, _, arch ->
            val app = AIBoxApp.instance.applicationContext
            if (!mgr.isInspectRuntimeReady(arch)) {
                throw IllegalStateException("查看图签名需要运行时的 libQnnSystem.so。请先点上方「在线下载运行时」或「本地 ZIP / 目录导入」。")
            }
            val runtimeDir = mgr.runtimeDir(arch).absolutePath
            val perBinResults = ArrayList<Pair<String, String>>()
            val extrasSb = StringBuilder()
            val usedNames = ArrayList<String>()
            uris.take(32).forEachIndexed { idx, uri ->
                val label = com.aibox.domain.inference.qnn.SafUtils.queryDisplayName(app, uri, "model_$idx.bin")
                usedNames.add(label)
                updateQnnProgress(10 + 80 * idx / uris.take(32).size, "解析 $label …")

                // ZIP 模型包不能直接当 context binary 喂给 QNN（否则报 30010 无效二进制）：
                // 按 PK 魔数识别 zip，流式解出内部全部 .bin 分片到临时缓存目录逐个读取，最后清理。
                var isZip = label.endsWith(".zip", ignoreCase = true)
                if (!isZip) {
                    try {
                        app.contentResolver.openInputStream(uri)?.use { ins ->
                            val head = ByteArray(2)
                            if (ins.read(head) == 2) {
                                isZip = head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()
                            }
                        }
                    } catch (_: Throwable) { }
                }

                if (isZip) {
                    val tmpDir = java.io.File(app.cacheDir, "qnn_inspect_${System.nanoTime()}").apply { mkdirs() }
                    val beforeBins = perBinResults.size
                    var binOrdinal = 0
                    try {
                        app.contentResolver.openInputStream(uri)?.use { rawIn ->
                            java.util.zip.ZipInputStream(rawIn.buffered()).use { zin ->
                                var entry = zin.nextEntry
                                while (entry != null) {
                                    val cleanName = entry.name
                                    if (!entry.isDirectory && !cleanName.contains("__MACOSX")) {
                                        val lower = cleanName.lowercase()
                                        if (lower.endsWith(".bin")) {
                                            // 一次只解一个 .bin 到缓存，读完签名立即删除（磁盘峰值不超过单个分片）
                                            val safeBase = java.io.File(cleanName).name
                                            val outFile = java.io.File(tmpDir, "${binOrdinal++}_$safeBase")
                                            try {
                                                val buf = ByteArray(256 * 1024)
                                                java.io.FileOutputStream(outFile).use { fos ->
                                                    var r = zin.read(buf)
                                                    while (r > 0) {
                                                        fos.write(buf, 0, r)
                                                        r = zin.read(buf)
                                                    }
                                                }
                                                val raw = QnnNativeBridge.safeInspect(runtimeDir, arrayOf(outFile.absolutePath))
                                                perBinResults.add("$label → $cleanName" to raw)
                                            } finally {
                                                outFile.delete()
                                            }
                                        } else if ((lower.endsWith(".json") || lower.endsWith(".md") || lower.endsWith(".txt")) &&
                                            (entry.size < 0 || entry.size <= 2L * 1024 * 1024)
                                        ) {
                                            val baos = java.io.ByteArrayOutputStream()
                                            val buf = ByteArray(8192)
                                            var total = 0
                                            while (total < 2 * 1024 * 1024) {
                                                val r = zin.read(buf, 0, minOf(buf.size, 2 * 1024 * 1024 - total))
                                                if (r <= 0) break
                                                baos.write(buf, 0, r)
                                                total += r
                                            }
                                            extrasSb.append("\n== ZIP 附带文件: ").append(cleanName).append(" ==\n")
                                            extrasSb.append(baos.toString("UTF-8")).append("\n")
                                        }
                                    }
                                    zin.closeEntry()
                                    entry = zin.nextEntry
                                }
                            }
                        } ?: throw IllegalStateException("无法打开 ZIP 输入流")
                        if (perBinResults.size == beforeBins) {
                            perBinResults.add(label to "{\"ok\":false,\"error\":\"ZIP 内未找到 .bin context 二进制（仅支持 QNN context .bin 读取图签名）\"}")
                        }
                    } catch (t: Throwable) {
                        val msg = org.json.JSONObject.quote(t.message ?: t.javaClass.simpleName)
                        perBinResults.add(label to "{\"ok\":false,\"error\":$msg}")
                    } finally {
                        tmpDir.deleteRecursively()
                    }
                } else if (!label.endsWith(".bin", ignoreCase = true)) {
                    // 非 .bin（如 README.md / _htp.json / _cb.json）不当 context binary 喂给 QNN，直接作为文本附进报告
                    try {
                        val text = app.contentResolver.openInputStream(uri)?.use { ins ->
                            val baos = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(8192)
                            var total = 0
                            val maxB = 2 * 1024 * 1024
                            while (total < maxB) {
                                val r = ins.read(buf, 0, minOf(buf.size, maxB - total))
                                if (r <= 0) break
                                baos.write(buf, 0, r)
                                total += r
                            }
                            baos.toString("UTF-8")
                        }.orEmpty()
                        extrasSb.append("\n== 附带文本文件: ").append(label).append(" ==\n").append(text).append("\n")
                    } catch (t: Throwable) {
                        extrasSb.append("\n== 读取文本失败: ").append(label).append("：").append(t.message).append(" ==\n")
                    }
                } else {
                    val pfd = app.contentResolver.openFileDescriptor(uri, "r")
                    if (pfd == null) {
                        perBinResults.add(label to "{\"ok\":false,\"error\":\"无法打开文件描述符\"}")
                    } else {
                        try {
                            val fdPath = "/proc/self/fd/${pfd.fd}"
                            val raw = QnnNativeBridge.safeInspect(runtimeDir, arrayOf(fdPath))
                            perBinResults.add(label to raw)
                        } finally {
                            pfd.close()
                        }
                    }
                }
            }
            emitInspectResult(usedNames.firstOrNull() ?: "选中文件", perBinResults, extrasSb.toString())
        }
    }

    private fun buildBundleTextExtras(info: com.aibox.domain.inference.qnn.QnnModelBundle.ResolvedModel): String {
        val sb = StringBuilder()
        sb.append("== 文件清单（流水线执行顺序）==\n")
        for (i in info.bins.indices) {
            val szMb = info.safSizes.getOrElse(i) { info.bins[i].length() } / (1024.0 * 1024.0)
            sb.append(String.format(java.util.Locale.US, "%2d. %s  (%.2f MiB)\n", i, info.relNames.getOrElse(i) { info.bins[i].name }, szMb))
        }
        sb.append("模式识别：").append(if (info.isPipelineLayout) "分段多 context 流水线 (graph pipeline)" else if (info.genieConfigFile != null) "Genie (genie_config.json)" else "单/多 context (.bin)")
        sb.append("，挂载方式：").append(if (info.isSafLinked) "SAF 免复制直接引用" else "私有目录本地文件").append("\n\n")

        val readme = File(info.dir, "README.md")
        if (readme.exists()) {
            sb.append("== README.md 原文 ==\n")
            sb.append(readme.readText(Charsets.UTF_8).take(60000)).append("\n\n")
        }

        val auxJsons = (info.dir.listFiles { f -> f.isFile && (f.name.endsWith("_htp.json") || f.name.endsWith("_cb.json")) } ?: emptyArray())
            .sortedBy { it.name }
        if (auxJsons.isNotEmpty()) {
            sb.append("== 各段 _htp.json / _cb.json 配置原文 ==\n")
            for (f in auxJsons.take(60)) {
                sb.append("-- ").append(f.name).append(" --\n")
                sb.append(f.readText(Charsets.UTF_8).take(12000)).append("\n")
            }
            sb.append("\n")
        }

        val otherJsonNames = listOf("qnn_model.json", "genie_config.json", "htp_backend_ext_config.json")
        for (jn in otherJsonNames) {
            val f = File(info.dir, jn)
            if (f.exists()) {
                sb.append("== ").append(jn).append(" ==\n")
                sb.append(f.readText(Charsets.UTF_8).take(30000)).append("\n\n")
            }
        }
        val cfgJson = File(info.dir, "config.json")
        if (cfgJson.exists()) {
            sb.append("== config.json 关键字段 ==\n").append(cfgJson.readText(Charsets.UTF_8).take(12000)).append("\n\n")
        }
        return sb.toString()
    }

    fun qnnHtpProbeBundle(modelPath: String) {
        launchQnnTask("HTP 试加载完成") { mgr, bundle, arch ->
            if (!mgr.isReady(arch)) {
                throw IllegalStateException("HTP 试加载需要完整的 v$arch QNN 运行时（libQnnHtp + Stub + Skel）。请先在上方下载运行时或导入运行时。")
            }
            val info = bundle.resolve(modelPath)
            val handle = bundle.openBinPaths(info)
            try {
                val perBin = ArrayList<Pair<String, String>>()
                for (i in handle.paths.indices) {
                    val label = info.relNames.getOrElse(i) { "bin_$i.bin" }
                    updateQnnProgress(10 + 80 * i / maxOf(1, handle.paths.size), "试加载 $label …")
                    perBin.add(
                        label to QnnNativeBridge.safeHtpProbe(
                            mgr.runtimeDir(arch).absolutePath,
                            mgr.skelDir(arch).absolutePath,
                            arch,
                            arrayOf(handle.paths[i])
                        )
                    )
                }
                emitHtpProbeResult(info.dir.name, perBin)
            } finally {
                handle.close()
            }
        }
    }

    fun qnnHtpProbePickedFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        launchQnnTask("HTP 试加载完成") { mgr, _, arch ->
            val app = AIBoxApp.instance.applicationContext
            if (!mgr.isReady(arch)) {
                throw IllegalStateException("HTP 试加载需要完整的 v$arch QNN 运行时（libQnnHtp + Stub + Skel）。请先点上方「下载运行时」或导入运行时。")
            }
            val runtimeDir = mgr.runtimeDir(arch).absolutePath
            val skelDir = mgr.skelDir(arch).absolutePath
            val perBin = ArrayList<Pair<String, String>>()
            val targets = uris.take(16)
            targets.forEachIndexed { idx, uri ->
                val label = com.aibox.domain.inference.qnn.SafUtils.queryDisplayName(app, uri, "model_$idx.bin")
                val basePct = 5 + 85 * idx / maxOf(1, targets.size)
                updateQnnProgress(basePct, "准备 $label …")

                var isZip = label.endsWith(".zip", ignoreCase = true)
                if (!isZip) {
                    try {
                        app.contentResolver.openInputStream(uri)?.use { ins ->
                            val head = ByteArray(2)
                            if (ins.read(head) == 2) {
                                isZip = head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()
                            }
                        }
                    } catch (_: Throwable) { }
                }

                if (isZip) {
                    // 一次只解压一个 .bin 到缓存、测完立即删除：磁盘峰值占用不超过单个分片（约 1GB）
                    val tmpDir = java.io.File(app.cacheDir, "qnn_htp_probe_${System.nanoTime()}").apply { mkdirs() }
                    val beforeCount = perBin.size
                    try {
                        app.contentResolver.openInputStream(uri)?.use { rawIn ->
                            java.util.zip.ZipInputStream(rawIn.buffered()).use { zin ->
                                var entry = zin.nextEntry
                                while (entry != null) {
                                    if (!entry.isDirectory &&
                                        entry.name.endsWith(".bin", ignoreCase = true) &&
                                        !entry.name.contains("__MACOSX")
                                    ) {
                                        val entryBase = java.io.File(entry.name).name
                                        val tmpBin = java.io.File(tmpDir, "${perBin.size}_$entryBase")
                                        try {
                                            val buf = ByteArray(256 * 1024)
                                            java.io.FileOutputStream(tmpBin).use { fos ->
                                                while (true) {
                                                    val n = zin.read(buf)
                                                    if (n <= 0) break
                                                    fos.write(buf, 0, n)
                                                }
                                            }
                                            updateQnnProgress(basePct, "试加载 $entryBase …")
                                            val r = QnnNativeBridge.safeHtpProbe(runtimeDir, skelDir, arch, arrayOf(tmpBin.absolutePath))
                                            perBin.add("$label → ${entry.name}" to r)
                                        } catch (t: Throwable) {
                                            val msg = org.json.JSONObject.quote(t.message ?: t.javaClass.simpleName)
                                            perBin.add("$label → ${entry.name}" to "{\"ok\":false,\"stage\":\"extract\",\"error\":$msg}")
                                        } finally {
                                            tmpBin.delete()
                                        }
                                    }
                                    entry = zin.nextEntry
                                }
                            }
                        }
                        if (perBin.size == beforeCount) {
                            perBin.add(label to "{\"ok\":false,\"error\":\"ZIP 内未找到 .bin context 二进制\"}")
                        }
                    } finally {
                        tmpDir.deleteRecursively()
                    }
                } else {
                    // 复制到临时实体文件再 mmap，避免 HTP 加载器对 /proc/self/fd 路径或 SAF 描述符的兼容问题
                    val tmpBin = java.io.File(app.cacheDir, "qnn_htp_probe_one_${System.nanoTime()}.bin")
                    try {
                        val ins = app.contentResolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选文件")
                        ins.use { input -> tmpBin.outputStream().use { output -> input.copyTo(output, 256 * 1024) } }
                        updateQnnProgress(basePct, "试加载 $label …")
                        val r = QnnNativeBridge.safeHtpProbe(runtimeDir, skelDir, arch, arrayOf(tmpBin.absolutePath))
                        perBin.add(label to r)
                    } catch (t: Throwable) {
                        val msg = org.json.JSONObject.quote(t.message ?: t.javaClass.simpleName)
                        perBin.add(label to "{\"ok\":false,\"stage\":\"copy\",\"error\":$msg}")
                    } finally {
                        tmpBin.delete()
                    }
                }
            }
            emitHtpProbeResult("所选文件（${targets.size} 项）", perBin)
        }
    }

    private fun emitHtpProbeResult(title: String, perBin: List<Pair<String, String>>) {
        val pretty = StringBuilder()
        val arr = org.json.JSONArray()
        var passCount = 0
        pretty.append("对象：").append(title).append("\n")
        pretty.append("说明：逐个将 context binary 交给 HTP 后端 contextCreateFromBinary 并 graphRetrieve，随后立即释放；不执行推理，每次只在内存保留一个分片。\n\n")
        for ((label, raw) in perBin) {
            val rootObj = try { org.json.JSONObject(raw) } catch (_: Throwable) { org.json.JSONObject().put("ok", false).put("error", raw) }
            val binsArr = rootObj.optJSONArray("bins")
            val b0 = if (binsArr != null && binsArr.length() > 0) binsArr.optJSONObject(0) else null
            val ok = rootObj.optBoolean("ok", false) && b0?.optBoolean("ok", false) == true
            if (ok) passCount++
            pretty.append("【").append(label).append("】").append(if (ok) "可加载（成功）" else "未通过").append("\n")
            if (!rootObj.optBoolean("ok", false)) {
                val fullErr = rootObj.optString("error")
                pretty.append("  阶段：").append(rootObj.optString("stage", "runtime")).append("\n")
                pretty.append("  原因：").append(fullErr.take(1500)).append(if (fullErr.length > 1500) "\n  …（完整错误见「复制完整报告」）" else "").append("\n")
            } else if (b0 != null) {
                if (!b0.optBoolean("ok", false)) {
                    val fullErr = b0.optString("error")
                    pretty.append("  阶段：").append(b0.optString("stage")).append("\n")
                    pretty.append("  原因：").append(fullErr.take(1500)).append(if (fullErr.length > 1500) "\n  …（完整错误与全部尝试见「复制完整报告」）" else "").append("\n")
                    if (b0.has("loadMs")) pretty.append("  已尝试总耗时：").append(b0.optLong("loadMs")).append(" ms\n")
                    val atts = b0.optJSONArray("attempts")
                    if (atts != null && atts.length() > 0) {
                        val lastAtt = atts.optJSONObject(atts.length() - 1)
                        val lt = lastAtt?.optString("htpLogs", "").orEmpty()
                        if (lt.isNotBlank()) pretty.append("  最后一次尝试的 HTP 日志：\n").append(lt.take(3500)).append("\n")
                    }
                } else {
                    pretty.append("  加载路径：").append(b0.optString("usedMode")).append("\n")
                    pretty.append("  大小：").append(b0.optLong("sizeMb")).append(" MiB，加载耗时 ").append(b0.optLong("loadMs"))
                        .append(" ms，释放耗时 ").append(b0.optLong("contextFreeMs")).append(" ms\n")
                    val gs = b0.optJSONArray("graphs")
                    val gn = gs?.length() ?: 0
                    pretty.append("  graphRetrieve：").append(gn).append(" 个图，全部检索成功 = ").append(b0.optBoolean("allGraphsRetrieved")).append("\n")
                    if (gs != null) {
                        for (i in 0 until minOf(gn, 10)) {
                            val g = gs.optJSONObject(i) ?: continue
                            pretty.append("    · ").append(g.optString("name")).append("（输入 ").append(g.optInt("inputs"))
                                .append(" / 输出 ").append(g.optInt("outputs")).append("）\n")
                        }
                    }
                }
            }
            val adsp = rootObj.optString("adspPath", "")
            if (adsp.isNotBlank()) pretty.append("  ADSP_LIBRARY_PATH：").append(adsp).append("\n")
            if (rootObj.optString("loadNotes", "").isNotBlank()) pretty.append("  运行时备注：").append(rootObj.optString("loadNotes")).append("\n")
            pretty.append("\n")
            arr.put(org.json.JSONObject().put("label", label).put("result", rootObj))
        }
        val summary = "HTP 试加载：通过 $passCount / ${perBin.size}（仅加载与检索，未执行推理）"
        val outRoot = org.json.JSONObject()
            .put("ok", passCount == perBin.size && perBin.isNotEmpty())
            .put("summary", summary)
            .put("results", arr)
        val rawJson = outRoot.toString(2)
        _qnn.value = _qnn.value.copy(
            inspectDialogVisible = true,
            inspectTitle = "HTP 试加载结果",
            inspectPretty = (summary + "\n\n" + pretty.toString()).take(180000),
            inspectRaw = rawJson,
            inspectReport = (summary + "\n\n" + pretty.toString() + "\n完整 JSON:\n" + rawJson).take(400000)
        )
    }

    private fun emitInspectResult(title: String, perBin: List<Pair<String, String>>, extras: String) {
        val combinedBins = org.json.JSONArray()
        val pretty = StringBuilder()
        pretty.append("对象：").append(title).append("\n\n")

        for ((binName, raw) in perBin) {
            val obj = org.json.JSONObject(raw)
            val wrapped = org.json.JSONObject()
                .put("bin", binName)
                .put("result", obj)
            combinedBins.put(wrapped)

            val ok = obj.optBoolean("ok", false)
            pretty.append("【文件】").append(binName).append("\n")
            if (!ok) {
                pretty.append("  读取失败：").append(obj.optString("error")).append("\n\n")
                continue
            }
            val graphs = obj.optJSONArray("graphs")
            val n = graphs?.length() ?: 0
            pretty.append("  图数量：").append(n).append("\n")
            if (graphs != null) {
                for (i in 0 until minOf(n, 20)) {
                    val g = graphs.optJSONObject(i) ?: continue
                    pretty.append("  · 图名：").append(g.optString("name")).append("\n")
                    appendTensorList(pretty, "输入", g.optJSONArray("inputs"))
                    appendTensorList(pretty, "输出", g.optJSONArray("outputs"))
                }
                if (n > 20) pretty.append("  …（其余 ").append(n - 20).append(" 个图见完整 JSON）\n")
            }
            pretty.append("\n")
        }

        val outRoot = org.json.JSONObject()
            .put("ok", true)
            .put("note", "每个 bin 独立读取 metadata（含 name/dims/dataType/scale/offset）")
            .put("bins", combinedBins)
        val rawJson = outRoot.toString(2)

        _qnn.value = _qnn.value.copy(
            inspectDialogVisible = true,
            inspectTitle = title,
            inspectPretty = (pretty.toString() + "\n" + extras).take(180000),
            inspectRaw = rawJson,
            inspectReport = (extras + "\n== 图签名（含维度/类型/量化参数）==\n" + pretty.toString() + "\n完整 JSON:\n" + rawJson).take(400000)
        )
    }

    private fun appendTensorList(sb: StringBuilder, label: String, arr: org.json.JSONArray?) {
        val cnt = arr?.length() ?: 0
        sb.append("    ").append(label).append("(").append(cnt).append("):\n")
        if (arr == null) return
        for (j in 0 until minOf(cnt, 80)) {
            val t = arr.optJSONObject(j) ?: continue
            val dims = t.optJSONArray("dims")?.let { da -> (0 until da.length()).joinToString(", ", "[", "]") { da.optInt(it).toString() } } ?: "[]"
            sb.append("      - ").append(t.optString("name"))
                .append(" dims=").append(dims)
                .append(" dtype=0x").append(String.format(java.util.Locale.US, "%04x", t.optInt("dataType")))
            if (t.has("scale")) {
                sb.append(" scale=").append(t.optDouble("scale")).append(" offset=").append(t.optInt("offset"))
            }
            sb.append("\n")
        }
        if (cnt > 80) sb.append("      …（其余 ").append(cnt - 80).append(" 个见完整 JSON）\n")
    }

    fun dismissQnnInspect() {
        _qnn.value = _qnn.value.copy(inspectDialogVisible = false)
    }

    /** 清除错误提示 */
    fun clearError() {
        _ui.value = _ui.value.copy(error = null)
    }

    // ===================================================
    // 云端模型（作为独立“模型”）
    // ===================================================

    /** 选中一个云端模型：先卸载本地模型，再写入配置并启用云端。 */
    fun activateCloud(profile: com.aibox.data.repo.CloudModelProfile) {
        viewModelScope.launch {
            if (_ui.value.loading) return@launch
            _ui.value = _ui.value.copy(loading = true, error = null)
            try {
                unloadCurrentSilently()
                settings.saveCloud(container.cloudModelRepository.toConfig(profile, enabled = true))
                engine.setCloudEnabled(true, profile.name)
                container.cloudModelRepository.setActive(profile.id)
                LogSystem.info("aibox.ui.models", "cloud model activated: ${profile.name} (${profile.model})")
            } catch (t: Throwable) {
                LogSystem.error("aibox.ui.models", "activateCloud failed", t)
                _ui.value = _ui.value.copy(error = "云端模型启用失败: ${t.message}")
            } finally {
                _ui.value = _ui.value.copy(loading = false)
            }
        }
    }

    fun deleteCloud(profile: com.aibox.data.repo.CloudModelProfile) {
        viewModelScope.launch {
            runCatching {
                container.cloudModelRepository.delete(profile.id)
                if (_ui.value.activeCloudId == profile.id) {
                    engine.setCloudEnabled(false)
                }
            }.onFailure { LogSystem.warn("aibox.ui.models", "deleteCloud failed: ${it.message}") }
        }
    }

    /** 删除整个供应商分组（供应商卡上的删除：一次删掉该组所有模型）。 */
    fun deleteCloudGroup(providerId: String, baseUrl: String) {
        viewModelScope.launch {
            runCatching {
                val active = container.cloudModelRepository.list().firstOrNull {
                    it.id == _ui.value.activeCloudId
                }
                val activeInGroup = active != null &&
                    active.providerId == providerId && active.baseUrl.trim() == baseUrl.trim()
                container.cloudModelRepository.deleteGroup(providerId, baseUrl)
                if (activeInGroup) engine.setCloudEnabled(false)
            }.onFailure { LogSystem.warn("aibox.ui.models", "deleteCloudGroup failed: ${it.message}") }
        }
    }

    /** 切换云端模型的显示/隐藏（Provider 化：仅改本地 visible 偏好，不删配置）。 */
    fun setCloudVisible(id: Long, visible: Boolean) {
        viewModelScope.launch {
            runCatching { container.cloudModelRepository.setVisible(id, visible) }
                .onFailure { LogSystem.warn("aibox.ui.models", "setCloudVisible failed: ${it.message}") }
        }
    }

    // ---------------- 余额查询与低额提醒（自动 30 分钟冷却 + 手动立即刷新） ----------------

    data class GroupBalanceState(
        val loading: Boolean = false,
        val text: String = "",
        val lowBadge: String? = null,
        val updatedAt: Long = 0L
    )

    private val _balances = MutableStateFlow<Map<String, GroupBalanceState>>(emptyMap())
    val balances: StateFlow<Map<String, GroupBalanceState>> = _balances.asStateFlow()

    private fun groupKeyOf(p: com.aibox.data.repo.CloudModelProfile): String =
        "${p.providerId}|${p.baseUrl.trim()}"

    fun checkBalancesAuto() {
        val groups = _ui.value.cloudModels.filter { !it.isImage }.groupBy { groupKeyOf(it) }
        val prefs = AIBoxApp.instance.getSharedPreferences("cloud_balance_auto", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        groups.forEach { (key, list) ->
            val rep = list.firstOrNull { it.balanceAlertEnabled } ?: return@forEach
            val last = prefs.getLong("last_$key", 0L)
            if (now - last < 30 * 60_000L) return@forEach
            queryGroupBalance(key, rep, auto = true, prefs)
        }
    }

    fun refreshGroupBalance(rep: com.aibox.data.repo.CloudModelProfile) {
        val prefs = AIBoxApp.instance.getSharedPreferences("cloud_balance_auto", android.content.Context.MODE_PRIVATE)
        queryGroupBalance(groupKeyOf(rep), rep, auto = false, prefs)
    }

    private fun queryGroupBalance(
        key: String,
        rep: com.aibox.data.repo.CloudModelProfile,
        auto: Boolean,
        prefs: android.content.SharedPreferences
    ) {
        if (_balances.value[key]?.loading == true) return
        viewModelScope.launch {
            val prev = _balances.value[key]
            _balances.value = _balances.value + (key to (prev?.copy(loading = true) ?: GroupBalanceState(loading = true)))
            val b = com.aibox.domain.cloud.CloudBalance.query(
                profileId = rep.providerId,
                baseUrl = rep.baseUrl,
                apiKey = rep.apiKey,
                providerName = rep.displayProviderName,
                balancePath = rep.balancePath
            )
            prefs.edit().putLong("last_$key", System.currentTimeMillis()).apply()
            val low = if (b != null && b.amount != null && rep.balanceAlertEnabled &&
                (b.amount <= rep.balanceAlertThreshold || !b.available)
            ) "余额偏低 ${b.shortAmountText() ?: ""}".trim() else null
            val text = when {
                b == null -> "查询失败：未返回结果"
                b.reason == com.aibox.domain.cloud.CloudBalance.Reason.OK -> b.summary
                auto && b.reason == com.aibox.domain.cloud.CloudBalance.Reason.UNSUPPORTED -> prev?.text.orEmpty()
                else -> b.hint
            }
            _balances.value = _balances.value + (key to GroupBalanceState(
                loading = false,
                text = text,
                lowBadge = low,
                updatedAt = System.currentTimeMillis()
            ))
        }
    }
}
