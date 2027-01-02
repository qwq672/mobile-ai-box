package com.aibox.domain.inference

import com.aibox.infra.jni.NativeBridge
import com.aibox.infra.jni.StringCallback
import com.aibox.util.CpuInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Vulkan 后端 —— 几乎所有现代 Android 手机都可用。
 *
 * 内存优化点：
 * - KV cache 与 compute buffer 都在 GPU 显存（UMA 上是 DDR，但分配固定不抖动）
 * - nGpuLayers 控制有多少层走 GPU，剩余 CPU。用户可在 UI 调。
 * - pinned token buffer 避免每 token 一次 memcpy
 */
class VulkanBackend(
    private val native: NativeBridge,
    private val mem: MemoryOptimizer,
    private val governor: ThermalGovernor,
    private val cpuInfo: CpuInfo
) : Backend {

    override val type = BackendType.VULKAN
    private var loaded = false
    private var stats = BackendStats(0f, 0, 0, 0L, 0, type)

    override fun isAvailable(): Boolean {
        // 先检查 Java 层 Vulkan 可用性，避免直接调用 native 导致 SIGSEGV
        return try {
            native.vulkanAvailable()
        } catch (e: Throwable) {
            // Vulkan 初始化崩溃时返回 false，让引擎回退到 CPU
            false
        }
    }

    override suspend fun load(modelPath: String, config: InferenceConfig): Boolean = withContext(Dispatchers.Default) {
        // 二次检查 Vulkan 可用性，防止 isAvailable 通过但 load 时崩溃
        if (!isAvailable()) return@withContext false
        val threads = config.effectiveThreads(cpuInfo.bigCores)
        val is1BitModel = modelPath.contains("bonsai", ignoreCase = true) ||
                         modelPath.contains("q1_0", ignoreCase = true) ||
                         modelPath.contains("ternary", ignoreCase = true)
        // 1-bit / ternary 量化在 Vulkan 上内核覆盖不全，驱动会在 prompt eval 阶段 SIGSEGV。
        // native 层 llamaLoad 对这类模型会强制把 n_gpu_layers 归零；这里同步传 0，
        // 避免 Kotlin 传 999 与 native 归零两套策略打架（且让 native 走干净的 CPU device +
        // no_host 路径，防止权重落进 Vulkan_Host buffer 触发闪退）。稳定性优先，即使"自动"档也不上 GPU。
        val gpuLayers = when {
            is1BitModel -> 0
            // 自动档：之前固定 12 层过于保守——联发科机型只有 Vulkan 一条路，
            // 12 层意味着大部分层仍跑 CPU，体感就是"Vulkan 没加速"。改为按模型体积估算
            // 全量层数（Q4 约 60~70MB/层），但设保守上限防止 Mali 显存不足触发驱动崩溃。
            config.nGpuLayers == 0 -> estimateAutoGpuLayers(modelPath)
            else -> config.nGpuLayers
        }
        // 用 try-catch 包裹 native 调用，崩溃时返回 false 触发 fallback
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
            // Vulkan 加载崩溃（SIGSEGV 在某些设备上会发生）
            false
        }
        loaded = ok
        if (ok) native.llamaSetSampler(
            config.temperature, config.topK, config.topP, config.repeatPenalty,
            config.minP, config.repeatLastN
        )
        ok
    }

    /**
     * 自动档的 Vulkan offload 层数估算。
     * Q4 量化每 layer 权重约 60~70MB，按文件大小粗估层数，留出 30% 显存余量；
     * 上限 40 层（覆盖常见 7B/9B 的 32~48 层），再大交给用户手动设，避免 Mali 显存不足。
     * 估算失败（文件不可读）退回原来的保守值 12。
     */
    private fun estimateAutoGpuLayers(modelPath: String): Int = runCatching {
        val sizeMb = java.io.File(modelPath).length() / (1024 * 1024)
        if (sizeMb <= 0L) return@runCatching 12
        val layers = (sizeMb / 65f * 0.7f).toInt()
        layers.coerceIn(12, 40)
    }.getOrDefault(12)

    override fun isLoaded() = loaded

    override suspend fun completion(
        prompt: String,
        onToken: (String) -> Unit,
        onStopReason: (String) -> Unit
    ) = withContext(Dispatchers.Default) {
        if (!loaded) { onStopReason("no_model"); return@withContext }
        val tokCb = object : StringCallback {
            override fun onValue(value: String) { onToken(value) }
        }
        val stopCb = object : StringCallback {
            override fun onValue(value: String) { onStopReason(value) }
        }
        native.llamaCompletion(prompt, tokCb, stopCb)
    }

    override suspend fun completionChat(
        messages: List<NativeBridge.ChatMsg>,
        thinkingMode: Boolean,
        onToken: (String) -> Unit,
        onStopReason: (String) -> Unit,
        localToolsJson: String,
        reasoningEffort: String,
        chatSessionId: Long
    ) = withContext(Dispatchers.Default) {
        if (!loaded) { onStopReason("no_model"); return@withContext }
        val tokCb = object : StringCallback {
            override fun onValue(value: String) { onToken(value) }
        }
        val stopCb = object : StringCallback {
            override fun onValue(value: String) { onStopReason(value) }
        }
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
