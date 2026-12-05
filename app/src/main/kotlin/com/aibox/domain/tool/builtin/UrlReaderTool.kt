package com.aibox.domain.tool.builtin

import com.aibox.domain.tool.ParamSpec
import com.aibox.domain.tool.ParamType
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolCategory
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolOptionSpec
import com.aibox.domain.tool.ToolOptionType
import com.aibox.domain.tool.ToolParameterSchema
import com.aibox.domain.tool.ToolResult
import com.aibox.domain.tool.ToolSettingsRepository
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * UrlReaderTool（B4 基础工具）。
 *
 * 抓取指定 URL 的网页内容，返回纯文本（HTML 已剥离）。支持指定最大长度 + 是否包含链接列表。
 *
 * - 工具 ID：`url_reader`（默认启用）
 * - 分类：[ToolCategory.BASIC]，自动执行（只读抓取，无副作用）
 *
 * 实现选型：
 * - 用 [Jsoup.connect] 直接抓取 + 解析（Jsoup 内置 HTTP 客户端，避免重复引入 OkHttp；B3 已引入 OkHttp 但 URL 阅读单次无需复杂 header 控制）
 * - 抓取超时 10s（与 [WebSearchTool] 同约束）
 * - 最大返回 5000 字符（任务约束）
 *
 * 设计原则：
 * - 零异常约定：网络 / 解析失败转 [Outcome.Failure]，含原因
 * - IO 走 [Dispatchers.IO]（Jsoup 同步 connect 不阻塞主线程）
 * - 不抓取需要 JS 渲染的 SPA 站点（Jsoup 只解析静态 HTML；若 LLM 想要 SPA 内容应换 WebSearchTool）
 * - 不下载图片 / 视频 / 二进制本体（仅 text/html + application/xhtml+xml）；但可抓页面图片 **URL**（见下）
 *
 * 输出：
 * - [ToolResult.output]：多行文本，含 标题 + URL + 正文（按 max_length 截断）+ 相关链接 + 页面图片 URL（可选）
 * - [ToolResult.structuredData]：Map<String, Any>，含 `title` / `url` / `text` / `links` / `images`
 *   （`images` 为 [List]<[SearchResultItem]>，url=图片直链，供配图引用）
 *
 * 失败场景：
 * - url 为空 → [Outcome.Failure] ("Missing url")
 * - url 不是合法 http(s) → [Outcome.Failure]（MalformedURLException / IllegalArgumentException）
 * - 网络错误 / HTTP 4xx/5xx → [Outcome.Failure]（IOException / HttpStatusException）
 *
 * 关于链接列表的说明：
 * - `include_links=true` 时抓取 `<a href>` 前 10 个，给 LLM 提供进一步探索的线索
 * - 链接文本可能为空（如 `<a href="..."><img></a>`），保留但不输出空 text
 */
class UrlReaderTool(
    private val toolSettingsRepository: ToolSettingsRepository? = null,
    private val imageStore: ImageStore? = null
) : Tool {
    override val id: String = "url_reader"
    override val displayName: String = "URL 阅读器"
    override val description: String =
        "抓取指定 URL 的网页内容,返回纯文本(去除 HTML)。支持指定最大长度。"
    override val category: ToolCategory = ToolCategory.BASIC
    override val icon: String = "🌐"

    override val options: List<ToolOptionSpec> = listOf(
        ToolOptionSpec(
            key = "max_length",
            title = "默认最大长度",
            description = "模型未指定 max_length 时使用。越长注入越多，越费上下文",
            type = ToolOptionType.INTEGER,
            defaultValue = "5000",
            min = 1000,
            max = 10000
        ),
        ToolOptionSpec(
            key = "include_links",
            title = "附带页面链接",
            description = "是否把页面前 10 个链接附在结果里，便于模型继续探索",
            type = ToolOptionType.BOOLEAN,
            defaultValue = "true"
        ),
        ToolOptionSpec(
            key = "include_images",
            title = "附带页面图片",
            description = "是否抓取页面 og:image / 正文图片 URL（3-5 张），供配图引用。不下载图片本体",
            type = ToolOptionType.BOOLEAN,
            defaultValue = "true"
        )
    )

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = listOf(
            ParamSpec(
                name = "url",
                type = ParamType.STRING,
                description = "要读取的 URL（http/https）"
            )
        ),
        optional = listOf(
            ParamSpec(
                name = "max_length",
                type = ParamType.INTEGER,
                description = "返回文本最大长度,默认 5000",
                default = 5000
            ),
            ParamSpec(
                name = "include_links",
                type = ParamType.BOOLEAN,
                description = "是否包含链接列表,默认 true",
                default = true
            ),
            ParamSpec(
                name = "include_images",
                type = ParamType.BOOLEAN,
                description = "是否附带页面图片 URL（3-5 张）,默认 true",
                default = true
            )
        )
    )

    override suspend fun execute(
        params: Map<String, Any>,
        context: ToolContext
    ): Outcome<ToolResult> {
        val url = (params["url"] as? String)?.takeIf { it.isNotBlank() }
            ?: return Outcome.Failure("Missing url")

        // 用户选项：模型未显式指定时作为默认值
        val opts = runCatching { toolSettingsRepository?.getOptions(id) }.getOrNull().orEmpty()
        val optionMax = opts["max_length"]?.toIntOrNull()?.coerceIn(1000, 10000) ?: 5000
        val optionLinks = opts["include_links"]?.toBooleanStrictOrNull() ?: true
        val optionImages = opts["include_images"]?.toBooleanStrictOrNull() ?: true

        val maxLength = (params["max_length"] as? Number)?.toInt()?.coerceAtLeast(1) ?: optionMax
        val includeLinks = (params["include_links"] as? Boolean) ?: optionLinks
        val includeImages = (params["include_images"] as? Boolean) ?: optionImages

        return try {
            LogSystem.info(TAG, "UrlReader: url=$url, max=$maxLength, includeLinks=$includeLinks, includeImages=$includeImages")

            val doc = withContext(Dispatchers.IO) {
                Jsoup.connect(url)
                    .userAgent(BROWSER_UA)
                    .timeout(TIMEOUT_MS)
                    .maxBodySize(MAX_BODY_BYTES)
                    .followRedirects(true)
                    .ignoreContentType(false)   // 拒绝 image / video / 二进制
                    .get()
            }

            val title = doc.title().trim()
            val text = doc.body()?.text()?.take(maxLength) ?: ""
            val links = if (includeLinks) {
                extractLinks(doc, MAX_LINKS)
            } else {
                emptyList()
            }
            val images = if (includeImages) {
                extractImages(doc, MAX_IMAGES)
            } else {
                emptyList()
            }
            // 落盘：抓到的页面图下载到本地，供 UI 缩略图与 vision 注入
            val localImages = imageStore?.saveAll(images.map { it.url }, MAX_IMAGES).orEmpty()

            val output = buildString {
                appendLine("标题: $title")
                appendLine("URL: $url")
                appendLine()
                if (text.isEmpty()) {
                    appendLine("(无正文内容，可能是 SPA 或非 HTML 资源)")
                } else {
                    appendLine(text)
                }
                if (includeLinks && links.isNotEmpty()) {
                    appendLine()
                    appendLine("相关链接:")
                    links.forEach { (linkUrl, linkText) ->
                        if (linkText.isBlank()) {
                            appendLine("- $linkUrl")
                        } else {
                            appendLine("- $linkText: $linkUrl")
                        }
                    }
                }
                if (includeImages && images.isNotEmpty()) {
                    appendLine()
                    appendLine("页面图片（${images.size} 张，供配图引用）:")
                    images.forEach { img ->
                        appendLine("- ${img.title}: ${img.url}")
                        appendLine("  Markdown: ![](${img.url})")
                    }
                }
            }

            LogSystem.info(TAG, "UrlReader done: title='$title', textLen=${text.length}, links=${links.size}, images=${images.size}, saved=${localImages.size}")

            Outcome.Success(
                ToolResult(
                    success = true,
                    output = output,
                    structuredData = mapOf<String, Any>(
                        "title" to title,
                        "url" to url,
                        "text" to text,
                        "links" to links,
                        "images" to images
                    ),
                    executionTimeMs = 0,
                    images = localImages
                )
            )
        } catch (e: Throwable) {
            LogSystem.error(TAG, "UrlReader error: ${e.message}", e)
            Outcome.Failure("UrlReaderTool error: ${e.message}", e)
        }
    }

    /**
     * 抓取页面图片 URL（og:image / twitter:image / 正文 <img>），最多 [max] 张。
     *
     * - 用 jsoup 的 `abs:src` / `abs:content` 把相对路径绝对化
     * - 过滤 data:/blob:/javascript: 等非 http URL（不下载本体，只取链接）
     * - 按 URL 去重；alt / og:title 作为展示标题
     * - 返回 [SearchResultItem]，url=图片直链、snippet=来源页，便于 UI 与模型引用
     */
    private fun extractImages(doc: Document, max: Int): List<SearchResultItem> {
        val result = mutableListOf<SearchResultItem>()
        val seen = HashSet<String>()

        fun add(url: String, title: String) {
            if (result.size >= max) return
            val u = url.trim()
            if (u.isBlank() || !(u.startsWith("http://") || u.startsWith("https://"))) return
            if (!seen.add(u)) return
            result += SearchResultItem(
                title = title.trim().ifBlank { "图片 ${result.size + 1}" },
                url = u,
                snippet = doc.title().trim().ifBlank { "页面图片" }
            )
        }

        // 社交分享图优先（通常是页面主图）
        doc.select("meta[property=og:image], meta[name=twitter:image]").forEach { meta ->
            add(meta.attr("abs:content"), meta.attr("content").ifBlank { doc.title() })
        }
        // 正文图片：过滤明显的追踪像素 / 图标（宽或高 ≤ 2 的跳过）
        doc.select("img[src]").forEach { img ->
            val w = img.attr("width").toIntOrNull()
            val h = img.attr("height").toIntOrNull()
            if ((w != null && w <= 2) || (h != null && h <= 2)) return@forEach
            add(img.attr("abs:src"), img.attr("alt"))
        }
        return result
    }

    /** 提取前 [max] 个绝对路径链接（过滤页内锚 # 和 javascript:）。 */
    private fun extractLinks(doc: Document, max: Int): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        doc.select("a[href]").forEach { el ->
            if (result.size >= max) return@forEach
            val href = el.attr("abs:href")
            if (href.isBlank()) return@forEach
            if (href.startsWith("#")) return@forEach
            if (href.startsWith("javascript:")) return@forEach
            if (href.startsWith("mailto:")) return@forEach
            val text = el.text().trim()
            result.add(href to text)
        }
        return result
    }

    companion object {
        private const val TAG = "aibox.tool.url_reader"
        private const val TIMEOUT_MS = 10_000
        private const val MAX_BODY_BYTES = 5 * 1024 * 1024   // 5MB HTTP body 上限，避免抓大文件
        private const val MAX_LINKS = 10
        private const val MAX_IMAGES = 5   // 抓图 3~5 张，用户拍板不限制来源
        private const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36"
    }
}
