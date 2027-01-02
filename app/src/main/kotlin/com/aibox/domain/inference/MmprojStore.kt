package com.aibox.domain.inference

import android.content.Context
import com.aibox.util.log.LogSystem
import java.io.File

/**
 * mmproj（视觉组件 / 投影器）与具体主模型的严格绑定。
 *
 * 规则（不再共用乱挂）：
 * 1. 优先使用用户为某个模型显式绑定的 mmproj（持久化在 SharedPreferences，按模型文件路径记录）；
 * 2. 未显式绑定时，只做「同系列 + 同参数量级 + 去量化后型号一致」的严格同目录自动匹配，
 *    匹配不到一律返回 null（纯文本模型绝不硬塞别的 mmproj）；
 * 3. 不再使用跨模型共享硬链接缓存，模型加载时直接加载自己绑定的 mmproj 文件。
 */
object MmprojStore {

    private const val PREFS = "mmproj_model_bindings_v2"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun looksLikeMmproj(fileName: String): Boolean {
        val n = fileName.lowercase()
        return n.endsWith(".gguf") && n.contains("mmproj")
    }

    /** 读取用户为该模型显式绑定的 mmproj（文件已不存在则忽略并清理）。 */
    fun getBoundMmprojFile(context: Context?, modelPath: String): File? {
        val ctx = context ?: return null
        val key = canonicalKey(modelPath)
        val p = prefs(ctx).getString(key, null) ?: return null
        val f = File(p)
        if (f.isFile && f.length() > 0) return f
        prefs(ctx).edit().remove(key).apply()
        return null
    }

    /** 用户显式为模型绑定一个视觉组件文件。 */
    fun bindMmproj(context: Context?, modelPath: String, mmprojPath: String) {
        val ctx = context ?: return
        val f = File(mmprojPath)
        if (!f.isFile) return
        prefs(ctx).edit().putString(canonicalKey(modelPath), f.absolutePath).apply()
        LogSystem.info("aibox.vision", "mmproj 显式绑定: ${File(modelPath).name} -> ${f.name}")
    }

    /** 解除用户显式绑定（解除后回到严格自动匹配；若无严格匹配则为纯文本）。 */
    fun unbindMmproj(context: Context?, modelPath: String) {
        val ctx = context ?: return
        prefs(ctx).edit().remove(canonicalKey(modelPath)).apply()
        LogSystem.info("aibox.vision", "mmproj 解除绑定: ${File(modelPath).name}")
    }

    private fun canonicalKey(path: String): String =
        runCatching { File(path).canonicalPath }.getOrDefault(path)

    /** 去掉量化后缀得到型号基名，如 qwen3.5-2b-q4_k_m -> qwen3.5-2b。 */
    private fun stripQuant(stemLower: String): String {
        var s = stemLower.replace('_', '-').replace(" ", "-")
        s = s.replace(Regex("(?i)-(ud-)?q[2-8](-[a-z0-9]+)+.*$"), "")
        s = s.replace(Regex("(?i)-(q[2-8]_0|f16|bf16|f32)(-.*)?$"), "")
        s = s.replace(Regex("(?i)-(instruct|it|chat)$"), "")
        return s.trim('-')
    }

    private fun sizeTokens(lower: String): Set<String> =
        Regex("(?i)(\\d+(?:\\.\\d+)?)b(?![a-z])").findAll(lower).map { it.groupValues[1] + "b" }.toSet()

    private fun familyTokens(lowerBase: String): Set<String> =
        lowerBase.split('-', '.', '_').filter { it.length >= 3 && it.any(Char::isLetter) }.toSet()

    /** 查找该模型绑定的视觉组件：显式绑定优先，其次严格同型号自动匹配；找不到返回 null。 */
    fun findForModel(context: Context?, modelPath: String): File? {
        getBoundMmprojFile(context, modelPath)?.let { return it }
        val model = File(modelPath)
        val dir = model.parentFile ?: return null
        val candidates = dir.listFiles { f -> f.isFile && looksLikeMmproj(f.name) } ?: return null
        if (candidates.isEmpty()) return null

        val modelBase = stripQuant(model.nameWithoutExtension.lowercase())
        val modelSizes = sizeTokens(model.nameWithoutExtension)
        val modelFams = familyTokens(modelBase)

        var best: File? = null
        var bestScore = -1L
        for (f in candidates) {
            val n = f.nameWithoutExtension.lowercase().replace("mmproj", "")
            val candBase = stripQuant(n)
            val candSizes = sizeTokens(f.nameWithoutExtension)
            // 双方都有参数量标签时必须完全一致（2B 模型绝不挂 4B 的 mmproj）
            if (modelSizes.isNotEmpty() && candSizes.isNotEmpty() && modelSizes.intersect(candSizes).isEmpty()) continue

            val candFams = familyTokens(candBase)
            val sharedFams = modelFams.intersect(candFams)
            val exactBaseMatch = modelBase.isNotEmpty() && (candBase.contains(modelBase) || modelBase.contains(candBase))
            if (sharedFams.isEmpty()) continue
            if (!exactBaseMatch && !(modelSizes.isNotEmpty() && modelSizes == candSizes)) continue

            val score = (if (exactBaseMatch) 1_000_000L else 0L) +
                sharedFams.size * 10_000L +
                (if (modelSizes.isNotEmpty() && modelSizes.intersect(candSizes).isNotEmpty()) 100_000L else 0L)
            if (score > bestScore || (score == bestScore && f.length() > (best?.length() ?: 0L))) {
                best = f
                bestScore = score
            }
        }
        if (best != null) {
            LogSystem.info("aibox.vision", "mmproj 严格匹配: model=${model.name} -> ${best.name}")
        }
        return best
    }

    /** 返回实际用于加载的 mmproj 路径（仅用户绑定或严格匹配，不做跨模型共享硬链接）。 */
    fun resolveForModel(context: Context?, modelPath: String): File? = findForModel(context, modelPath)
}
