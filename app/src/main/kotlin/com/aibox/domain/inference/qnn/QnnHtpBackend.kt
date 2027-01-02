package com.aibox.domain.inference.qnn

import android.content.Context
import com.aibox.domain.inference.Backend
import com.aibox.domain.inference.BackendStats
import com.aibox.domain.inference.BackendType
import com.aibox.domain.inference.InferenceConfig
import com.aibox.infra.jni.NativeBridge
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * QNN HTP AOT 后端（直接可切换 Backend，与 CPU/Vulkan/NPU(OpenCL/ggml-Hexagon) 并存）。
 *
 * 支持两种模式：
 * - `genie`（默认推荐）：走 QAIRT 官方 `libGenie.so` 的 `GenieDialog_tokenQuery`，
 *   原生支持多 context binary 分片、混合线性注意力状态、MRoPE、KV 与采样；
 * - `graph`：自研裸 `libQnnHtp` 图执行路径，用于非 Genie 导出的单图 context binary。
 */
class QnnHtpBackend(private val appContext: Context?) : Backend {

    override val type: BackendType = BackendType.QNN

    @Volatile private var handle: Long = 0L
    @Volatile private var loaded = false
    @Volatile private var interrupted = false
    @Volatile var lastError: String? = null
        private set

    private val mutex = Mutex()
    private var tokenizer: QwenBpeTokenizer? = null
    private var contextMax: Int = 4096
    private var lastTokensPerSec: Float = 0f
    private var lastContextUsed: Int = 0
    private var maxNewTokensDefault: Int = 1024
    private var lastInferenceConfig: InferenceConfig = InferenceConfig()
    private var activeBinHandle: QnnModelBundle.BinPathHandle? = null

    companion object {
        const val PREFS_NAME = "qnn_settings"
        const val KEY_MODE = "mode"          // auto | genie | graph
        const val KEY_ARCH = "arch"          // 默认 75
        const val KEY_BURST = "burst"        // 默认 true
        const val KEY_MAX_NEW = "max_new_tokens"

        fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        fun mode(context: Context): String = prefs(context).getString(KEY_MODE, "auto") ?: "auto"
        fun arch(context: Context): Int = prefs(context).getInt(KEY_ARCH, QnnRuntimeManager.DEFAULT_ARCH)
        fun burst(context: Context): Boolean = prefs(context).getBoolean(KEY_BURST, true)

        fun modelQnnConfig(bundle: QnnModelBundle.ResolvedModel): JSONObject? =
            bundle.graphConfigFile?.let { f -> runCatching { JSONObject(f.readText()) }.getOrNull() }

        fun resolveEffectiveMode(context: Context, bundle: QnnModelBundle.ResolvedModel): String {
            val fromJson = modelQnnConfig(bundle)?.optString("mode")?.lowercase().orEmpty()
            if (fromJson == "genie" || fromJson == "graph") return fromJson
            return when (val p = mode(context)) {
                "genie", "graph" -> p
                else -> {
                    // seg/lm_head/embed_gather 分段产物在 auto 模式下直接走原生 Graph 流水线：
                    // Genie 只接受完整 dialog 模型，把分段 ctx-bin 塞进去会走到未定义路径（历史上直接 SIGSEGV/SIGBUS）。
                    if (bundle.isPipelineLayout) "graph" else "genie"
                }
            }
        }
    }

    override fun isAvailable(): Boolean = appContext != null && QnnNativeBridge.isAvailable()
    override fun isLoaded(): Boolean = loaded && handle != 0L

    override suspend fun load(modelPath: String, config: InferenceConfig): Boolean =
        withContext(Dispatchers.Default) {
            lastError = null
            close()
            val ctx = appContext ?: run {
                lastError = "缺少 Android Context"
                return@withContext false
            }
            try {
                if (!QnnModelBundle.isQnnBundleModel(modelPath)) {
                    lastError = "QNN 后端仅支持已导入的 QNN 模型包（context binary .bin 目录）。如需加载 GGUF，请在设置中切回 CPU / Vulkan / NPU 后端。"
                    return@withContext false
                }
                lastInferenceConfig = config
                val runtimeMgr = QnnRuntimeManager.get(ctx)
                val arch = arch(ctx)
                if (!runtimeMgr.isReady(arch)) {
                    lastError = "QNN 运行时未就绪（HTP v$arch）。请到「模型」页顶部 QNN 面板一键在线下载（按需约 31MB）或从本地 QAIRT ${QnnRuntimeManager.VERSION} ZIP/目录导入。"
                    return@withContext false
                }
                val bundleMgr = QnnModelBundle(ctx)
                val bundle = bundleMgr.resolve(modelPath)
                if (bundle.bins.isEmpty()) {
                    lastError = "模型包内没有 context binary (.bin) 分片"
                    return@withContext false
                }

                // tokenizer.json：优先模型包内，缺失时用内置 Qwen3.5 官方分词器
                val tokFile = bundle.tokenizerFile ?: runtimeMgr.ensureBundledTokenizer()
                val tok = QwenBpeTokenizer.load(tokFile)
                tokenizer = tok

                val modelJson = modelQnnConfig(bundle)
                maxNewTokensDefault = modelJson?.optInt("maxNewTokens", 1024)?.coerceIn(16, 32768) ?: 1024
                val contextLength = config.contextLength.coerceIn(256, 131072)
                val infoJson = findModelInfoJson(bundle)
                val infoContextLen = infoJson?.optInt("context_length", 0) ?: 0
                val effectiveContextMax = if (infoContextLen >= 256) infoContextLen else estimateContextSize(bundle, contextLength)
                val outAliasesJson = buildOutputAliasesByGraph(infoJson)
                val textCfgJson = findSmallJson(bundle, "text-config.json")

                val binHandle = bundleMgr.openBinPaths(bundle)
                activeBinHandle?.close()
                activeBinHandle = binHandle
                val binPathsJson = JSONArray(binHandle.paths).toString()
                val effectiveMode = resolveEffectiveMode(ctx, bundle)

                suspend fun tryLoad(m: String): Long {
                    val genieJson = if (m == "genie") buildGenieConfigJson(ctx, bundle, tokFile, config, contextLength, binHandle.paths) else ""
                    val gJson = modelJson?.let { JSONObject(it.toString()) } ?: JSONObject()
                    if (infoContextLen >= 256) gJson.put("contextMax", infoContextLen)
                    else if (!gJson.has("contextMax")) gJson.put("contextMax", effectiveContextMax)
                    if (!gJson.has("padToken")) gJson.put("padToken", 248044)
                    if (infoJson != null && infoJson.has("attention_mask_minimum")) {
                        val minMask = infoJson.optDouble("attention_mask_minimum", -10000.0)
                        if (!gJson.has("maskNegValue")) gJson.put("maskNegValue", minMask)
                        if (!gJson.has("maskNegFp32Value")) gJson.put("maskNegFp32Value", minMask)
                    }
                    if (outAliasesJson.length() > 0 && !gJson.has("outputAliasesByGraph")) {
                        gJson.put("outputAliasesByGraph", outAliasesJson)
                    }
                    val fullCfgJson = findSmallJson(bundle, "config.json")
                    val textCfgNested = fullCfgJson?.optJSONObject("text_config") ?: fullCfgJson?.optJSONObject("textConfig")
                    val ropeObj = textCfgJson?.optJSONObject("rope_parameters")
                        ?: textCfgNested?.optJSONObject("rope_parameters")
                        ?: fullCfgJson?.optJSONObject("rope_parameters")
                    val ropeTheta = ropeObj?.optDouble("rope_theta", 0.0) ?: 0.0
                    if (ropeTheta > 0.0 && !gJson.has("ropeTheta")) gJson.put("ropeTheta", ropeTheta)
                    if (!gJson.has("prefillStrategy")) {
                        val ps = prefs(ctx).getString("prefill_strategy", "auto") ?: "auto"
                        gJson.put("prefillStrategy", ps)
                    }
                    if (!gJson.has("stopIds")) {
                        val sids = tok.stopIds().toList()
                        if (sids.isNotEmpty()) gJson.put("stopIds", JSONArray(sids))
                    }
                    if (!gJson.has("pipeline") && bundle.isPipelineLayout) gJson.put("pipeline", true)
                    if (!gJson.has("binNames")) gJson.put("binNames", JSONArray(bundle.relNames))
                    val graphJson = gJson.toString()
                    val embedPath = resolveEmbeddingPath(bundle, modelJson)
                    return QnnNativeBridge.safeLoad(
                        m,
                        runtimeMgr.runtimeDir(arch).absolutePath,
                        runtimeMgr.skelDir(arch).absolutePath,
                        arch,
                        binPathsJson,
                        genieJson,
                        graphJson,
                        embedPath
                    )
                }

                var chosenMode = effectiveMode
                var h = tryLoad(chosenMode)
                var firstErr = ""
                if (h == 0L) {
                    firstErr = QnnNativeBridge.safeLastError()
                    if (mode(ctx) == "auto" && modelJson?.optString("mode").isNullOrBlank() &&
                        chosenMode == "genie"
                    ) {
                        chosenMode = "graph"
                        h = tryLoad("graph")
                    }
                }
                if (h == 0L) {
                    val secondErr = if (chosenMode != effectiveMode) QnnNativeBridge.safeLastError() else ""
                    activeBinHandle?.close()
                    activeBinHandle = null
                    lastError = buildString {
                        append("QNN 模型加载失败：\n").append(firstErr.ifBlank { "未知原因" })
                        if (secondErr.isNotBlank()) append("\nGraph 模式重试也失败：\n").append(secondErr)
                        append("\n（可在「模型」页 QNN 面板用「查看 .bin 图签名」导出诊断信息）")
                    }
                    return@withContext false
                }

                handle = h
                loaded = true
                contextMax = effectiveContextMax
                lastContextUsed = 0
                lastTokensPerSec = 0f
                runCatching {
                    LogSystem.info("aibox.qnn", "QNN load stats ($chosenMode): ${QnnNativeBridge.nativeStatsJson(h)}")
                }
                true
            } catch (t: Throwable) {
                lastError = "QNN load 异常: ${t.javaClass.simpleName}: ${t.message}"
                runCatching { close() }
                false
            }
        }

    private fun findSmallJson(bundle: QnnModelBundle.ResolvedModel, name: String): JSONObject? {
        val direct = File(bundle.dir, name)
        val f = if (direct.isFile) direct else {
            bundle.dir.walkTopDown().maxDepth(3).firstOrNull { it.isFile && it.name == name }
        } ?: return null
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    private fun findModelInfoJson(bundle: QnnModelBundle.ResolvedModel): JSONObject? =
        findSmallJson(bundle, "model-info.json")

    /** model-info.json 中各图逻辑输出名到原生 output_N 的映射，反转为 graph -> (nativeOut -> logicalOut)。 */
    private fun buildOutputAliasesByGraph(infoJson: JSONObject?): JSONObject {
        val out = JSONObject()
        val contexts = infoJson?.optJSONObject("contexts") ?: return out
        val cKeys = contexts.keys()
        while (cKeys.hasNext()) {
            val ck = cKeys.next()
            val graphs = contexts.optJSONObject(ck)?.optJSONObject("graphs") ?: continue
            val gKeys = graphs.keys()
            while (gKeys.hasNext()) {
                val gk = gKeys.next()
                val s2o = graphs.optJSONObject(gk)?.optJSONObject("source_to_native_output") ?: continue
                val inv = out.optJSONObject(gk) ?: JSONObject().also { out.put(gk, it) }
                val oKeys = s2o.keys()
                while (oKeys.hasNext()) {
                    val logical = oKeys.next()
                    val native = s2o.optString(logical, "")
                    if (native.isNotBlank() && logical.isNotBlank()) inv.put(native, logical)
                }
            }
        }
        return out
    }

    private fun estimateContextSize(bundle: QnnModelBundle.ResolvedModel, fallback: Int): Int {
        var cl = 0
        for (f in bundle.bins) {
            val m = Regex("cl(\\d+)", RegexOption.IGNORE_CASE).find(f.name)
            val v = m?.groupValues?.get(1)?.toIntOrNull() ?: 0
            if (v > 0 && (cl == 0 || v < cl)) cl = v
        }
        return if (cl > 0) minOf(fallback, cl) else fallback
    }

    private fun resolveEmbeddingPath(bundle: QnnModelBundle.ResolvedModel, modelJson: JSONObject?): String {
        val rel = modelJson?.optString("embeddingFile").orEmpty()
        if (rel.isNotBlank()) {
            val f = File(rel)
            if (f.isAbsolute && f.exists()) return f.absolutePath
            val local = File(bundle.dir, rel)
            if (local.exists()) return local.absolutePath
        }
        return bundle.embeddingFile?.absolutePath.orEmpty()
    }

    private fun ensureObj(parent: JSONObject, key: String): JSONObject {
        val cur = parent.optJSONObject(key)
        if (cur != null) return cur
        val created = JSONObject()
        parent.put(key, created)
        return created
    }

    private fun buildGenieConfigJson(
        ctx: Context,
        bundle: QnnModelBundle.ResolvedModel,
        tokFile: File,
        config: InferenceConfig,
        contextLength: Int,
        binPaths: List<String>
    ): String {
        val root = bundle.genieConfigFile
            ?.let { f -> runCatching { JSONObject(f.readText()) }.getOrNull() }
            ?: JSONObject()

        val dialog = ensureObj(root, "dialog")
        dialog.put("version", 1)
        if (!dialog.has("type")) dialog.put("type", "basic")

        val maxNew = maxNewTokensDefault.coerceAtLeast(16)
        dialog.put("max-num-tokens", maxNew)

        val ctxObj = ensureObj(dialog, "context")
        ctxObj.put("version", 1)
        val effCtx = estimateContextSize(bundle, contextLength)
        ctxObj.put("size", effCtx)
        if (!ctxObj.has("n-vocab")) ctxObj.put("n-vocab", 248320)
        if (!ctxObj.has("bos-token")) ctxObj.put("bos-token", -1)
        // 官方 schema 支持整数或非空整数数组；同时覆盖 im_end 与 endoftext
        ctxObj.put("eos-token", JSONArray().put(248046).put(248044))
        ctxObj.put("eot-token", 248046)
        if (!ctxObj.has("pad-token")) ctxObj.put("pad-token", 248044)

        if (!dialog.has("sampler")) {
            dialog.put("sampler", JSONObject().put("version", 1).put("seed", 42))
        }
        val sampler = dialog.getJSONObject("sampler")
        sampler.put("version", 1)
        if (!sampler.has("seed")) sampler.put("seed", 42)
        sampler.put("temp", config.temperature.toDouble())
        sampler.put("top-k", config.topK)
        sampler.put("top-p", config.topP.toDouble())

        val tokObj = ensureObj(dialog, "tokenizer")
        tokObj.put("version", 1)
        tokObj.put("path", tokFile.absolutePath)

        val engine = ensureObj(dialog, "engine")
        engine.put("version", 1)
        if (!engine.has("n-threads")) engine.put("n-threads", 3)

        val backend = ensureObj(engine, "backend")
        backend.put("version", 1)
        backend.put("type", "QnnHtp")
        val qnnHtp = ensureObj(backend, "QnnHtp")
        qnnHtp.put("version", 1)
        if (!qnnHtp.has("spill-fill-bufsize")) qnnHtp.put("spill-fill-bufsize", 0)
        if (!qnnHtp.has("mmap-budget")) qnnHtp.put("mmap-budget", 0)
        if (!qnnHtp.has("use-mmap")) qnnHtp.put("use-mmap", true)
        if (!qnnHtp.has("poll")) qnnHtp.put("poll", true)
        if (!qnnHtp.has("cpu-mask")) qnnHtp.put("cpu-mask", "0xe0")
        if (!qnnHtp.has("kv-dim")) qnnHtp.put("kv-dim", 256)
        if (!qnnHtp.has("allow-async-init")) qnnHtp.put("allow-async-init", false)
        if (!qnnHtp.has("enable-graph-switching")) qnnHtp.put("enable-graph-switching", false)

        // extensions：优先用户配置里存在的本地文件；否则按 burst 开关生成官方扩展 JSON
        val extExisting = backend.optString("extensions", "")
        var resolvedExt: String? = null
        if (extExisting.isNotBlank()) {
            val f = File(extExisting)
            val local = if (f.isAbsolute) f else File(bundle.dir, extExisting)
            if (local.exists()) resolvedExt = local.absolutePath
        }
        if (resolvedExt == null && burst(ctx)) {
            val extFile = File(QnnRuntimeManager.get(ctx).rootDir(arch(ctx)), "htp_backend_ext_config.json")
            extFile.parentFile?.mkdirs()
            extFile.writeText("{\"devices\":[{\"cores\":[{\"perf_profile\":\"burst\",\"rpc_control_latency\":100}]}]}")
            resolvedExt = extFile.absolutePath
        }
        if (resolvedExt != null) backend.put("extensions", resolvedExt)
        else backend.remove("extensions")

        val model = ensureObj(engine, "model")
        model.put("version", 1)
        model.put("type", "binary")
        val binary = ensureObj(model, "binary")
        binary.put("version", 1)
        binary.remove("fcb")
        binary.put("ctx-bins", JSONArray(binPaths))

        if (!model.has("linear-attention")) model.put("linear-attention", true)
        if (!model.has("positional-encoding")) {
            model.put("positional-encoding", JSONObject()
                .put("type", "rope")
                .put("rope-dim", 64)
                .put("rope-theta", 10000000)
                .put("rope-freqs-type", "concat"))
        } else {
            val pe = model.optJSONObject("positional-encoding")
            if (pe != null && !pe.has("rope-freqs-type")) pe.put("rope-freqs-type", "concat")
        }

        val resolvedFile = File(QnnRuntimeManager.get(ctx).rootDir(arch(ctx)), "aibox_genie_resolved.json")
        runCatching {
            resolvedFile.parentFile?.mkdirs()
            resolvedFile.writeText(root.toString(2))
        }
        return root.toString()
    }

    override suspend fun completion(
        prompt: String,
        onToken: (String) -> Unit,
        onStopReason: (String) -> Unit
    ) = withContext(Dispatchers.Default) {
        val tok = tokenizer
        if (!isLoaded() || tok == null) {
            onStopReason("no_model")
            return@withContext
        }
        val tokens = tok.encode(prompt)
        runGeneration(tokens, onToken, onStopReason)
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
        val tok = tokenizer
        if (!isLoaded() || tok == null) {
            onStopReason("no_model")
            return@withContext
        }
        val promptStr = tok.buildChatPrompt(messages, thinkingMode, addGenerationPrompt = true)
        val tokens = tok.encode(promptStr)
        runGeneration(tokens, onToken, onStopReason)
    }

    private suspend fun runGeneration(
        rawTokens: IntArray,
        onToken: (String) -> Unit,
        onStopReason: (String) -> Unit
    ) {
        mutex.withLock {
            val h = handle
            if (h == 0L) { onStopReason("no_model"); return@withLock }
            interrupted = false

            // 每轮对话前重置对话状态（KV / 线性注意力循环状态），避免跨会话污染
            QnnNativeBridge.nativeReset(h)

            val reserve = maxNewTokensDefault.coerceAtMost(contextMax - 64).coerceAtLeast(32)
            val budget = (contextMax - reserve - 16).coerceAtLeast(128)
            val tokens = if (rawTokens.size > budget) {
                // 保留开头 system 与末尾最新提问
                val head = minOf(128, budget / 4)
                val tail = budget - head
                rawTokens.copyOfRange(0, head) + rawTokens.copyOfRange(rawTokens.size - tail, rawTokens.size)
            } else rawTokens
            if (tokens.isEmpty()) {
                onStopReason("stop")
                return@withLock
            }

            val tok = tokenizer
            val decoder = tok?.IncrementalDecoder()
            val stopIds = tok?.stopIds() ?: setOf(248044, 248046)
            val infCfg = lastInferenceConfig
            val forceGreedy = appContext?.let { prefs(it).getBoolean("force_greedy", false) } ?: false
            val useTemp = if (forceGreedy) 0.0f else infCfg.temperature.coerceIn(0f, 2f)
            val useTopK = if (forceGreedy) 1 else infCfg.topK.coerceIn(1, 1000)
            val useTopP = infCfg.topP.coerceIn(0.05f, 1.0f)
            val useRp = infCfg.repeatPenalty.coerceIn(1.0f, 2.0f)
            val startOk = QnnNativeBridge.nativeStartGeneration(
                h, tokens, maxNewTokensDefault,
                useTemp, useTopK, useTopP, useRp
            )
            if (!startOk) {
                val err = QnnNativeBridge.safeLastError()
                onStopReason("exception: ${err.ifBlank { "nativeStartGeneration 失败" }}")
                return@withLock
            }

            var hitStop = false
            var lastStatus = 0
            var errText = ""
            var totalEmitted = 0
            try {
                while (coroutineContext.isActive && !interrupted) {
                    val batch = QnnNativeBridge.nativePollTokens(h, 200)
                    if (batch.isNotEmpty()) {
                        val clean = ArrayList<Int>(batch.size)
                        for (id in batch) {
                            if (id in stopIds) {
                                hitStop = true
                            } else {
                                clean.add(id)
                            }
                        }
                        if (clean.isNotEmpty()) {
                            totalEmitted += clean.size
                            val text = decoder?.feed(clean.toIntArray()).orEmpty()
                            if (text.isNotEmpty()) onToken(text)
                        }
                        if (hitStop || totalEmitted >= maxNewTokensDefault) {
                            QnnNativeBridge.nativeInterrupt(h)
                        }
                    }
                    val done = QnnNativeBridge.nativeIsDone(h)
                    if (done && batch.isEmpty()) break
                }
                val tail = decoder?.flush().orEmpty()
                if (tail.isNotEmpty()) onToken(tail)

                val st = JSONObject(QnnNativeBridge.nativeStatsJson(h))
                runCatching { LogSystem.info("aibox.qnn", "QNN gen stats: ${st}") }
                lastStatus = st.optInt("status", 0)
                errText = st.optString("error", "")
                lastTokensPerSec = st.optDouble("tokensPerSecond", 0.0).toFloat()
                lastContextUsed = st.optInt("contextUsed", tokens.size)
            } catch (t: Throwable) {
                QnnNativeBridge.nativeInterrupt(h)
                onStopReason("exception: ${t.message ?: t.javaClass.simpleName}")
                return@withLock
            }

            val reason = when {
                interrupted -> "interrupted"
                errText.isNotBlank() && lastStatus !in listOf(0, 1, 4) -> "exception: $errText"
                lastStatus == 1 -> "interrupted"
                lastStatus == 4 -> "length"
                hitStop -> "stop"
                lastStatus < 0 -> "exception: ${errText.ifBlank { "QNN status=$lastStatus" }}"
                else -> "stop"
            }
            onStopReason(reason)
        }
    }

    override fun interrupt() {
        interrupted = true
        val h = handle
        if (h != 0L) runCatching { QnnNativeBridge.nativeInterrupt(h) }
    }

    override fun close() {
        val h = handle
        handle = 0L
        loaded = false
        val binH = activeBinHandle
        activeBinHandle = null
        // nativeClose may join HTP contexts; never run it on Android main thread.
        if (h != 0L) {
            val t = Thread {
                runCatching { QnnNativeBridge.nativeClose(h) }
                runCatching { binH?.close() }
            }
            t.isDaemon = true
            t.name = "aibox-qnn-close"
            t.start()
        } else {
            runCatching { binH?.close() }
        }
    }

    override fun stats(): BackendStats = BackendStats(
        tokensPerSecond = lastTokensPerSec,
        contextUsed = lastContextUsed,
        contextMax = contextMax,
        peakMemoryMb = 0L,
        thermalPercent = 0,
        backend = BackendType.QNN
    )
}
