package com.aibox.domain.tool.builtin.github

import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * GitHub 数据通道（P0 只读）。
 *
 * 设计要点（对齐 `AIBox_迷你工作区计划_2026-12-10.md` §14.3）：
 * - **抽象一层 transport**：现在用 [GitHubRestTransport]（OkHttp + PAT），
 *   将来切 MCP 适配层 / Codespaces 云端工作区时只需替换实现，工具层不动。
 * - **只做只读 GET**：P0 不提供写端点；commit / PR / push 走后续确认流程。
 * - **Token 安全**：由调用方每次作为参数传入（无共享可变状态，天然线程安全），
 *   只发往官方域名，不拼进 URL、不写日志、不回显到输出。
 * - **错误归一**：401/403（鉴权）→ 404（不存在/无权）→ 422 → 429（配额）→ 网络，
 *   都转成人类可读 reason，交给 ToolResult.error。
 */
interface GitHubTransport {
    /**
     * 只读 GET，path 形如 "repos/owner/repo/contents/path"，返回原始 JSON 文本。
     * @param token 每次执行从工具 options 现取，不缓存
     */
    suspend fun getJson(path: String, query: Map<String, String> = emptyMap(), token: String): Outcome<String>
}

/**
 * 基于 GitHub REST API v3 的只读实现。
 *
 * - Base URL 固定为 api.github.com（token 只发往官方域名，防泄漏到自定义 host）。
 * - 进程内做轻量节流（默认 800ms），避免连续调用触发 secondary rate limit。
 * - 不打印响应体全文（仓库内容是不可信输入，且可能很大）。
 */
class GitHubRestTransport : GitHubTransport {

    override suspend fun getJson(
        path: String,
        query: Map<String, String>,
        token: String
    ): Outcome<String> = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            return@withContext Outcome.Failure(
                "GitHub token 未配置。请在 设置 → 工具 → GitHub 仓库 中填入 Personal Access Token（只读操作只需 Contents(读)/Issues(读)/Actions(读) 权限）。"
            )
        }

        throttle()

        val url = buildString {
            append(BASE_URL)
            append('/')
            append(path.trimStart('/'))
            if (query.isNotEmpty()) {
                append('?')
                append(query.entries.joinToString("&") { (k, v) ->
                    "${enc(k)}=${enc(v)}"
                })
            }
        }

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", USER_AGENT)
            .build()

        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Outcome.Failure(friendlyError(resp.code))
                }
                val text = resp.body?.string().orEmpty()
                if (text.isEmpty()) {
                    return@withContext Outcome.Failure("GitHub 返回空响应（${resp.code}）")
                }
                Outcome.Success(text)
            }
        } catch (e: Throwable) {
            Outcome.Failure("GitHub 请求失败：${e.message ?: e::class.java.simpleName}（检查网络后重试）", e)
        }
    }

    private fun throttle() {
        val now = System.currentTimeMillis()
        val wait = MIN_INTERVAL_MS - (now - lastRequestAt)
        if (wait > 0) Thread.sleep(wait)
        lastRequestAt = System.currentTimeMillis()
    }

    private fun friendlyError(code: Int): String = when (code) {
        401 -> "GitHub token 无效或已过期（401），请重新配置"
        403 -> "GitHub 拒绝访问（403）：token 权限不足或触发 secondary rate limit，稍后重试"
        404 -> "仓库/文件不存在，或 token 无权访问（404）"
        422 -> "请求参数无效（422），检查 owner/repo/branch 是否正确"
        429 -> "GitHub API 配额耗尽（429），稍后重试"
        else -> "GitHub 请求失败：HTTP $code"
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        private const val BASE_URL = "https://api.github.com"
        private const val USER_AGENT = "AIBox-Android/1.0 (github-readonly-tool)"
        private const val MIN_INTERVAL_MS = 800L
        private var lastRequestAt = 0L
        private val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}
