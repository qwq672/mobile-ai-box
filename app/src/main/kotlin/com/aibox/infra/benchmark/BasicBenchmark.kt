package com.aibox.infra.benchmark

import com.aibox.domain.inference.InferenceBackendV2
import com.aibox.domain.inference.InferenceRequest
import com.aibox.domain.inference.LoadedModel
import com.aibox.domain.inference.ModalityInput
import com.aibox.domain.inference.ModalityOutput
import com.aibox.domain.inference.TaskType
import com.aibox.domain.inference.V1BackendAdapter
import com.aibox.infra.jni.NativeBridge
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.UUID

/**
 * Layer 1 基础基准测试执行器（native 实测版）。
 *
 * 与原实现的差别：
 * - **PP / TG 全部取自 native 精确统计**（`llamaLastCompletionStatsJson`）：真实 tokenize 后的
 *   prompt_tokens、prefill_new、prefill_ms、gen_tokens、decode_ms，不再用「字符数 / 4」和
 *   「每个文本 chunk 算 1 token」估算，也不再用 TTFT 冒充 PP。
 * - **每次 rep 前清 KV**（`llamaClearKv`）：禁用 native 的 LCP 前缀复用，保证每轮都是全量
 *   prefill，与 llama-bench / 第三方离线软件口径一致；否则 warmup 后 TTFT 会趋近 0、PP 爆表。
 * - **失败显式带原因**（native stop_reason / adapter 错误 / lastError），不再静默返回 0.00。
 *
 * 中位数算法：对 [BenchmarkSpec.repCount] 次的每个指标分别排序取中间值。
 * 异常时返回 [BenchmarkResult.failed]，不抛出（零异常约定）。
 */
class BasicBenchmark(
    private val environmentMonitor: EnvironmentMonitor,
    private val energyProfiler: EnergyProfiler,
    private val peakMemoryProvider: (() -> Long)? = null
) {

    private val tag = "aibox.benchmark.basic"
    private val native: NativeBridge? by lazy { runCatching { NativeBridge() }.getOrNull() }

    suspend fun run(
        backend: InferenceBackendV2,
        loadedModel: LoadedModel,
        spec: BenchmarkSpec
    ): BenchmarkResult {
        val sessionId = LogSystem.startSession(
            "benchmark",
            "${backend.getName()}_${loadedModel.modelPath.substringAfterLast('/')}_${spec.ppSize}x${spec.tgSize}"
        )
        LogSystem.info(tag, "=== BasicBenchmark start: backend=${backend.getName()} model=${loadedModel.modelPath} ppSize=${spec.ppSize} tgSize=${spec.tgSize} repCount=${spec.repCount} warmup=${spec.warmup} sessionId=$sessionId")

        return try {
            doRun(backend, loadedModel, spec, sessionId)
        } catch (t: Throwable) {
            LogSystem.error(tag, "BasicBenchmark failed: ${t.message}", t, sessionId = sessionId)
            BenchmarkResult.failed(spec, t.message ?: t.javaClass.simpleName)
        } finally {
            LogSystem.endSession(sessionId, "BasicBenchmark end: $spec")
        }
    }

    private suspend fun doRun(
        backend: InferenceBackendV2,
        loadedModel: LoadedModel,
        spec: BenchmarkSpec,
        sessionId: String
    ): BenchmarkResult {
        val envBefore = environmentMonitor.snapshot()
        LogSystem.info(tag, "EnvBefore: ${envBefore.deviceSoC} thermal=${envBefore.thermalState} bgCpu=${envBefore.backgroundCpuUsage}% battery=${envBefore.batteryLevel}%", sessionId = sessionId)

        val promptText = generatePrompt(spec.ppSize)
        val runConfig = spec.config.copy(maxTokens = spec.tgSize)
        val repTimeoutMs = repTimeoutFor(spec)

        // ---- 预热(不计入统计)；预热失败直接报原因，不浪费后续 rep ----
        repeat(spec.warmup.coerceAtLeast(0)) { idx ->
            LogSystem.debug(tag, "warmup #${idx + 1}/${spec.warmup}", sessionId = sessionId)
            val r = runOnce(backend, loadedModel, spec, promptText, runConfig, sessionId, isWarmup = true, timeoutMs = repTimeoutMs)
            if (r.error != null) {
                val reason = "预热失败（${r.error}）。请检查模型加载后端与推理参数。"
                LogSystem.error(tag, reason, sessionId = sessionId)
                return BenchmarkResult.failed(spec, reason)
            }
        }

        val energyBefore = energyProfiler.before()

        val reps = mutableListOf<RepResult>()
        val cpuSamples = mutableListOf<Int>()
        val gpuSamples = mutableListOf<Int>()
        val memSamples = mutableListOf<Int>()
        val appPssSamples = mutableListOf<Long>()
        val appNativeSamples = mutableListOf<Long>()

        repeat(spec.repCount.coerceAtLeast(1)) { idx ->
            val r = runOnce(backend, loadedModel, spec, promptText, runConfig, sessionId, isWarmup = false, timeoutMs = repTimeoutMs)
            sampleDeviceUsage(cpuSamples, gpuSamples, memSamples, appPssSamples, appNativeSamples)
            LogSystem.info(
                tag,
                "rep #${idx + 1}/${spec.repCount}: ppTps=${"%.2f".format(r.ppTps)} tgTps=${"%.2f".format(r.tgTps)} " +
                    "ttft=${r.ttftMs}ms total=${r.totalTimeMs}ms promptTok=${r.promptTokens} " +
                    "prefillNew=${r.prefillNew} reused=${r.reusedTokens} prefillMs=${r.prefillMs} " +
                    "genTok=${r.tokens} decodeMs=${r.decodeMs} native=${r.nativeMeasured} " +
                    "backend=${r.effectiveBackend} fa=${r.effectiveFa} kv=${r.effectiveKv} ubatch=${r.ubatch} " +
                    (r.error?.let { "error=$it" } ?: ""),
                sessionId = sessionId
            )
            reps.add(r)
        }

        val validReps = reps.filter { it.error == null && (it.ppTps > 0 || it.tgTps > 0) }
        if (validReps.isEmpty()) {
            val reason = "全部 ${reps.size} 次推理均失败：" + reps.mapNotNull { it.error }.distinct().joinToString(" | ")
            LogSystem.error(tag, reason, sessionId = sessionId)
            return BenchmarkResult.failed(spec, reason)
        }

        val medianPpTps = medianDouble(validReps.map { it.ppTps })
        val medianTgTps = medianDouble(validReps.map { it.tgTps })
        val medianTtft = medianLong(validReps.map { it.ttftMs })
        val medianTotal = medianLong(validReps.map { it.totalTimeMs })
        val peakMem = reps.map { it.peakMem }.maxOrNull() ?: 0L
        val meta = validReps.first()

        val energyAfter = energyProfiler.after()
        val energyMj = energyProfiler.computeMilliJoules(energyBefore, energyAfter)
        val envAfter = environmentMonitor.snapshot()
        LogSystem.info(tag, "EnvAfter: thermal=${envAfter.thermalState} bgCpu=${envAfter.backgroundCpuUsage}% battery=${envAfter.batteryLevel}% energyMj=$energyMj", sessionId = sessionId)

        val avgCpu = if (cpuSamples.isNotEmpty()) cpuSamples.filter { it in 0..100 }.average().toInt() else -1
        val avgGpu = if (gpuSamples.isNotEmpty()) gpuSamples.filter { it in 0..100 }.average().toInt() else -1
        val avgMem = if (memSamples.isNotEmpty()) memSamples.filter { it in 0..100 }.average().toInt() else -1
        val peakPss = appPssSamples.filter { it > 0 }.maxOrNull() ?: -1L
        val peakNative = appNativeSamples.filter { it > 0 }.maxOrNull() ?: -1L

        val totalGeneratedTokens = validReps.sumOf { it.tokens }.toLong()
        val energyEff = BenchmarkResult.energyEfficiencyFromTokens(totalGeneratedTokens, energyMj)
            ?: BenchmarkResult.computeEnergyEfficiency(medianTgTps, energyMj, medianTotal)

        val summary = """
            === BasicBenchmark Summary (${if (meta.nativeMeasured) "native 实测" else "chunk 估算"}) ===
            Backend: ${meta.effectiveBackend ?: backend.getName()}
            Model: ${loadedModel.modelPath}
            Spec: pp=${spec.ppSize} tg=${spec.tgSize} rep=${spec.repCount} (每次清 KV，全量 prefill)
            Prompt tokens (actual): ${meta.promptTokens}  prefill_new=${meta.prefillNew}  reused=${meta.reusedTokens}
            PP t/s (median): ${"%.2f".format(medianPpTps)}   prefill_ms=${meta.prefillMs}
            TG t/s (median): ${"%.2f".format(medianTgTps)}   gen_tokens=${meta.tokens}  decode_ms=${meta.decodeMs}
            TTFT (median): ${medianTtft}ms
            Total time (median): ${medianTotal}ms
            Effective: backend=${meta.effectiveBackend ?: "?"} fa=${meta.effectiveFa} kv=${meta.effectiveKv ?: "?"} ubatch=${meta.ubatch}
            Peak memory: ${peakMem / 1024 / 1024}MB
            App PSS peak: ${peakPss}MB
            App Native peak: ${peakNative}MB
            System mem usage (avg): ${if (avgMem >= 0) "$avgMem%" else "未读到"}
            CPU usage (avg): ${if (avgCpu >= 0) "$avgCpu%" else "未读到"}
            GPU usage (avg): ${if (avgGpu >= 0) "$avgGpu%" else "未读到"}
            Energy: ${energyMj ?: "unknown"} mJ
            Energy efficiency: ${energyEff?.let { "%.2f tokens/J".format(it) } ?: "unknown"}
            Environment before: ${envBefore.deviceSoC} thermal=${envBefore.thermalState} bgCpu=${envBefore.backgroundCpuUsage}% battery=${envBefore.batteryLevel}% ramFree=${envBefore.freeRamMb}MB
            Environment after : thermal=${envAfter.thermalState} bgCpu=${envAfter.backgroundCpuUsage}% battery=${envAfter.batteryLevel}% ramFree=${envAfter.freeRamMb}MB
        """.trimIndent()

        LogSystem.writeBenchmarkResult(sessionId, summary)

        return BenchmarkResult(
            spec = spec,
            ppTps = medianPpTps,
            tgTps = medianTgTps,
            ttftMs = medianTtft,
            totalTimeMs = medianTotal,
            peakMemoryBytes = peakMem,
            energyMilliJoules = energyMj,
            memUsagePercent = avgMem,
            appPssMb = peakPss,
            appNativeMb = peakNative,
            energyEfficiencyTokensPerJoule = energyEff,
            avgCpuUsage = avgCpu,
            avgGpuUsage = avgGpu,
            environment = envBefore,
            logFilePath = null,
            timestamp = System.currentTimeMillis(),
            promptTokens = meta.promptTokens,
            prefillNewTokens = meta.prefillNew,
            reusedTokens = meta.reusedTokens,
            prefillMs = medianLong(validReps.map { it.prefillMs }),
            decodeTokens = medianLong(validReps.map { it.tokens.toLong() }).toInt(),
            decodeMs = medianLong(validReps.map { it.decodeMs }),
            effectiveBackend = meta.effectiveBackend,
            effectiveFa = meta.effectiveFa,
            effectiveKv = meta.effectiveKv,
            nUbatch = meta.ubatch,
            nativeMeasured = meta.nativeMeasured
        )
    }

    private fun sampleDeviceUsage(
        cpu: MutableList<Int>,
        gpu: MutableList<Int>,
        mem: MutableList<Int>,
        appPss: MutableList<Long>,
        appNative: MutableList<Long>
    ) {
        try {
            val env = environmentMonitor.snapshot()
            cpu.add(env.backgroundCpuUsage.coerceAtLeast(-1))
        } catch (_: Throwable) { cpu.add(-1) }

        gpu.add(-1)

        try {
            val env = environmentMonitor.snapshot()
            val total = env.totalRamMb
            val free = env.freeRamMb
            if (total > 0) {
                val used = total - free
                mem.add((used * 100 / total).toInt().coerceIn(0, 100))
            } else mem.add(-1)
        } catch (_: Throwable) { mem.add(-1) }

        try {
            val dm = android.os.Debug.MemoryInfo()
            android.os.Debug.getMemoryInfo(dm)
            appPss.add(dm.totalPss / 1024L)
            appNative.add(dm.nativePss / 1024L)
        } catch (_: Throwable) {
            appPss.add(-1L)
            appNative.add(-1L)
        }
    }

    private suspend fun runOnce(
        backend: InferenceBackendV2,
        loadedModel: LoadedModel,
        spec: BenchmarkSpec,
        promptText: String,
        runConfig: com.aibox.domain.inference.InferenceConfigV2,
        sessionId: String,
        isWarmup: Boolean,
        timeoutMs: Long
    ): RepResult {
        val adapter = backend as? V1BackendAdapter
        adapter?.consumeLastStreamError()
        adapter?.consumeLastStopReason()
        // 关键：清 KV，禁用 LCP 前缀复用，保证每次 rep 都是全量 prefill。
        // 否则 warmup 命中后 TTFT ≈ 0，PP 会算出上万的假数字。
        runCatching { native?.llamaClearKv() }

        val request = InferenceRequest(
            taskId = UUID.randomUUID().toString(),
            taskType = TaskType.TEXT_GENERATION,
            modelId = loadedModel.id,
            inputs = listOf(ModalityInput.Text(promptText)),
            config = runConfig,
            stream = true,
            sessionId = sessionId
        )

        val start = System.currentTimeMillis()
        var firstTokenTime = 0L
        var fallbackTokens = 0

        try {
            withTimeout(timeoutMs) {
                val flow = backend.streamInfer(request, loadedModel)
                flow.collect { chunk ->
                    val text = (chunk.partial as? ModalityOutput.Text)?.content.orEmpty()
                    if (text.isNotEmpty()) {
                        if (firstTokenTime == 0L) firstTokenTime = System.currentTimeMillis()
                        fallbackTokens++
                    }
                }
            }
        } catch (t: TimeoutCancellationException) {
            val msg = "推理超时 ${timeoutMs}ms（native 未发 done）"
            LogSystem.error(tag, "runOnce ${if (isWarmup) "warmup" else "rep"} $msg", t, sessionId = sessionId)
            return RepResult(error = msg, totalTimeMs = timeoutMs, peakMem = readPeakMemory())
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            LogSystem.error(tag, "runOnce ${if (isWarmup) "warmup" else "rep"} threw: $msg", t, sessionId = sessionId)
            return RepResult(error = msg, peakMem = readPeakMemory())
        }

        val end = System.currentTimeMillis()
        val totalMs = (end - start).coerceAtLeast(1L)
        val ttft = (firstTokenTime - start).coerceAtLeast(0L).let { if (it == 0L) totalMs else it }
        val stats = readNativeStats()

        // 只接受本次 completion 刚产生的统计（finished_ms >= start - 100ms 容差）
        val fresh = stats?.takeIf { it.finishedMs >= start - 100L && it.promptTokens > 0 }
        val adapterError = adapter?.consumeLastStreamError()
        val stopReason = adapter?.consumeLastStopReason() ?: fresh?.stopReason.orEmpty()
        val badStop = stopReason.takeIf { it.isNotBlank() && it != "stop" && it != "length" }

        if (adapterError != null || badStop != null) {
            val detail = listOfNotNull(
                adapterError?.let { "adapter=$it" },
                badStop?.let { "stop=$it" },
                runCatching { native?.nativeLastError() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { "native=$it" }
            ).joinToString("; ")
            LogSystem.error(tag, "runOnce failed: $detail", sessionId = sessionId)
            return RepResult(error = detail, ttftMs = ttft, totalTimeMs = totalMs, peakMem = readPeakMemory())
        }

        return if (fresh != null && fresh.prefillNew > 0 && fresh.genTokens > 0 && fresh.prefillMs > 0 && fresh.decodeMs > 0) {
            RepResult(
                ppTps = fresh.prefillNew * 1000.0 / fresh.prefillMs,
                tgTps = fresh.genTokens * 1000.0 / fresh.decodeMs,
                ttftMs = ttft,
                totalTimeMs = totalMs,
                peakMem = readPeakMemory(),
                tokens = fresh.genTokens,
                promptTokens = fresh.promptTokens,
                prefillNew = fresh.prefillNew,
                reusedTokens = fresh.reusedTokens,
                prefillMs = fresh.prefillMs.toLong(),
                decodeMs = fresh.decodeMs.toLong(),
                nativeMeasured = true,
                stopReason = fresh.stopReason,
                effectiveBackend = fresh.backend,
                effectiveFa = fresh.fa,
                effectiveKv = fresh.kv,
                ubatch = fresh.nUbatch
            )
        } else if (fallbackTokens > 0) {
            // 非 native 后端（第三方插件）兜底：保留旧估算，但明确标注非实测。
            LogSystem.warn(tag, "native stats 不可用，回退 chunk 估算（结果仅供参考）", sessionId = sessionId)
            val ppTps = spec.ppSize.toDouble() * 1000.0 / ttft.coerceAtLeast(1L)
            val tgMs = (totalMs - ttft).coerceAtLeast(1L)
            RepResult(
                ppTps = ppTps,
                tgTps = fallbackTokens.toDouble() * 1000.0 / tgMs,
                ttftMs = ttft,
                totalTimeMs = totalMs,
                peakMem = readPeakMemory(),
                tokens = fallbackTokens,
                nativeMeasured = false
            )
        } else {
            RepResult(
                error = "本次没有产生任何 token（model/back-end 未真正推理）",
                ttftMs = ttft,
                totalTimeMs = totalMs,
                peakMem = readPeakMemory()
            )
        }
    }

    private fun readNativeStats(): NativeStats? = runCatching {
        val json = native?.llamaLastCompletionStatsJson().orEmpty()
        if (json.isBlank()) return null
        val o = JSONObject(json)
        NativeStats(
            promptTokens = o.optInt("prompt_tokens"),
            reusedTokens = o.optInt("reused_tokens"),
            prefillNew = o.optInt("prefill_new"),
            prefillMs = o.optDouble("prefill_ms", 0.0),
            prefillTps = o.optDouble("prefill_tps", 0.0),
            genTokens = o.optInt("gen_tokens"),
            decodeMs = o.optDouble("decode_ms", 0.0),
            decodeTps = o.optDouble("decode_tps", 0.0),
            stopReason = o.optString("stop_reason", ""),
            backend = o.optString("backend", ""),
            kv = o.optString("kv", ""),
            fa = o.optBoolean("fa", false),
            nUbatch = o.optInt("n_ubatch"),
            nCtx = o.optInt("n_ctx"),
            finishedMs = o.optLong("finished_ms")
        )
    }.getOrNull()

    /** 单次推理超时：按 prompt / 生成规模给足预算，但绝不"半天没结果"。 */
    private fun repTimeoutFor(spec: BenchmarkSpec): Long =
        maxOf(30_000L, minOf(120_000L, spec.ppSize.toLong() / 50L * 1000L + spec.tgSize.toLong() * 800L))

    private fun generatePrompt(approxTokens: Int): String {
        val unit = "The quick brown fox jumps over the lazy dog. "
        val targetChars = (approxTokens * 4).coerceAtLeast(20)
        val sb = StringBuilder(targetChars + unit.length + 32)
        while (sb.length < targetChars) sb.append(unit)
        // 末尾加续写引导句，避免裸重复文本让小模型立即输出 EOG
        sb.append("\nOnce upon a time, the fox")
        return sb.toString()
    }

    private fun readPeakMemory(): Long {
        peakMemoryProvider?.let { return it() }
        return defaultPeakMemoryBytes()
    }

    private fun defaultPeakMemoryBytes(): Long {
        val rt = Runtime.getRuntime()
        val jvmUsed = rt.totalMemory() - rt.freeMemory()
        val nativeUsed = try {
            android.os.Debug.getNativeHeapAllocatedSize()
        } catch (_: Throwable) { 0L }
        return (jvmUsed + nativeUsed).coerceAtLeast(0L)
    }

    private fun medianDouble(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private fun medianLong(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2L
    }

    private data class RepResult(
        val ppTps: Double = 0.0,
        val tgTps: Double = 0.0,
        val ttftMs: Long = 0L,
        val totalTimeMs: Long = 0L,
        val peakMem: Long = 0L,
        val tokens: Int = 0,
        val promptTokens: Int = 0,
        val prefillNew: Int = 0,
        val reusedTokens: Int = 0,
        val prefillMs: Long = 0L,
        val decodeMs: Long = 0L,
        val nativeMeasured: Boolean = false,
        val stopReason: String = "",
        val effectiveBackend: String? = null,
        val effectiveFa: Boolean? = null,
        val effectiveKv: String? = null,
        val ubatch: Int = 0,
        val error: String? = null
    )

    private data class NativeStats(
        val promptTokens: Int,
        val reusedTokens: Int,
        val prefillNew: Int,
        val prefillMs: Double,
        val prefillTps: Double,
        val genTokens: Int,
        val decodeMs: Double,
        val decodeTps: Double,
        val stopReason: String,
        val backend: String,
        val kv: String,
        val fa: Boolean,
        val nUbatch: Int,
        val nCtx: Int,
        val finishedMs: Long
    )
}
