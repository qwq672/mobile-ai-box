package com.aibox.domain.tool.builtin.zchat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * ZChat 小程序多文件本地工程工作区（v24 合并批）。
 *
 * - 工程目录：`filesDir/zchat_projects/<project>/`
 * - 元数据目录（**故意放在工程目录外**，不计入 20 文件 / 10MB 上传配额）：`filesDir/zchat_project_meta/<project>.json`
 * - 安全：拒绝 `..` / 绝对路径 / 反斜杠归一后越界 / 隐藏文件段 / 非白名单扩展名；canonicalPath 二次校验必须在工程目录内。
 * - 配额：最多 [MAX_FILES] 个文件、总大小不超过 [MAX_TOTAL_BYTES]（与官方前端 `_MA_MAX_FILES/_MA_MAX_TOTAL` 对齐）。
 */
class ZChatMiniAppWorkspace(private val context: Context) {

    companion object {
        const val MAX_FILES = 20
        const val MAX_TOTAL_BYTES = 10L * 1024 * 1024
        private val PROJECT_RE = Regex("^[A-Za-z0-9_\\-]{1,40}$")
        private val SEGMENT_RE = Regex("^[A-Za-z0-9_\\-.\\u4e00-\\u9fa5()\\[\\] ]{1,80}$")
        private val ALLOWED_EXT = setOf(
            "html", "htm", "css", "js", "mjs", "json", "txt", "md",
            "svg", "png", "jpg", "jpeg", "gif", "webp", "ico",
            "woff", "woff2", "ttf", "otf", "mp3", "wav"
        )
    }

    data class ProjectMeta(
        val project: String,
        val rid: String = "",
        val name: String = "",
        val intro: String = "",
        val kind: String = "app",
        val updatedAt: Long = System.currentTimeMillis()
    )

    data class FileItem(val relPath: String, val file: File, val size: Long)
    data class UploadBundle(val files: List<Pair<String, File>>, val totalBytes: Long)

    private val projectsRoot: File get() = File(context.filesDir, "zchat_projects")
    private val metaRoot: File get() = File(context.filesDir, "zchat_project_meta")

    fun validateProject(project: String): String {
        val p = project.trim()
        require(p.isNotEmpty()) { "缺少 project 参数（工程名，1~40 位字母/数字/下划线/连字符）。" }
        require(PROJECT_RE.matches(p)) { "非法工程名「$p」：只允许 1~40 位字母、数字、下划线、连字符（不要用斜杠、空格或 ..）。" }
        return p
    }

    fun projectDir(project: String, create: Boolean = false): File {
        val p = validateProject(project)
        val root = projectsRoot.canonicalFile
        val dir = File(root, p).canonicalFile
        require(dir.path.startsWith(root.path + File.separator)) { "非法工程目录（路径穿越被拦截）。" }
        if (create && !dir.exists()) dir.mkdirs()
        return dir
    }

    /** 清洗相对路径；返回规范化的正斜杠相对路径。 */
    fun sanitizeRelPath(rawPath: String): String {
        val raw = rawPath.trim().replace('\\', '/')
        require(raw.isNotBlank()) { "文件 path 不能为空。" }
        require(!raw.startsWith("/") && !raw.startsWith("~") && !raw.contains("://") && !raw.contains(":")) {
            "非法文件路径「$raw」：只接受相对路径（如 index.html、css/style.css、js/app.js），不能是绝对路径或 URL。"
        }
        var clean = raw.removePrefix("./")
        require(clean.length <= 120) { "路径过长（最多 120 字符）：$clean" }
        val parts = clean.split('/')
        require(parts.none { it.isEmpty() || it == "." || it == ".." }) {
            "非法路径段「$clean」：不允许空目录段或 .. 目录穿越。"
        }
        for (seg in parts) {
            require(!seg.startsWith(".")) { "不允许隐藏文件段「$seg」。" }
            require(SEGMENT_RE.matches(seg)) { "路径段含不支持字符：「$seg」" }
        }
        val last = parts.last()
        val ext = last.substringAfterLast('.', "").lowercase()
        require(ext in ALLOWED_EXT) {
            "不支持的文件类型「.$ext」：仅支持 ${ALLOWED_EXT.sorted().joinToString("/")}。"
        }
        return parts.joinToString("/")
    }

    private fun resolveInsideProject(project: String, relPath: String, createParent: Boolean = false): Pair<File, String> {
        val clean = sanitizeRelPath(relPath)
        val dir = projectDir(project).canonicalFile
        val f = File(dir, clean).canonicalFile
        require(f.path.startsWith(dir.path + File.separator)) { "路径越界（被 canonicalPath 检查拦截）：$clean" }
        if (createParent) f.parentFile?.mkdirs()
        return f to clean
    }

    fun listProjects(): List<ProjectMeta> {
        val dirs = projectsRoot.listFiles { f -> f.isDirectory && PROJECT_RE.matches(f.name) }?.toList().orEmpty()
        return dirs.map { loadMeta(it.name) }.sortedByDescending { it.updatedAt }
    }

    fun loadMeta(project: String): ProjectMeta {
        val p = validateProject(project)
        val f = File(metaRoot, "$p.json")
        if (!f.exists()) return ProjectMeta(project = p, name = p)
        return runCatching {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            ProjectMeta(
                project = p,
                rid = o.optString("rid", ""),
                name = o.optString("name", "").ifBlank { p },
                intro = o.optString("intro", ""),
                kind = if (o.optString("kind") == "game") "game" else "app",
                updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
            )
        }.getOrDefault(ProjectMeta(project = p, name = p))
    }

    fun saveMeta(meta: ProjectMeta) {
        val p = validateProject(meta.project)
        metaRoot.mkdirs()
        val o = JSONObject()
            .put("project", p)
            .put("rid", meta.rid)
            .put("name", meta.name)
            .put("intro", meta.intro)
            .put("kind", meta.kind)
            .put("updatedAt", meta.updatedAt)
        File(metaRoot, "$p.json").writeText(o.toString(), Charsets.UTF_8)
    }

    fun listFiles(project: String): List<FileItem> {
        val dir = projectDir(project)
        if (!dir.exists()) return emptyList()
        return dir.walkTopDown()
            .filter { it.isFile }
            .map { f ->
                val rel = f.relativeTo(dir).invariantSeparatorsPath
                FileItem(rel, f, f.length())
            }
            .toList()
            .sortedWith(compareBy<FileItem> { if (it.relPath == "index.html") 0 else 1 }.thenBy { it.relPath })
    }

    /** 增量写入文件（单文件或批量），返回更新后的文件列表摘要。 */
    fun writeFiles(
        project: String,
        items: List<Pair<String, String>>,
        name: String? = null,
        intro: String? = null,
        kind: String? = null,
        rid: String? = null
    ): Pair<List<String>, ProjectMeta> {
        require(items.isNotEmpty()) { "没有要写入的文件：请提供 path+content 或 files_json。" }
        val dir = projectDir(project, create = true)
        // 先全部校验路径与单文件编码大小，避免写一半才报错
        val resolved = items.map { (rawPath, content) ->
            val (f, clean) = resolveInsideProject(project, rawPath, createParent = false)
            val bytes = content.toByteArray(StandardCharsets.UTF_8)
            Triple(f, clean, bytes)
        }.distinctBy { it.second }

        val existing = listFiles(project).associateBy { it.relPath }.toMutableMap()
        for ((f, clean, bytes) in resolved) {
            existing[clean] = FileItem(clean, f, bytes.size.toLong())
        }
        val prospectiveFiles = existing.values.toList()
        require(prospectiveFiles.size <= MAX_FILES) {
            "工程文件数将达 ${prospectiveFiles.size} 个，超过官方上限 $MAX_FILES 个。请合并资源或减少文件数后再写。"
        }
        val totalBytes = prospectiveFiles.sumOf { it.size }
        require(totalBytes <= MAX_TOTAL_BYTES) {
            "工程总大小将达 ${"%.1f".format(totalBytes / 1048576.0)} MB，超过上限 10 MB。"
        }

        for ((f, _, bytes) in resolved) {
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }
        val oldMeta = loadMeta(project)
        val nextMeta = oldMeta.copy(
            name = name?.takeIf { it.isNotBlank() } ?: oldMeta.name,
            intro = intro ?: oldMeta.intro,
            kind = when (kind) {
                "app", "game" -> kind
                else -> oldMeta.kind
            },
            rid = rid?.takeIf { it.isNotBlank() } ?: oldMeta.rid,
            updatedAt = System.currentTimeMillis()
        )
        saveMeta(nextMeta)
        return resolved.map { it.second } to nextMeta
    }

    fun readFile(project: String, relPath: String, maxChars: Int = 30000): String {
        val (f, clean) = resolveInsideProject(project, relPath)
        require(f.exists() && f.isFile) { "文件不存在：$clean" }
        val ext = clean.substringAfterLast('.', "").lowercase()
        require(ext in setOf("html", "htm", "css", "js", "mjs", "json", "txt", "md", "svg")) {
            "二进制文件不支持按文本读取（可读取 html/css/js/json/md/svg 源码）。"
        }
        val text = f.readText(Charsets.UTF_8)
        return if (text.length > maxChars) text.take(maxChars) + "\n…（已截断，原文件共 ${text.length} 字符）" else text
    }

    fun removeFile(project: String, relPath: String): Boolean {
        val (f, _) = resolveInsideProject(project, relPath)
        if (!f.exists()) return false
        val deleted = f.delete()
        // 顺手清理空目录
        var parent = f.parentFile
        val root = projectDir(project)
        while (parent != null && parent != root && parent.listFiles()?.isEmpty() == true) {
            parent.delete()
            parent = parent.parentFile
        }
        return deleted
    }

    /** 收集上传文件：必须存在根 index.html，≤20 文件、≤10MB。index.html 排首位。 */
    fun collectForUpload(project: String): UploadBundle {
        val list = listFiles(project)
        require(list.isNotEmpty()) { "工程「$project」为空，请先用 write 写入 index.html 等文件。" }
        require(list.any { it.relPath == "index.html" }) {
            "根目录缺少 index.html（官方要求小程序入口文件名为根目录 index.html，请用 path=\"index.html\" 写入入口文件）。"
        }
        require(list.size <= MAX_FILES) { "文件数 ${list.size} 超过上限 $MAX_FILES。" }
        val total = list.sumOf { it.size }
        require(total <= MAX_TOTAL_BYTES) { "总大小超过 10 MB 上限（当前 ${total / 1024} KB）。" }
        // 文本文件 UTF-8 校验已通过扩展名过滤；返回 (相对路径, 文件) 列表
        return UploadBundle(list.map { it.relPath to it.file }, total)
    }
}
