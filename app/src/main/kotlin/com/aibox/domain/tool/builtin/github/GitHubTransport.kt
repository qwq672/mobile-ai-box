package com.aibox.domain.tool.builtin.github

import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * GitHub 数据通道（P1：只读 + 受控写 + 下载）。
 *
 * 设计要点（对齐 `AIBox_迷你工作区计划_2026-12-10.md` §14.3）：
 * - **抽象一层 transport**：现在 [GitHubRestTransport]（OkHttp + PAT），
 *   将来切 MCP 适配层 / Codespaces 云端工作区时只换实现，工具层不动。
 * - **Token 安全**：每次作为参数传入（无共享可变状态、线程安全），只发往官方域名，
 *   不拼进 URL、不写日志、不回显到输出。
 * - **错误归一**：401/403/404/422/429 都转人类可读 reason。
 * - **节流**：进程内 800ms，防 secondary rate limit。
 */
interface GitHubTransport {
    suspend fun getJson(path: String, query: Map<String, String> = emptyMap(), token: String): Outcome<String>

    /** contents API：创建/更新文件。body 为完整 JSON 字符串（含 message/content/sha/branch）。 */
    suspend fun putJson(path: String, body: String, token: String): Outcome<String>

    /** 下载二进制到 [dest]（artifact / release asset / raw 文件），返回目标文件。 */
    suspend fun downloadToFile(url: String, dest: File, token: String): Outcome<File>
}

class GitHubRestTransport : GitHubTransport {

    override suspend fun getJson(
        path: String,
        query: Map<String, String>,
        token: String
    ): Outcome<String> = withContext(Dispatchers.IO) {
        val t = token.takeIf { it.isNotBlank() }
            ?: return@withContext Outcome.Failure(NO_TOKEN)

        throttle()
        val url = buildString {
            append(BASE_URL); append('/'); append(path.trimStart('/'))
            if (query.isNotEmpty()) {
                append('?'); append(query.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" })
            }
        }
        val request = authed(url, t).get().build()
        executeString(request)
    }

    override suspend fun putJson(path: String, body: String, token: String): Outcome<String> = withContext(Dispatchers.IO) {
        val t = token.takeIf { it.isNotBlank() }
            ?: return@withContext Outcome.Failure(NO_TOKEN)

        throttle()
        val url = BASE_URL + "/" + path.trimStart('/')
        val media = JSON_MEDIA.toMediaType()
        val request = authed(url, t)
            .put(body.toRequestBody(media))
            .build()
        executeString(request)
    }

    override suspend fun downloadToFile(url: String, dest: File, token: String): Outcome<File> = withContext(Dispatchers.IO) {
        val t = token.takeIf { it.isNotBlank() }
            ?: return@withContext Outcome.Failure(NO_TOKEN)

        if (!url.startsWith(BASE_URL) && !url.startsWith("https://objects.githubusercontent.com")) {
            return@withContext Outcome.Failure("下载 URL 不在 GitHub 官方域名内，已拒绝")
        }
        throttle()
        val request = authed(url, t).build()
        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext Outcome.Failure(friendlyError(resp.code))
                val body = resp.body ?: return@withContext Outcome.Failure("下载响应为空")
                dest.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        var n: Int
                        while (input.read(buf).also { n = it } != -1) {
                            total += n
                            if (total > MAX_DOWNLOAD_BYTES) {
                                return@withContext Outcome.Failure("文件超过 ${MAX_DOWNLOAD_BYTES / 1024 / 1024}MB，已拒绝下载")
                            }
                            out.write(buf, 0, n)
                        }
                    }
                }
                Outcome.Success(dest)
            }
        } catch (e: Throwable) {
            Outcome.Failure("下载失败：${e.message ?: e::class.java.simpleName}", e)
        }
    }

    private fun authed(url: String, token: String): Request.Builder = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer $token")
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", USER_AGENT)

    private fun executeString(request: Request): Outcome<String> = try {
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                Outcome.Failure(friendlyError(resp.code))
            } else {
                val text = resp.body?.string().orEmpty()
                if (text.isEmpty()) Outcome.Failure("GitHub 返回空响应") else Outcome.Success(text)
            }
        }
    } catch (e: Throwable) {
        Outcome.Failure("GitHub 请求失败：${e.message ?: e::class.java.simpleName}（检查网络后重试）", e)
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
        409 -> "冲突（409）：文件已被他人修改，需先获取最新 sha 再提交"
        422 -> "请求参数无效（422），检查 owner/repo/branch/sha 是否正确"
        429 -> "GitHub API 配额耗尽（429），稍后重试"
        else -> "GitHub 请求失败：HTTP $code"
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        private const val BASE_URL = "https://api.github.com"
        private const val USER_AGENT = "AIBox-Android/1.0 (github-workspace)"
        private const val JSON_MEDIA = "application/vnd.github+json"
        private const val MIN_INTERVAL_MS = 800L
        private const val MAX_DOWNLOAD_BYTES = 50L * 1024 * 1024
        private const val NO_TOKEN = "GitHub token 未配置。请在 设置 → 工具 → GitHub 仓库 中填入 Personal Access Token。"
        private var lastRequestAt = 0L
        private val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
