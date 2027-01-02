package com.aibox.domain.inference

import android.util.Log
import com.aibox.infra.jni.NativeBridge
import com.aibox.util.CpuInfo
import com.aibox.util.ThermalMonitor
import com.aibox.domain.inference.qnn.QnnHtpBackend
import com.aibox.domain.inference.qnn.QnnModelBundle
import com.aibox.domain.inference.qnn.QnnNativeBridge
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 推理引擎统一入口。
 *
 * - 维护当前 Backend 实例，按 [InferenceConfig.backend] 切换。
 * - 把 [MemoryOptimizer] 与 [ThermalGovernor] 注入到当前 Backend。
 * - 暴露 stats 流，UI 实时显示。
 * - 后端回退顺序：用户选择 → NPU → Vulkan → OpenCL → CPU
 *   某一级后端加载失败时自动 fallback 到下一级，保证推理总可用。
 *
 * 单例，App 生命周期内唯一。线程安全。
 */
class InferenceEngine(
    private val nativeBridge: NativeBridge,
    private val thermalMonitor: ThermalMonitor,
    private val cpuInfo: CpuInfo,
    private val appContext: android.content.Context? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(BackendStats(0f, 0, 0, 0L, 0, BackendType.CPU))
    val stats: StateFlow<BackendStats> = _stats.asStateFlow()

    private val memoryOptimizer = MemoryOptimizer(nativeBridge)
    private val thermalGovernor = ThermalGovernor(thermalMonitor)
    private val gpuGuard = GpuGuard(appContext)

    /** 云端对话服务，由 AppContainer 在工具层就绪后注入。 */
    @Volatile private var cloudService: com.aibox.domain.cloud.CloudChatService? = null

    /** AppContainer 完成工具注册后调用，把云端能力接到引擎上。 */
    fun attachCloudService(service: com.aibox.domain.cloud.CloudChatService) {
        cloudService = service
    }

    /**
     * 开启/关闭云端模型。
     *
     * 开启后 [completionChat] 会优先走云端，本地模型的状态保持不变；
     * 关闭后回到本地模型（或未加载状态）。
     */
    fun setCloudEnabled(on: Boolean, displayName: String? = null) {
        val svc = cloudService ?: return
        svc.setEnabled(on)
        if (on) {
            _state.value = _state.value.copy(
                loaded = true,
                modelPath = displayName?.takeIf { it.isNotBlank() }?.let { "cloud:$it" } ?: "cloud",
                error = null
            )
        } else if (currentBackend == null && !v2Active) {
            _state.value = EngineState()
        }
    }

    /** 当前是否是云端模式（用于 UI 展示模型名/后端标签）。 */
    fun isCloudActive(): Boolean = cloudService?.enabled == true

    @Volatile private var currentBackend: Backend? = null
    @Volatile private var currentModelPath: String? = null
    @Volatile private var effectiveBackend: BackendType = BackendType.CPU

    /**
     * V2 路径状态镜像:当通过 V2(插件)加载模型时,V1 路径不变,
     * 但 UI 需要知道"已经加载了某个模型"。
     *
     * 通过 [setV2Active] 设置,UI 订阅 [state] 时会看到 loaded=true + modelPath + backend=VULKAN 占位。
     * 调用 [completionChat] 时若 V2 激活,会调 [v2CompletionDelegate] 而非 V1 backend。
     */
    @Volatile private var v2Active: Boolean = false
    @Volatile private var v2ModelPath: String? = null
    @Volatile private var v2BackendLabel: String = "v2-plugin"

    /** V2 推理回调,由 ModelsViewModel 设置(通过 setV2Active)。 */
    @Volatile private var v2CompletionDelegate: (suspend (List<NativeBridge.ChatMsg>, Boolean, (String) -> Unit, (String) -> Unit) -> Unit)? = null

    /**
     * 标记 V2 路径已激活/失活。由 ModelsViewModel.loadV2 调用。
     * - activate=true: 设置 v2Active + v2ModelPath,让 state.loaded=true
     * - activate=false: 清空,让 state.loaded=false
     *
     * @param delegate V2 推理回调,签名同 completionChat。null 表示仅激活状态(不推理)。
     */
    fun setV2Active(
        activate: Boolean,
        modelPath: String? = null,
        backendLabel: String = "v2-plugin",
        delegate: (suspend (List<NativeBridge.ChatMsg>, Boolean, (String) -> Unit, (String) -> Unit) -> Unit)? = null
    ) {
        if (activate) {
            v2Active = true
            v2ModelPath = modelPath
            v2BackendLabel = backendLabel
            v2CompletionDelegate = delegate
            _state.value = _state.value.copy(
                loaded = true,
                modelPath = modelPath,
                backend = effectiveBackend,  // 保留原值,UI 通过 v2BackendLabel 区分
                config = _state.value.config,
                error = null
            )
        } else {
            v2Active = false
            v2ModelPath = null
            v2BackendLabel = "v2-plugin"
            v2CompletionDelegate = null
            _state.value = EngineState()
        }
    }

    /**
     * 后端回退链：只尊重用户显式选择，绝不「选了 NPU 却静默跑去 GPU」。
     *
     * 旧实现把 NPU → Vulkan → OpenCL → CPU 无条件塞进每条链，NPU 加载失败时
     * 直接落到 Vulkan，UI 只显示加载成功且错误被吞掉，用户完全不知道自己根本
     * 没跑在 NPU 上。现在：
     * - NPU / QNN 是显式加速器选择，失败直接把原生原因报出来，不自动换 backend；
     * - Vulkan / OpenCL 失败只兜底 CPU（不再绕道另一个 GPU 后端）；
     * - CPU 只走 CPU。
     */
    private fun fallbackChain(userChoice: BackendType): List<BackendType> = when (userChoice) {
        BackendType.NPU, BackendType.QNN -> listOf(userChoice)
        BackendType.CPU -> listOf(BackendType.CPU)
        BackendType.VULKAN, BackendType.OPENCL -> listOf(userChoice, BackendType.CPU)
    }

    /** 切换后端 + 加载模型。按回退链尝试，全部失败才报错。 */
    suspend fun loadModel(modelPath: String, config: InferenceConfig): Result<Unit> = withContext(Dispatchers.Default) {
        mutex.withLock {
            runCatching {
                val isQnnBundle = QnnModelBundle.isQnnBundleModel(modelPath)
                val loadConfig = if (isQnnBundle) config.copy(backend = BackendType.QNN) else config
                val tuned = thermalGovernor.tuneConfig(loadConfig)
                val chain = fallbackChain(tuned.backend)
                LogSystem.info("aibox.inference.engine", "InferenceEngine: loadModel ${modelPath.substringAfterLast('/')} chain=$chain")

                // 加载前内存预检：放不下就直接给可读原因，而不是等系统 OOM kill
                MemoryGuard.canLoad(appContext, modelPath).getOrElse { e ->
                    error(e.message ?: "内存不足")
                }

                var lastError: String? = null
                var loadedBackend: Backend? = null
                var loadedType: BackendType = BackendType.CPU

                for (type in chain) {
                    if (!isBackendAvailable(type)) {
                        LogSystem.info("aibox.inference.engine", "InferenceEngine: $type not available, skip")
                        continue
                    }
                    if ((type == BackendType.VULKAN || type == BackendType.OPENCL) && gpuGuard.isVulkanBlocked()) {
                        // 上一次（或连续两次）GPU 推理把进程带崩了，本次启动不再尝试，
                        // 否则用户每次点开始都会闪退一次。
                        LogSystem.warn("aibox.inference.engine", "InferenceEngine: $type 被崩溃护栏禁用，跳过")
                        lastError = "$type: 连续崩溃已自动禁用"
                        continue
                    }
                    LogSystem.info("aibox.inference.engine", "InferenceEngine: trying $type ...")
                    // GPU 驱动崩溃最常发生在 load 阶段（设备初始化 / 权重搬运），而非只有推理期。
                    // native 层 try-catch 抓不住 SIGSEGV，进程会直接消失；因此必须在 load 之前
                    // 同步落盘 in-flight 标记，让下次启动的 GpuGuard 能累计 strike 并回退 CPU，
                    // 否则会出现「每次加载 Vulkan 都闪退、反复重试」的死循环。
                    val guardedByGpu = type == BackendType.VULKAN || type == BackendType.OPENCL
                    if (guardedByGpu) gpuGuard.onInferenceStart(type)
                    var loadedOk = false
                    try {
                        runCatching {
                            // 每次尝试都先卸载旧的
                            currentBackend?.close()
                            currentBackend = null
                            val backend = createBackend(type)
                            if (!backend.isAvailable()) {
                                error("后端 $type isAvailable()=false")
                            }
                            val ok = backend.load(modelPath, tuned)
                            if (!ok) {
                                // 原生层的真实失败原因（Vulkan 设备初始化异常等）在这里带出来，
                                // 否则用户只看到「闪退」而没有任何线索
                                val qnnErr = (backend as? QnnHtpBackend)?.lastError
                                val nativeErr = qnnErr?.takeIf { it.isNotBlank() } ?: runCatching { nativeBridge.nativeLastError() }.getOrDefault("")
                                error("load() returned false" + if (nativeErr.isNotBlank()) ": $nativeErr" else "")
                            }
                            loadedBackend = backend
                            loadedType = type
                            loadedOk = true
                            LogSystem.info("aibox.inference.engine", "InferenceEngine: $type load OK")
                        }.onFailure {
                            lastError = "$type: ${it.message}"
                            LogSystem.error("aibox.inference.engine", "InferenceEngine: $type failed: ${it.message}", it)
                        }
                    } finally {
                        // 进程没崩（正常返回，哪怕 load 失败）就清标记；
                        // 若在此处之前 SIGSEGV，标记残留，由下次启动的 GpuGuard 处理。
                        if (guardedByGpu) gpuGuard.onInferenceEnd(type, clearedSuccessfully = loadedOk)
                    }
                    if (loadedBackend != null) break
                }

                if (loadedBackend == null) {
                    val nativeErr = runCatching { nativeBridge.nativeLastError() }.getOrDefault("")
                    error("所有后端加载失败：$lastError" + if (nativeErr.isNotBlank()) "\n原生原因：$nativeErr" else "")
                }

                // 加载后复核：整体内存已经贴着上限的话，继续推理必然被 OOM kill，
                // 不如立刻卸载并明确告诉用户怎么调。
                MemoryGuard.postLoadProblem(appContext)?.let { problem ->
                    runCatching { loadedBackend?.close() }
                    error(problem)
                }

                currentBackend = loadedBackend
                currentModelPath = modelPath
                effectiveBackend = loadedType
                _state.value = _state.value.copy(
                    loaded = true,
                    modelPath = modelPath,
                    backend = loadedType,
                    config = tuned,
                    error = null
                )
                LogSystem.info("aibox.inference.engine", "InferenceEngine: loaded ${modelPath.substringAfterLast('/')} via ${loadedType}")
                // 视觉组件（mmproj）：模型加载成功后同目录自动挂载；视觉编码走 Vulkan，失败由 native 回退 CPU。
                // QNN AOT 包不走 llama/mtmd，跳过。
                if (loadedType != BackendType.QNN) {
                    // 先卸载上一模型残留的 mmproj，防止纯文本模型误用上一模型的视觉组件
                    runCatching { nativeBridge.mmprojUnload() }
                    val mm = runCatching { MmprojStore.resolveForModel(appContext, modelPath) }.getOrNull()
                    if (mm != null) {
                        val ok = runCatching { nativeBridge.mmprojLoad(mm.absolutePath, true) }.getOrDefault(false)
                        val vision = runCatching { nativeBridge.mmprojSupportsVision() }.getOrDefault(false)
                        LogSystem.info("aibox.vision", "mmproj ${mm.name}: loaded=$ok vision=$vision")
                    } else {
                        LogSystem.info("aibox.vision", "未找到配套 mmproj，本次按纯文本模型运行")
                    }
                }
                Unit
            }.onFailure {
                LogSystem.error("aibox.inference.engine", "load failed", it)
                _state.value = _state.value.copy(loaded = false, error = it.message)
            }
        }
    }

    suspend fun completion(
        prompt: String,
        onToken: (String) -> Unit,
        onStop: (String) -> Unit
    ) {
        val backend = currentBackend ?: run {
            onStop("no_model"); return
        }
        if (!backend.isLoaded()) { onStop("no_model"); return }
        thermalGovernor.beforeCompletion(backend)
        withInferenceBoost {
            try {
                backend.completion(prompt, onToken, onStop)
            } catch (t: Throwable) {
                LogSystem.error("aibox.inference.engine", "completion threw", t)
                onStop("exception: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    /**
     * 后台预编码图片到视觉 embedding 缓存（不占用文本推理槽，仅在视觉组件就绪时有效）。
     * 返回本次新编码成功的图片张数。
     */
    fun preencodeImages(paths: List<String>): Int {
        if (paths.isEmpty() || isCloudActive()) return 0
        return runCatching { nativeBridge.llamaPreencodeImages(paths.toTypedArray()) }.getOrDefault(0)
    }

    /** 本地模型模板能力 JSON：{"native_jinja":bool,"supports_tools":bool,...} */
    fun localChatTemplateInfo(): String = runCatching {
        if (isCloudActive()) "{\"native_jinja\":false,\"supports_tools\":false}" else nativeBridge.llamaChatTemplateInfo()
    }.getOrDefault("{\"native_jinja\":false,\"supports_tools\":false}")

    /** 本地模型工具协议风格（0=Qwen,1=Llama3,2=Mistral,3=通用）；非本地返回 0。 */
    fun localToolStyle(): Int = runCatching {
        if (isCloudActive()) 0 else nativeBridge.llamaToolStyle()
    }.getOrDefault(0)

    suspend fun completionChat(
        messages: List<com.aibox.infra.jni.NativeBridge.ChatMsg>,
        thinkingMode: Boolean,
        onToken: (String) -> Unit,
        onStop: (String) -> Unit,
        onFailure: (com.aibox.data.model.FailureInfo) -> Unit = { f -> onStop("exception: ${f.providerMessage.ifBlank { f.title }}") },
        onUsage: (promptTokens: Int, sentChars: Int) -> Unit = { _, _ -> },
        chatSessionId: Long = 0L,
        toolAllowlist: Set<String>? = null,
        extraTools: List<com.aibox.domain.tool.ToolFunctionSchema> = emptyList(),
        terminalToolNames: Set<String> = emptySet(),
        thinkingLevelOverride: String? = null,
        disableNativeWeb: Boolean = false,
        /** 本地工具协议轮：开启 <tool_call> 内免重复惩罚采样与 </tool_call> 早停（云端忽略）。 */
        toolMode: Boolean = false,
        /** 传给模型原生 Jinja 模板的 OpenAI tools JSON（模板原生支持 tools 时使用）。 */
        localToolsJson: String = "",
        reasoningEffort: String = "",
    ) {
        // 云端模式优先：工具循环在 CloudChatService 内完成，本地后端完全不动
        val cloud = cloudService
        if (cloud != null && cloud.enabled) {
            withInferenceBoost {
                try {
                    cloud.chat(
                        messages = messages,
                        onToken = onToken,
                        onStop = onStop,
                        onFailure = onFailure,
                        onUsage = onUsage,
                        chatSessionId = chatSessionId,
                        toolAllowlist = toolAllowlist,
                        extraTools = extraTools,
                        terminalToolNames = terminalToolNames,
                        thinkingLevelOverride = thinkingLevelOverride,
                        disableNativeWeb = disableNativeWeb,
                    )
                } catch (t: kotlinx.coroutines.CancellationException) {
                    onStop("user_cancelled")
                } catch (t: Throwable) {
                    LogSystem.error("aibox.inference.engine", "cloud completionChat threw", t)
                    onFailure(com.aibox.domain.cloud.CloudErrorParser.fromThrowable(t, "", ""))
                }
            }
            return
        }

        // V2 路径优先:若 v2Active,直接调 delegate
        if (v2Active) {
            val delegate = v2CompletionDelegate
            if (delegate != null) {
                withInferenceBoost {
                    try {
                        delegate(messages, thinkingMode, onToken, onStop)
                    } catch (t: Throwable) {
                        LogSystem.error("aibox.inference.engine", "V2 completionChat threw", t)
                        onStop("exception: ${t.message ?: t.javaClass.simpleName}")
                    }
                }
                return
            } else {
                onStop("v2_active_but_no_delegate")
                return
            }
        }
        // V1 路径
        val backend = currentBackend ?: run {
            onStop("no_model"); return
        }
        if (!backend.isLoaded()) { onStop("no_model"); return }
        runCatching { nativeBridge.llamaSetToolMode(toolMode) }
        thermalGovernor.beforeCompletion(backend)
        withInferenceBoost {
            try {
                backend.completionChat(messages, thinkingMode, onToken, onStop, localToolsJson, reasoningEffort, chatSessionId)
            } catch (t: Throwable) {
                LogSystem.error("aibox.inference.engine", "completionChat threw", t)
                onStop("exception: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    /**
     * 推理期间的性能优化包装：
     * 1. 持有 PARTIAL_WAKE_LOCK，防止设备 doze 导致推理中断
     * 2. 提升当前线程优先级到 URGENT_DISPLAY，减少调度延迟
     */
    private suspend inline fun <T> withInferenceBoost(block: () -> T): T {
        // 先落盘「推理进行中」标记：若 GPU 驱动把进程带走，下次启动能识别崩溃，
        // 连续两次就自动回退 CPU（见 GpuGuard）。
        gpuGuard.onInferenceStart(effectiveBackend)
        // 获取 wake lock
        val pm = appContext?.getSystemService(android.content.Context.POWER_SERVICE)
                as? android.os.PowerManager
        var wakeLock: android.os.PowerManager.WakeLock? = null
        try {
            wakeLock = pm?.newWakeLock(
                android.os.PowerManager.PARTIAL_WAKE_LOCK,
                "aibox:infer"
            )?.apply {
                // 10 分钟兜底：端侧一次回复通常几分钟内完成。相比原来的 60s，
                // 长回复/慢 NPU 不会被 doze 冻结导致中途停止；finally 里会 release，不泄漏。
                acquire(10 * 60 * 1000L)
            }
        } catch (_: Throwable) {}

        // 前台服务：切后台/息屏时提升进程优先级，避免被系统回收导致回复中断。
        if (appContext != null) {
            com.aibox.infra.inference.InferenceForegroundService.start(appContext!!)
        }

        // 提升线程优先级
        val oldPriority = try {
            android.os.Process.getThreadPriority(android.os.Process.myTid())
        } catch (_: Throwable) { 0 }
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
        } catch (_: Throwable) {}

        try {
            return block()
        } finally {
            gpuGuard.onInferenceEnd(effectiveBackend)
            try { android.os.Process.setThreadPriority(oldPriority) } catch (_: Throwable) {}
            try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) {}
            if (appContext != null) {
                com.aibox.infra.inference.InferenceForegroundService.stop(appContext!!)
            }
        }
    }

    fun interrupt() {
        cloudService?.cancel()
        currentBackend?.interrupt()
    }

    /**
     * 系统内存紧张回调（由 Application.onTrimMemory 转发）。
     *
     * 后台保活：切到后台时系统会频繁发 RUNNING_LOW，如果在这里 interrupt，
     * 就会出现"后台 AI 回复中途就停了"。现在改为：
     * - 任何 level 都不再主动中断正在进行的推理（推理期间有前台服务 + WakeLock 保活）；
     * - 仅在 CRITICAL 时释放"非活跃"的内存池缓存，不碰正在加载的模型/生成中的张量。
     * 真正扛不住时由系统回收，下次启动靠 GpuGuard / CrashHandler 识别并降级。
     */
    fun onTrimMemory(level: Int) {
        LogSystem.warn("aibox.memory", "onTrimMemory(level=$level, 不中断推理)")
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            // 只收缩空闲 KV cache（keepTokens 保留最近上下文），不释放正在使用的内存，
            // 也不会中断生成。这样既回收了大头内存，又不丢当前回复。
            runCatching { memoryOptimizer.shrinkIfIdle(0L, 512) }
        }
    }

    /**
     * 卸载模型。
     *
     * 必须切到 IO 线程：close() 会阻塞在 native 的 g_mutex 上，
     * 如果调用方在 Main 线程（ModelsViewModel.activate 就是），整个 UI 会僵住。
     */
    suspend fun unload() = withContext(Dispatchers.IO) {
        cloudService?.setEnabled(false)
        mutex.withLock {
            currentBackend?.close()
            currentBackend = null
            currentModelPath = null
            memoryOptimizer.releaseAll()
            _state.value = EngineState()
        }
    }

    /** 启动后 1s 一次刷新 stats（UI 用） */
    init {
        scope.launch {
            while (true) {
                val b = currentBackend
                if (b != null && b.isLoaded()) {
                    val s = b.stats()
                    _stats.value = s.copy(
                        thermalPercent = thermalMonitor.thermalPercent(),
                        backend = effectiveBackend
                    )
                }
                kotlinx.coroutines.delay(1000)
            }
        }
    }

    private fun createBackend(type: BackendType): Backend = when (type) {
        BackendType.CPU    -> CpuBackend(nativeBridge, memoryOptimizer, thermalGovernor, cpuInfo)
        BackendType.VULKAN -> VulkanBackend(nativeBridge, memoryOptimizer, thermalGovernor, cpuInfo)
        BackendType.NPU    -> NpuBackend(nativeBridge, memoryOptimizer, thermalGovernor, cpuInfo, appContext)
        BackendType.OPENCL -> OpenClBackend(nativeBridge, memoryOptimizer, thermalGovernor, cpuInfo)
        BackendType.QNN    -> QnnHtpBackend(appContext)
    }

    /**
     * 获取一个 V1 Backend 实例（用于 V1BackendAdapter 包装为 V2）。
     *
     * - 不重复创建：当前 active backend 直接返回，否则按需创建
     * - 不强制 load：返回的 Backend 实例可能是"未加载"状态，调用方需自行 load
     * - 设备不可用返回 null
     *
     * 这是 V1/V2 共存期间的过渡 API，V1 重写为 V2 native 后可移除。
     */
    fun getBackend(type: BackendType): Backend? {
        return try {
            if (!isBackendAvailable(type)) return null
            // 复用当前已加载的 backend（如果 type 匹配）
            // 否则创建新实例（不 load）
            createBackend(type)
        } catch (_: Throwable) {
            null
        }
    }

    /** 探测某后端在当前设备/构建下是否可用（不创建实例，避免资源泄漏） */
    private fun isBackendAvailable(type: BackendType): Boolean = when (type) {
        BackendType.CPU    -> true
        BackendType.VULKAN -> runCatching { nativeBridge.vulkanAvailable() }.getOrDefault(false)
        BackendType.NPU    -> runCatching {
            // FastRPC 节点 + APK 内 HTP skel 存在即可；不触发 hexagon backend 加载，
            // 否则会过早固化虚拟会话 env，导致加载模型时按体积算出的会话数失效。
            val hasSkel = appContext?.assets?.list("hexagon")?.any { it.endsWith(".so") } == true
            hasSkel && nativeBridge.fastRpcAvailable()
        }.getOrDefault(false)
        BackendType.OPENCL -> runCatching { nativeBridge.openclAvailable() }.getOrDefault(false)
        BackendType.QNN    -> appContext != null && runCatching { QnnNativeBridge.isAvailable() }.getOrDefault(false)
    }
}

data class EngineState(
    val loaded: Boolean = false,
    val modelPath: String? = null,
    val backend: BackendType = BackendType.CPU,
    val config: InferenceConfig = InferenceConfig(),
    val error: String? = null
)
