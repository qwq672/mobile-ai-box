package com.aibox.domain.tool.builtin.github

import android.util.Base64
import com.aibox.domain.tool.builtin.SessionSandbox
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 迷你工作区（GitHub 仓库在会话沙盒里的本地副本）。
 *
 * 定位（`AIBox_迷你工作区计划_2026-12-10.md` §14.3 "repo 同步到沙盒子目录"）：
 * - 把仓库 checkout 到 `sandboxes/{sessionId}/workspace/{owner}__{repo}/`，AI 在本地读写。
 * - 索引 `.aibox-index.json` 记录每个文件的远端 sha，用于 status/diff，提交时带上。
 * - **不是真 git**：无 .git、无分支历史，只是一个"带索引的目录副本"——够 P1 用，别当 git 吹。
 * - 路径全程经 [SessionSandbox.resolveAllowed] 校验，防 `..` 穿越。
 *
 * 目录结构：
 * ```
 * sandboxes/{sessionId}/workspace/{owner}__{repo}/
 *     ├── .aibox-index.json   ← { "branch": "...", "files": { "path": "blobSha" } }
 *     └── <仓库文件...>
 * ```
 */
class WorkspaceManager(private val sandbox: SessionSandbox) {

    /** 仓库在工作区中的根目录。 */
    fun workspaceRoot(sessionId: String, owner: String, repo: String): File {
        val safeOwner = owner.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        val safeRepo = repo.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        val base = File(sandbox.sessionDir(sessionId), "workspace")
        return File(base, "${safeOwner}__${safeRepo}").apply { mkdirs() }
    }

    private fun indexFile(root: File) = File(root, ".aibox-index.json")

    /**
     * checkout：拉仓库树 + 逐文件内容，落到本地。
     * @param maxFiles 最多拉多少文件（防超大仓库撑爆），默认 200
     * @param maxBytes 单文件最大字节（大于则跳过并计入 skipped），默认 512KB
     */
    suspend fun checkout(
        sessionId: String, owner: String, repo: String, ref: String,
        transport: GitHubTransport, token: String,
        maxFiles: Int = 200, maxBytes: Int = 512 * 1024,
        progress: ((Float, String) -> Unit)? = null
    ): Outcome<CheckoutResult> = withContext(Dispatchers.IO) {
        val root = workspaceRoot(sessionId, owner, repo)
        val branch = ref.ifBlank { "HEAD" }

        // 1. 拉树
        val treePath = "repos/$owner/$repo/git/trees/${enc(branch)}"
        val treeJson = when (val r = transport.getJson(treePath, mapOf("recursive" to "1"), token)) {
            is Outcome.Failure -> return@withContext Outcome.Failure(r.reason)
            is Outcome.Success -> r.value
        }
        val items = JSONObject(treeJson).optJSONArray("tree") ?: JSONArray()
        val blobs = mutableListOf<Pair<String, String>>() // path -> sha
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            if (o.optString("type") != "blob") continue
            val path = o.optString("path", "")
            if (path.isEmpty() || path.startsWith(".aibox-index")) continue
            blobs.add(path to o.optString("sha", ""))
        }

        // 2. 逐文件拉内容（用 git blob API，base64）
        val index = JSONObject()
        index.put("branch", branch)
        index.put("owner", owner)
        index.put("repo", repo)
        val filesObj = JSONObject()
        var written = 0
        var skipped = 0
        val total = blobs.size.coerceAtMost(maxFiles)
        for ((path, sha) in blobs) {
            if (written >= maxFiles) { skipped++; continue }
            val contentPath = "repos/$owner/$repo/git/blobs/$sha"
            val r = transport.getJson(contentPath, emptyMap(), token)
            if (r !is Outcome.Success) { skipped++; continue }
            val content = JSONObject(r.value).optString("content", "").replace("\n", "")
            val bytes = try {
                Base64.decode(content, Base64.DEFAULT)
            } catch (e: Throwable) { skipped++; continue }
            if (bytes.size > maxBytes) { skipped++; continue }
            val dest = safeResolve(root, path)
            if (dest == null) { skipped++; continue }
            dest.parentFile?.mkdirs()
            dest.writeBytes(bytes)
            filesObj.put(path, sha)
            written++
            progress?.invoke(written / total.toFloat(), "checkout $path")
        }
        index.put("files", filesObj)
        indexFile(root).writeText(index.toString())

        Outcome.Success(CheckoutResult(written, skipped, root.absolutePath, branch))
    }

    /** 读索引。 */
    fun readIndex(sessionId: String, owner: String, repo: String): JSONObject? {
        val f = indexFile(workspaceRoot(sessionId, owner, repo))
        if (!f.exists()) return null
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /**
     * status：对比本地文件与索引 sha（用本地内容算 git blob sha），列出 modified / deleted / added。
     * git blob sha = sha1("blob <len>\0" + bytes)。
     */
    suspend fun status(sessionId: String, owner: String, repo: String): Outcome<StatusResult> = withContext(Dispatchers.IO) {
        val root = workspaceRoot(sessionId, owner, repo)
        val index = readIndex(sessionId, owner, repo)
            ?: return@withContext Outcome.Failure("工作区未 checkout。请先 checkout ${owner}/${repo}")
        val filesObj = index.optJSONObject("files") ?: JSONObject()
        val modified = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val added = mutableListOf<String>()

        val keys = filesObj.keys()
        while (keys.hasNext()) {
            val path = keys.next()
            val f = safeResolve(root, path)
            if (f == null || !f.exists()) { deleted.add(path); continue }
            val localSha = gitBlobSha(f.readBytes())
            if (localSha != filesObj.optString(path)) modified.add(path)
        }
        // 扫描新增文件（排除索引自身）
        walkFiles(root).forEach { f ->
            val rel = f.relativeTo(root).path.replace(File.separatorChar, '/')
            if (rel == ".aibox-index.json" || filesObj.has(rel)) return@forEach
            if (rel.startsWith(".aibox-")) return@forEach
            added.add(rel)
        }

        Outcome.Success(StatusResult(modified.sorted(), deleted.sorted(), added.sorted()))
    }

    /** 读取工作区中某个文件的完整文本（给"看整个文件"用，可选偏移/长度分段）。 */
    suspend fun readFile(sessionId: String, owner: String, repo: String, path: String, offset: Int = 0, length: Int = Int.MAX_VALUE): Outcome<String> = withContext(Dispatchers.IO) {
        val root = workspaceRoot(sessionId, owner, repo)
        val f = safeResolve(root, path) ?: return@withContext Outcome.Failure("非法路径：$path")
        if (!f.exists() || !f.isFile) return@withContext Outcome.Failure("文件不存在：$path")
        val bytes = f.readBytes()
        val text = String(bytes, Charsets.UTF_8)
        if (offset >= text.length) return@withContext Outcome.Success("")
        val end = (offset + length.toLong()).coerceAtMost(text.length.toLong()).toInt()
        Outcome.Success(text.substring(offset, end))
    }

    /** 写工作区文件（本地，不提交）。返回本地 blob sha。 */
    suspend fun writeFile(sessionId: String, owner: String, repo: String, path: String, content: String): Outcome<String> = withContext(Dispatchers.IO) {
        val root = workspaceRoot(sessionId, owner, repo)
        val f = safeResolve(root, path) ?: return@withContext Outcome.Failure("非法路径：$path")
        f.parentFile?.mkdirs()
        f.writeText(content)
        Outcome.Success(gitBlobSha(f.readBytes()))
    }

    /** 列出工作区文件（相对路径）。 */
    suspend fun listFiles(sessionId: String, owner: String, repo: String): Outcome<List<String>> = withContext(Dispatchers.IO) {
        val root = workspaceRoot(sessionId, owner, repo)
        Outcome.Success(walkFiles(root).map { it.relativeTo(root).path.replace(File.separatorChar, '/') }.sorted())
    }

    /** 更新索引里某文件的 sha（提交成功后调用）。 */
    fun updateIndexSha(sessionId: String, owner: String, repo: String, path: String, sha: String) {
        val root = workspaceRoot(sessionId, owner, repo)
        val index = readIndex(sessionId, owner, repo) ?: return
        val files = index.optJSONObject("files") ?: JSONObject().also { index.put("files", it) }
        files.put(path, sha)
        indexFile(root).writeText(index.toString())
    }

    // ---- 内部工具 ----

    private fun safeResolve(root: File, rel: String): File? {
        if (rel.contains("..") || rel.startsWith("/") || rel.startsWith("\\")) return null
        val f = File(root, rel).canonicalFile
        val r = root.canonicalFile
        return if (f.path == r.path || f.path.startsWith(r.path + File.separator)) f else null
    }

    private fun walkFiles(root: File): List<File> {
        if (!root.exists()) return emptyList()
        return root.walkTopDown().filter { it.isFile }.toList()
    }

    /** git blob object sha1。 */
    private fun gitBlobSha(bytes: ByteArray): String {
        val header = "blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8)
        val all = header + bytes
        val md = java.security.MessageDigest.getInstance("SHA-1")
        return md.digest(all).joinToString("") { "%02x".format(it) }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    data class CheckoutResult(val files: Int, val skipped: Int, val rootPath: String, val branch: String)
    data class StatusResult(val modified: List<String>, val deleted: List<String>, val added: List<String>) {
        fun isClean() = modified.isEmpty() && deleted.isEmpty() && added.isEmpty()
        fun summary(): String = buildString {
            append("modified=${modified.size}, deleted=${deleted.size}, added=${added.size}")
            if (modified.isNotEmpty()) append("\n  M: ${modified.joinToString(", ")}")
            if (deleted.isNotEmpty()) append("\n  D: ${deleted.joinToString(", ")}")
            if (added.isNotEmpty()) append("\n  A: ${added.joinToString(", ")}")
        }
    }
}
