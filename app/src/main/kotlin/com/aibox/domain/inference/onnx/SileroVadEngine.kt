package com.aibox.domain.inference.onnx

import java.io.File

/**
 * Silero VAD 推理器（兼容官方单 state 版本与旧版 h/c 双状态版本）。
 *
 * 输入契约通过真实 ORT session 的 getInputInfo() 动态探测：
 * - 音频输入：名为 "input" 或首个浮点输入，按窗口切块（默认 512 样本 @16kHz = 32ms，若静态末维则采用静态末维）。
 * - 采样率输入：名为 "sr" 的整型输入，值 16000。
 * - 状态输入："state"（[2, B, 128]）或 "h"/"c"，按上一窗口输出 stateN/hn/cn 逐窗回灌。
 */
class SileroVadEngine(private val loader: OnnxRuntimeLoader) {

    data class VadResult(
        val windowProbs: FloatArray,
        val windowSamples: Int,
        val maxProb: Float,
        val meanProb: Float,
        val elapsedMs: Long,
        val audioDurationSec: Float,
        val inputSummary: String
    ) {
        val windowMs: Int get() = windowSamples * 1000 / 16000
        val speechRatio: Float
            get() = if (windowProbs.isEmpty()) 0f else windowProbs.count { it >= 0.5f }.toFloat() / windowProbs.size
    }

    fun runPcm(modelFile: File, pcm16k: FloatArray, sampleRate: Int = 16000): VadResult {
        val sh = loader.openSession(modelFile.absolutePath, threads = 2)
        val t0 = System.currentTimeMillis()
        sh.use { s ->
            val audioSpec = s.inputSpecs.firstOrNull { it.name == "input" }
                ?: s.inputSpecs.firstOrNull { it.isFloatLike }
                ?: throw IllegalArgumentException("未找到浮点音频输入（输入列表：" + s.inputSpecs.joinToString { it.name } + "）")
            val srSpec = s.inputSpecs.firstOrNull { it.name == "sr" || it.isInt64 }
            val stateSpecs = s.inputSpecs.filter { it.name != audioSpec.name && it.name != srSpec?.name }

            val fixedLast = audioSpec.shape.lastOrNull() ?: -1L
            val chunk = if (fixedLast in 64L..8192L) fixedLast.toInt() else 512
            val audioShape = LongArray(audioSpec.shape.size.coerceAtLeast(1)) { idx ->
                if (idx == (audioSpec.shape.size - 1).coerceAtLeast(0)) chunk.toLong() else {
                    val d = audioSpec.shape.getOrElse(idx) { 1L }; if (d <= 0L) 1L else d
                }
            }

            val stateBuffers = LinkedHashMap<String, Pair<FloatArray, LongArray>>()
            for (st in stateSpecs) {
                val dims = st.normalizedDims(1L)
                var n = 1L
                for (d in dims) n *= d
                val count = n.coerceIn(1L, 16_000_000L).toInt()
                stateBuffers[st.name] = Pair(FloatArray(count), dims)
            }

            val probs = ArrayList<Float>()
            var offset = 0
            while (offset < pcm16k.size) {
                val frame = FloatArray(chunk)
                val copyN = minOf(chunk, pcm16k.size - offset)
                if (copyN > 0) System.arraycopy(pcm16k, offset, frame, 0, copyN)
                val feed = LinkedHashMap<String, Any>()
                feed[audioSpec.name] = loader.createFloatTensor(frame, audioShape)
                if (srSpec != null) {
                    val srShape = if (srSpec.shape.isEmpty()) LongArray(0) else LongArray(srSpec.shape.size) { i ->
                        val d = srSpec.shape[i]; if (d <= 0L) 1L else d
                    }
                    val nElem = srShape.fold(1L) { acc, v -> acc * v }.toInt().coerceAtLeast(1)
                    feed[srSpec.name] = loader.createLongTensor(LongArray(nElem) { sampleRate.toLong() }, srShape)
                }
                for (st in stateSpecs) {
                    val cur = stateBuffers[st.name]
                    if (cur != null) feed[st.name] = loader.createFloatTensor(cur.first, cur.second)
                }

                val out = s.runFloatOutputs(feed)
                // Probability output: named "output" if present, else first output with positive prob size.
                val probEntry = out["output"] ?: out.values.firstOrNull()
                if (probEntry != null && probEntry.first.isNotEmpty()) {
                    probs.add(probEntry.first[0].coerceIn(0f, 1f))
                }

                // Feed next states by name convention (stateN -> state, hn -> h, cn -> c), else positional fallback.
                val outList = s.outputSpecs.mapNotNull { sp -> out[sp.name]?.let { sp.name to it } }
                for (st in stateSpecs) {
                    val candidateNames = when (st.name) {
                        "state" -> listOf("stateN", "state_out")
                        "h" -> listOf("hn", "h_out")
                        "c" -> listOf("cn", "c_out")
                        else -> listOf(st.name + "N", st.name + "_out")
                    }
                    var matched: FloatArray? = null
                    var matchedShape: LongArray? = null
                    for (cn in candidateNames) {
                        val v = out[cn]
                        if (v != null) { matched = v.first; matchedShape = v.second; break }
                    }
                    if (matched == null) {
                        val oldDims = stateBuffers[st.name]?.second
                        val byShape = outList.firstOrNull { (k, v) ->
                            !candidateNames.contains(k) && (oldDims == null || v.second.size == oldDims.size)
                        }
                        if (byShape != null) { matched = byShape.second.first; matchedShape = byShape.second.second }
                    }
                    if (matched != null) {
                        val dims = if (matchedShape != null && matchedShape.isNotEmpty()) matchedShape
                            else stateBuffers[st.name]!!.second
                        stateBuffers[st.name] = Pair(matched, dims)
                    }
                }
                offset += chunk
            }

            val elapsed = System.currentTimeMillis() - t0
            val mean = if (probs.isEmpty()) 0f else probs.sum() / probs.size
            val maxP = probs.maxOrNull() ?: 0f
            return VadResult(
                windowProbs = probs.toFloatArray(),
                windowSamples = chunk,
                maxProb = maxP,
                meanProb = mean,
                elapsedMs = elapsed,
                audioDurationSec = pcm16k.size.toFloat() / sampleRate,
                inputSummary = s.inputSpecs.joinToString(", ") { it.name + it.shapeLabel() }
            )
        }
    }
}
