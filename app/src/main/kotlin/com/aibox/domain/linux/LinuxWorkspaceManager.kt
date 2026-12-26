package com.aibox.domain.linux

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * 统一 Linux / 工具工作区目录。
 *
 * 结构（proot 启动时整体绑定为容器内 `/workspace`）：
 * ```
 * filesDir/linux-workspace/workspace/
 * ├── uploads/    用户在聊天里上传的图片、文件、文档原文件
 * ├── outputs/    AI / 工具生成的产物（默认建议写到 outputs/）
 * └── downloads/  沙盒内下载的文件
 * ```
 */
class LinuxWorkspaceManager(private val context: Context) {

    val workspaceRoot: File
        get() = File(context.filesDir, "linux-workspace/workspace")

    val uploadsDir: File get() = File(workspaceRoot, "uploads")
    val outputsDir: File get() = File(workspaceRoot, "outputs")
    val downloadsDir: File get() = File(workspaceRoot, "downloads")

    fun ensureLayout() {
        workspaceRoot.mkdirs()
        uploadsDir.mkdirs()
        outputsDir.mkdirs()
        downloadsDir.mkdirs()
    }

    /** 把相对路径（或 /workspace/...）解析为工作区内真实文件，拒绝越界 `..`。 */
    fun resolveSafe(pathOrRel: String): File? = runCatching {
        ensureLayout()
        val raw = pathOrRel.trim().replace('\\', '/')
        val root = workspaceRoot.canonicalFile
        val candidate = when {
            raw.isBlank() || raw == "/" || raw == "/workspace" -> root
            raw.startsWith("/workspace/") -> File(root, raw.removePrefix("/workspace/"))
            raw.startsWith("/") -> {
                // 已是宿主绝对路径时要求仍落在 workspace 内
                File(raw)
            }
            else -> File(root, raw)
        }
        val canonical = candidate.canonicalFile
        val ok = canonical.path == root.path || canonical.path.startsWith(root.path + File.separator)
        if (!ok || canonical.path.contains("${File.separator}..${File.separator}")) null else canonical
    }.getOrNull()

    /** 工作区内 cwd 相对路径规范化：返回空串（根）或 `uploads/sub` 形式。 */
    fun normalizeRelative(cwd: String): String {
        if (cwd.isBlank() || cwd == "/" || cwd == "." || cwd == "/workspace") return ""
        return cwd.removePrefix("/workspace/").removePrefix("/").trimEnd('/')
            .let { if (it == "." || it == "..") "" else it }
    }

    fun relativePathOf(file: File): String {
        val root = workspaceRoot.canonicalPath
        val p = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return when {
            p == root -> ""
            p.startsWith(root + File.separator) -> p.removePrefix(root + File.separator)
            else -> file.name
        }
    }

    /** 把本地附件缓存文件复制一份进工作区 uploads，自动避免重名覆盖，返回落盘后的相对路径。 */
    fun copyFileToUploads(sourceFile: File, preferredName: String): String? = runCatching {
        ensureLayout()
        val safeName = sanitizeFileName(preferredName)
        var target = File(uploadsDir, safeName)
        var idx = 1
        while (target.exists()) {
            val stem = safeName.substringBeforeLast('.', safeName)
            val ext = safeName.substringAfterLast('.', "")
            val candidateName = if (ext.isNotEmpty()) "$stem-$idx.$ext" else "$safeName-$idx"
            target = File(uploadsDir, candidateName)
            idx++
        }
        sourceFile.inputStream().use { ins -> target.outputStream().use { out -> ins.copyTo(out) } }
        relativePathOf(target)
    }.getOrNull()

    /** 直接把 SAF content URI 流式复制到指定工作区目录（默认 uploads）。 */
    fun importUriToWorkspace(uri: Uri, relativeDir: String = "uploads"): Result<String> = runCatching {
        ensureLayout()
        val dir = resolveSafe(if (relativeDir.isBlank()) "uploads" else relativeDir)
            ?: error("目标目录不在工作区内")
        if (dir.exists() && !dir.isDirectory) error("目标路径不是目录")
        dir.mkdirs()

        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        val safeName = sanitizeFileName(name ?: "file_${System.currentTimeMillis()}")
        var target = File(dir, safeName)
        var idx = 1
        while (target.exists()) {
            val stem = safeName.substringBeforeLast('.', safeName)
            val ext = safeName.substringAfterLast('.', "")
            target = File(dir, if (ext.isNotEmpty()) "$stem-$idx.$ext" else "$safeName-$idx")
            idx++
        }
        context.contentResolver.openInputStream(uri)?.use { ins ->
            target.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > 256L * 1024 * 1024) {
                        throw IllegalArgumentException("文件超过 256MB 上限")
                    }
                    out.write(buf, 0, n)
                }
            }
        } ?: error("无法读取所选文件")
        relativePathOf(target)
    }

    fun listChildren(relativeDir: String): List<File>? {
        val dir = resolveSafe(relativeDir) ?: return null
        if (!dir.exists() || !dir.isDirectory) return null
        val items = dir.listFiles()?.toList() ?: emptyList()
        return items.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            .take(1000)
    }

    fun workspaceStats(): Pair<Int, Long> {
        ensureLayout()
        var count = 0
        var bytes = 0L
        val stack = ArrayDeque<File>()
        stack.add(workspaceRoot)
        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            val kids = f.listFiles() ?: continue
            for (k in kids) {
                if (k.isDirectory) stack.add(k)
                else {
                    count++
                    bytes += k.length()
                }
            }
        }
        return count to bytes
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.replace('\\', '_').replace('/', '_')
            .replace(Regex("[\\u0000-\\u001F]"), "")
            .trim().trim('.')
            .take(96)
        return if (cleaned.isBlank()) "file_${System.currentTimeMillis()}" else cleaned
    }
}

/** 跨模块共享的 Linux 工作区/运行时单例（AttachmentStore、工具、UI 共用同一实例与状态流）。 */
object LinuxRuntimeProvider {
    @Volatile private var ws: LinuxWorkspaceManager? = null
    @Volatile private var rt: ProotLinuxRuntime? = null

    fun workspace(context: Context): LinuxWorkspaceManager =
        ws ?: synchronized(this) {
            ws ?: LinuxWorkspaceManager(context.applicationContext).also { ws = it }
        }

    fun runtime(context: Context): ProotLinuxRuntime =
        rt ?: synchronized(this) {
            rt ?: ProotLinuxRuntime(context.applicationContext, workspace(context)).also { rt = it }
        }

    @Volatile private var comp: LinuxComponentManager? = null
    @Volatile private var desk: LinuxDesktopSession? = null

    fun components(context: Context): LinuxComponentManager =
        comp ?: synchronized(this) {
            comp ?: LinuxComponentManager(context.applicationContext, runtime(context), workspace(context)).also { comp = it }
        }

    fun desktop(context: Context): LinuxDesktopSession =
        desk ?: synchronized(this) {
            desk ?: LinuxDesktopSession(context.applicationContext, runtime(context), workspace(context)).also { desk = it }
        }
}
