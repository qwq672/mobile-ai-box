package com.aibox.domain.inference

import android.content.Context
import com.aibox.util.log.LogSystem
import java.io.File

/**
 * mmproj（多模态视觉组件 / 投影器）的识别与查找。
 *
 * 约定：主模型 GGUF 同目录下放置 `mmproj*.gguf`（文件名含 mmproj，大小写不敏感）。
 * 目前只做「同目录查找 + 就绪探测」；跨模型共享去重（files/mmproj/<sha256>.gguf）留待
 * 模型管理改造时接入，这里先保证不会把 mmproj 误当成可加载的 LLM 显示在模型列表里。
 */
object MmprojStore {

    fun looksLikeMmproj(fileName: String): Boolean {
        val n = fileName.lowercase()
        return n.endsWith(".gguf") && n.contains("mmproj")
    }

    /**
     * 查找与主模型配套的 mmproj。优先同目录文件名最接近的、其次体积最大的（F16 优先于量化档）。
     * 找不到返回 null（纯文本模型）。
     */
    fun findForModel(context: Context?, modelPath: String): File? {
        val model = File(modelPath)
        val dir = model.parentFile ?: return null
        val candidates = dir.listFiles { f -> f.isFile && looksLikeMmproj(f.name) } ?: return null
        if (candidates.isEmpty()) return null
        val stem = model.nameWithoutExtension.lowercase()
        // 同名前缀（如 Qwen3.5-2B-Q4_0 + Qwen3.5-2B-mmproj-F16）优先，否则退回体积最大者
        val matched = candidates.maxByOrNull { f ->
            val n = f.name.lowercase()
            val prefixBonus = if (stem.isNotEmpty() && n.startsWith(stem.take(8))) 1_000_000_000L else 0L
            prefixBonus + f.length()
        }
        LogSystem.info(
            "aibox.vision",
            "mmproj 匹配: model=${model.name} -> ${matched?.name} (${matched?.length()?.div(1024 * 1024) ?: 0}MB)"
        )
        return matched
    }
}
