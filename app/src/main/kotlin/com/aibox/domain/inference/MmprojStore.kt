package com.aibox.domain.inference

import android.content.Context
import com.aibox.util.log.LogSystem
import java.io.File
import java.security.MessageDigest

/**
 * mmproj（多模态视觉组件 / 投影器）的识别、查找与共享去重。
 *
 * 约定：主模型 GGUF 同目录下放置 `mmproj*.gguf`（文件名含 mmproj，大小写不敏感）。
 * 加载时按内容 SHA-256 在 `files/mmproj/<sha>.gguf` 建立共享硬链接：
 * 同一份 mmproj 被多个量化版本/重复导入引用时只占一份空间。
 * 同时保证 mmproj 不会误当成可加载的 LLM 出现在模型列表里。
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

    /**
     * 返回实际用于加载的 mmproj 路径：命中内容寻址共享缓存时直接复用，
     * 否则尝试在 `files/mmproj/<sha>.gguf` 建硬链接；不支持硬链接时退回原文件。
     * 仅在模型加载时调用一次，避免 UI 重组期反复算 hash。
     */
    fun resolveForModel(context: Context?, modelPath: String): File? {
        val source = findForModel(context, modelPath) ?: return null
        val ctx = context ?: return source
        val hash = runCatching { sha256Prefix(source) }.getOrNull() ?: return source
        val dir = File(ctx.filesDir, "mmproj").apply { mkdirs() }
        val target = File(dir, "$hash.gguf")
        if (target.exists() && target.length() == source.length()) {
            LogSystem.info("aibox.vision", "mmproj 复用共享缓存: ${source.name} -> ${target.name}")
            return target
        }
        runCatching {
            java.nio.file.Files.createLink(target.toPath(), source.toPath())
            LogSystem.info("aibox.vision", "mmproj 建立共享硬链接: ${source.name} -> ${target.name}")
        }.onFailure {
            LogSystem.warn("aibox.vision", "mmproj 共享链接不可用，使用原路径: ${it.message}")
        }
        return if (target.exists()) target else source
    }

    private fun sha256Prefix(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }.take(24)
    }
}
