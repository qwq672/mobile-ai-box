package com.aibox.domain.inference

import com.aibox.infra.jni.NativeBridge
import com.aibox.infra.jni.StringCallback
import com.aibox.util.CpuInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * NPU 后端 — ggml-hexagon（高通 Hexagon HTP）。
 *
 * 不需要 QNN SDK：host 侧直接通过 FastRPC 把 `libggml-htp-vXX.so` 加载到 CDSP。
 * 但 APK 里必须带对应 DSP arch 的 skel（`assets/hexagon/`），否则加载会失败。
 * 如果 NPU 不可用，InferenceEngine 自动回退到 Vulkan/OpenCL/CPU。
 */
class NpuBackend(
    private val native: NativeBridge,
    private val mem: MemoryOptimizer,
    private val governor: ThermalGovernor,
    private val cpuInfo: CpuInfo,
    private val appContext: android.content.Context? = null
) : Backend {

    override val type = BackendType.NPU
    private var loaded = false
    private var stats = BackendStats(0f, 0, 0, 0L, 0, type)

    override fun isAvailable(): Boolean {
        return try {
            // 轻量探测：只查 skel 与 FastRPC 节点，不触发 hexagon backend 加载。
            // 真正的设备枚举在 load() 里、按当前模型设好会话 env 之后执行。
            val hasSkel = appContext?.assets?.list("hexagon")?.any { it.endsWith(".so") } == true
            hasSkel && native.fastRpcAvailable()
        } catch (e: Throwable) {
            false
        }
    }

    /**
     * 在 hexagon backend 首次加载之前部署 skel、设置 ADSP_LIBRARY_PATH 与虚拟会话数。
     *
     * ggml-hexagon 首次加载时会读取 GGML_HEXAGON_DEVICES/NDEV 并永久固化 HTP 设备列表；
     * 一旦在启动探测阶段用固定会话数提前加载，后续按模型体积计算的会话数就全部失效。
     */
    private fun prepareHexagonEnv(modelPath: String, config: InferenceConfig): Boolean {
        val skelDir = HexagonAssets.prepare(appContext) ?: run {
            com.aibox.util.log.LogSystem.warn("aibox.hexagon", "没有可用的 HTP skel，NPU 后端跳过")
            return false
        }
        runCatching { native.setAdspLibraryPath(skelDir) }
            .onFailure { com.aibox.util.log.LogSystem.warn("aibox.hexagon", "setAdspLibraryPath 失败: ${it.message}") }

        // auto 模式按模型文件体积推算会话数（大模型多会话层切分，突破单会话 3.5GB 窗口）；
        // manual 用用户设定值；off 走默认单会话。
        val sessionMode = config.npuSessionMode.ifBlank { com.aibox.domain.power.HtpSessionMode.AUTO }
        val sessionCount = when (sessionMode) {
            com.aibox.domain.power.HtpSessionMode.MANUAL ->
                config.npuSessionCount.coerceIn(1, 8)
            com.aibox.domain.power.HtpSessionMode.AUTO -> {
                val bytes = runCatching { java.io.File(modelPath).length() }.getOrDefault(0L)
                com.aibox.domain.power.HtpSessionMode.resolveSessionCount(bytes)
            }
            else -> 1
        }
        runCatching { native.setHexagonNpuSessions(sessionMode, sessionCount) }
            .onFailure { com.aibox.util.log.LogSystem.warn("aibox.hexagon", "setHexagonNpuSessions 失败: ${it.message}") }
        com.aibox.util.log.LogSystem.info(
            "aibox.hexagon",
            "虚拟会话: mode=$sessionMode count=$sessionCount"
        )
        return true
    }

    override suspend fun load(modelPath: String, config: InferenceConfig): Boolean = withContext(Dispatchers.Default) {
        if (!isAvailable()) return@withContext false
        if (!prepareHexagonEnv(modelPath, config)) return@withContext false
        // 到这里才首次加载 hexagon backend 并枚举 HTP 设备（此时 env 已与当前模型匹配）
        if (!runCatching { native.npuAvailable() }.getOrDefault(false)) {
            com.aibox.util.log.LogSystem.error(
                "aibox.hexagon",
                "HTP 设备枚举失败: ${runCatching { native.nativeLastError() }.getOrDefault("")}"
            )
            return@withContext false
        }

        runCatching { native.setHexagonPowerMode(config.htpPowerMode) }
        val gpuLayers = if (config.nGpuLayers == 0) Int.MAX_VALUE / 2 else config.nGpuLayers
        val threads = config.effectiveThreads(cpuInfo.bigCores)
        val ok = try {
            native.llamaLoad(
                modelPath = modelPath,
                backend = type.id,
                nGpuLayers = gpuLayers,
                threads = threads,
                physicalBatch = config.physicalBatch,
                batch = config.batch,
                contextLength = config.contextLength,
                kvQuant = config.kvQuant,
                forceFa = config.flashAttention || config.forceFlashAttention,
                moePolicy = config.moePolicy,
                moeCacheMb = config.moeCacheMb,
                moeCacheCpuShare = config.moeCacheCpuShare
            )
        } catch (e: Throwable) {
            com.aibox.util.log.LogSystem.error("aibox.hexagon", "NPU llamaLoad 异常: ${e.message}", e)
            false
        }
        loaded = ok
        if (ok) native.llamaSetSampler(
            config.temperature, config.topK, config.topP, config.repeatPenalty,
            config.minP, config.repeatLastN
        )
        ok
    }

    override fun isLoaded() = loaded

    override suspend fun completion(prompt: String, onToken: (String) -> Unit, onStopReason: (String) -> Unit) = withContext(Dispatchers.Default) {
        if (!loaded) { onStopReason("no_model"); return@withContext }
        val tokCb = object : StringCallback { override fun onValue(value: String) { onToken(value) } }
        val stopCb = object : StringCallback { override fun onValue(value: String) { onStopReason(value) } }
        native.llamaCompletion(prompt, tokCb, stopCb)
    }

    override suspend fun completionChat(messages: List<NativeBridge.ChatMsg>, thinkingMode: Boolean, onToken: (String) -> Unit, onStopReason: (String) -> Unit, localToolsJson: String, reasoningEffort: String, chatSessionId: Long) = withContext(Dispatchers.Default) {
        if (!loaded) { onStopReason("no_model"); return@withContext }
        val tokCb = object : StringCallback { override fun onValue(value: String) { onToken(value) } }
        val stopCb = object : StringCallback { override fun onValue(value: String) { onStopReason(value) } }
        native.llamaCompletionChatEx(messages.toTypedArray(), thinkingMode, localToolsJson, reasoningEffort, chatSessionId, tokCb, stopCb)
    }

    override fun interrupt() = native.llamaInterrupt()
    override fun close() { native.llamaUnload(); loaded = false }
    override fun stats(): BackendStats = stats.copy(
        tokensPerSecond = native.llamaTokensPerSecond(),
        contextUsed = native.llamaContextUsed(),
        contextMax = native.llamaContextMax(),
        peakMemoryMb = mem.peakMemoryMb()
    )
}
