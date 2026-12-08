package com.aibox.domain.tool.builtin

import android.content.Context
import java.io.File

/**
 * 逻辑会话沙盒（Agent 愿景 §4 的"第一步"：文件工具路径白名单）。
 *
 * 不是安全沙盒——只是把文件工具的读写限制在应用私有目录内，并拒绝 `..` 穿越，
 * 避免模型用 file_write 写到系统/外部路径造成破坏。App 私有目录内的既有用法照常可用。
 *
 * 目录结构（惰性创建，绝大多数会话不碰文件）：
 * ```
 * filesDir/sandboxes/{sessionId}/inputs/   用户附件（预留）
 * filesDir/sandboxes/{sessionId}/outputs/  AI 生成的文件
 * ```
 *
 * 生命周期：保守默认——删会话不自动删文件，避免误删用户数据；用户可在文件卡手动清。
 */
class SessionSandbox(private val appContext: Context) {
    private val root: File by lazy { appContext.filesDir.canonicalFile }

    /** 会话沙盒目录（惰性 mkdir，首次写文件才创建）。 */
    fun sessionDir(sessionId: String): File {
        val safeId = sessionId.ifBlank { "default" }.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(File(root, "sandboxes"), safeId).apply { mkdirs() }
    }

    fun outputsDir(sessionId: String): File = File(sessionDir(sessionId), "outputs").apply { mkdirs() }
    fun inputsDir(sessionId: String): File = File(sessionDir(sessionId), "inputs").apply { mkdirs() }

    /**
     * 校验路径是否允许读写：必须在应用私有目录内（filesDir/cacheDir），且 canonical 化后不越界。
     * 返回 canonical File 或 null（拒绝）。
     */
    fun resolveAllowed(path: String): File? = runCatching {
        val requested = File(path)
        val canonical = requested.canonicalFile
        val filesRoot = root
        val cacheRoot = appContext.cacheDir.canonicalFile
        val inFiles = canonical.path == filesRoot.path || canonical.path.startsWith(filesRoot.path + File.separator)
        val inCache = canonical.path == cacheRoot.path || canonical.path.startsWith(cacheRoot.path + File.separator)
        if (canonical.path.contains("..")) return null
        if (!inFiles && !inCache) return null
        canonical
    }.getOrNull()
}
