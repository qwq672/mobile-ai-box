package com.aibox.domain.tool.builtin.github

import android.util.Base64
import com.aibox.domain.tool.ParamSpec
import com.aibox.domain.tool.ParamType
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolCategory
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolParameterSchema
import com.aibox.domain.tool.ToolResult
import com.aibox.domain.tool.ToolSettingsRepository
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * GitHub 写工具（P1，ADVANCED 需确认）。
 *
 * 与只读的 [GitHubTool] 分开，因为现有确认闸门是**工具级**的（按 Tool.category）——
 * 写必须整体标 ADVANCED，读则保持 BASIC 自动执行，混在一个工具里做不到这个粒度。
 *
 * action：
 * - `checkout`：拉仓库到本地工作区（只读远端，但写本地 → 归写工具，避免自动触发大下载）
 * - `commit`：把工作区 status 里的 modified/added 文件逐个提交到 GitHub（contents API）
 * - `edit`：直接改远端单个文件（contents API，自动取 sha）
 * - `download`：把指定 raw 文件/制品下到沙盒 outputs
 *
 * 每个写 action 都会进入 ToolRegistry 的 confirmCallback（除非用户在白名单里 autoConfirm）。
 *
 * 零异常约定：失败返回 Outcome.Failure 或 success=false 的 ToolResult。
 */
class GitHubWriteTool(
    private val transport: GitHubTransport,
    private val workspace: WorkspaceManager,
    private val sandbox: com.aibox.domain.tool.builtin.SessionSandbox,
    private val toolSettingsRepository: ToolSettingsRepository
) : Tool {
    override val id: String = "github_write"
    override val displayName: String = "GitHub 写入"
    override val description: String =
        "修改 GitHub 仓库：checkout 到本地工作区、commit 本地变更、edit 单文件、download 文件/制品到沙盒。" +
        "所有写操作执行前会请求用户确认。"
    override val category: ToolCategory = ToolCategory.ADVANCED
    override val icon: String = "✎"

    override val options: List<com.aibox.domain.tool.ToolOptionSpec> = listOf(
        com.aibox.domain.tool.ToolOptionSpec(
            key = "token", title = "GitHub Personal Access Token",
            description = "与 GitHub 只读工具共用同一 token；写操作需 Contents(读写) 权限。",
            type = com.aibox.domain.tool.ToolOptionType.TEXT, defaultValue = ""
        )
    )

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = listOf(
            ParamSpec(name = "action", type = ParamType.STRING,
                description = "checkout（拉到本地）/ commit（提交本地变更）/ edit（改单文件）/ download（下文件到沙盒）",
                enum = listOf("checkout", "commit", "edit", "download")),
            ParamSpec(name = "owner", type = ParamType.STRING, description = "仓库所有者"),
            ParamSpec(name = "repo", type = ParamType.STRING, description = "仓库名")
        ),
        optional = listOf(
            ParamSpec(name = "ref", type = ParamType.STRING, description = "分支，默认 HEAD", default = "HEAD"),
            ParamSpec(name = "session_id", type = ParamType.STRING, description = "会话 ID，默认 default", default = "default"),
            ParamSpec(name = "path", type = ParamType.STRING, description = "edit 的远端文件路径 / download 的仓库内文件路径"),
            ParamSpec(name = "content", type = ParamType.STRING, description = "edit 的新文件内容"),
            ParamSpec(name = "message", type = ParamType.STRING, description = "commit/edit 的提交说明", default = "Update via AIBox"),
            ParamSpec(name = "url", type = ParamType.STRING, description = "download 的完整下载 URL（GitHub 官方域名）"),
            ParamSpec(name = "to", type = ParamType.STRING, description = "download 保存的文件名（存到沙盒 outputs）")
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val action = (params["action"] as? String)?.trim()?.lowercase().orEmpty()
        val owner = (params["owner"] as? String)?.trim().orEmpty()
        val repo = (params["repo"] as? String)?.trim().orEmpty()
        val sessionId = (params["session_id"] as? String)?.trim()?.ifBlank { "default" } ?: "default"
        val message = (params["message"] as? String)?.trim()?.ifBlank { "Update via AIBox" } ?: "Update via AIBox"

        if (!SAFE.matches(owner) || !SAFE.matches(repo)) {
            return@withContext fail("owner/repo 含非法字符", startMs)
        }

        val opts = runCatching { toolSettingsRepository.getOptions(id) }.getOrDefault(emptyMap())
        val token = opts["token"].orEmpty()

        val outcome = when (action) {
            "checkout" -> {
                val ref = (params["ref"] as? String)?.trim()?.ifBlank { "HEAD" } ?: "HEAD"
                val r = workspace.checkout(sessionId, owner, repo, ref, transport, token,
                    progress = context.progressCallback)
                when (r) {
                    is Outcome.Success -> Outcome.Success(ToolResult(true,
                        "已 checkout $owner/$repo 到工作区：${r.value.files} 个文件（跳过 ${r.value.skipped}）。\n路径：${r.value.rootPath}\n分支：${r.value.branch}\n\n用 shell 的 status/ls/cat 查看，用 write 改文件，用 commit 提交。"))
                    is Outcome.Failure -> Outcome.Failure(r.reason)
                }
            }
            "commit" -> commitWorkspace(sessionId, owner, repo, message, token)
            "edit" -> {
                val path = (params["path"] as? String)?.trim().orEmpty()
                val content = (params["content"] as? String).orEmpty()
                if (path.isEmpty()) Outcome.Failure("edit 需要 path") else editRemote(owner, repo, path, content, message, token)
            }
            "download" -> {
                val url = (params["url"] as? String)?.trim().orEmpty()
                val to = (params["to"] as? String)?.trim()?.ifBlank { url.substringAfterLast('/', "download.bin") }
                    ?: "download.bin"
                if (url.isEmpty()) Outcome.Failure("download 需要 url") else downloadToSandbox(url, to, sessionId, token)
            }
            else -> Outcome.Failure("未知 action：$action（可用 checkout/commit/edit/download）")
        }

        when (outcome) {
            is Outcome.Failure -> fail(outcome.reason, startMs)
            is Outcome.Success -> Outcome.Success(outcome.value.copy(executionTimeMs = elapsed(startMs)))
        }
    }

    /** 把工作区 modified/added 文件逐个用 contents API 提交。deleted 需 delete API，留 P2。 */
    private suspend fun commitWorkspace(
        sessionId: String, owner: String, repo: String, message: String, token: String
    ): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val st = when (val r = workspace.status(sessionId, owner, repo)) {
            is Outcome.Failure -> return@withContext Outcome.Failure(r.reason)
            is Outcome.Success -> r.value
        }
        if (st.isClean()) {
            return@withContext Outcome.Success(ToolResult(true, "工作区干净，无变更需要提交。"))
        }
        val targets = (st.modified + st.added).filter { it != ".aibox-index.json" }
        if (targets.isEmpty()) {
            return@withContext Outcome.Success(ToolResult(true,
                "仅检测到删除（${st.deleted.size} 个），P1 暂不支持删除提交：\n${st.deleted.joinToString("\n")}"))
        }

        val sb = StringBuilder("提交结果：\n")
        var ok = 0
        var failed = 0
        for (path in targets.take(MAX_COMMIT_FILES)) {
            val read = workspace.readFile(sessionId, owner, repo, path)
            if (read !is Outcome.Success) {
                sb.appendLine("✗ $path：${(read as? Outcome.Failure)?.reason ?: "读取失败"}")
                failed++; continue
            }
            val contentB64 = Base64.encodeToString(read.value.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

            // 先取远端 sha（modified 需要，added 可能 404 → 不传 sha 即创建）
            val getPath = "repos/$owner/$repo/contents/$path"
            val existing = transport.getJson(getPath, emptyMap(), token)
            val sha = if (existing is Outcome.Success) {
                runCatching { JSONObject(existing.value).optString("sha", "") }.getOrDefault("")
            } else ""

            val bodyObj = JSONObject().apply {
                put("message", message)
                put("content", contentB64)
                if (sha.isNotBlank()) put("sha", sha)
            }
            val put = transport.putJson(getPath, bodyObj.toString(), token)
            if (put is Outcome.Success) {
                val newSha: String = runCatching { JSONObject(put.value).optJSONObject("content")?.optString("sha", "") ?: "" }.getOrDefault("")
                if (newSha.isNotBlank()) workspace.updateIndexSha(sessionId, owner, repo, path, newSha)
                sb.appendLine("✓ $path")
                ok++
            } else {
                sb.appendLine("✗ $path：${(put as? Outcome.Failure)?.reason ?: "未知错误"}")
                failed++
            }
        }
        if (targets.size > MAX_COMMIT_FILES) sb.appendLine("…（超过 $MAX_COMMIT_FILES 个文件，本次只提交前 $MAX_COMMIT_FILES 个）")
        sb.appendLine("\n成功 $ok，失败 $failed。")
        Outcome.Success(ToolResult(failed == 0, sb.toString().trim(),
            mapOf("committed" to ok, "failed" to failed)))
    }

    /** 直接改远端单文件。 */
    private suspend fun editRemote(owner: String, repo: String, path: String, content: String, message: String, token: String): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val getPath = "repos/$owner/$repo/contents/$path"
        val existing = transport.getJson(getPath, emptyMap(), token)
        val sha = if (existing is Outcome.Success) {
            runCatching { JSONObject(existing.value).optString("sha", "") }.getOrDefault("")
        } else ""
        val body = JSONObject().apply {
            put("message", message)
            put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            if (sha.isNotBlank()) put("sha", sha)
        }
        return@withContext when (val put = transport.putJson(getPath, body.toString(), token)) {
            is Outcome.Success -> Outcome.Success(ToolResult(true, "已提交 $owner/$repo/$path（$message）"))
            is Outcome.Failure -> Outcome.Failure(put.reason)
        }
    }

    /** 下载文件到会话沙盒 outputs（不进上下文，返回路径引用）。 */
    private suspend fun downloadToSandbox(url: String, name: String, sessionId: String, token: String): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val safeName = name.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        val dest = File(sandbox.outputsDir(sessionId), safeName)
        return@withContext when (val r = transport.downloadToFile(url, dest, token)) {
            is Outcome.Success -> Outcome.Success(ToolResult(true,
                "已下载到沙盒：${r.value.absolutePath}（${r.value.length()} 字节）。可在会话文件入口打开/分享。",
                mapOf("path" to r.value.absolutePath, "size" to r.value.length())))
            is Outcome.Failure -> Outcome.Failure(r.reason)
        }
    }

    private fun fail(reason: String, startMs: Long) =
        Outcome.Success(ToolResult(false, "", error = reason, executionTimeMs = elapsed(startMs)))
    private fun elapsed(startMs: Long) = System.currentTimeMillis() - startMs

    companion object {
        private val SAFE = Regex("^[A-Za-z0-9_.-]+$")
        private const val MAX_COMMIT_FILES = 20
    }
}
