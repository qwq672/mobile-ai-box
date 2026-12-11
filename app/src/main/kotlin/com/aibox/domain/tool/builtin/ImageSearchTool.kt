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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * ImageSearchTool（免 API 图源）。
 *
 * 按关键词检索图片，**无需用户填任何 key**，开箱即用。源顺序（首个拿到结果的即用）：
 * - Bing 图片（国内可达，首位）
 * - Wikimedia Commons（科普实体图，多为 CC，带署名）
 * - Openverse（CC 聚合搜索）
 * - LoremFlickr（关键词随机图，最终兜底）
 *
 * 搜到的图片经 [ImageStore] 落盘，返回本地路径供 UI 缩略图与 vision 注入。
 *
 * 多源**顺序降级**（不是并发竞速，避免浪费请求）：首个拿到结果的源即用，
 * 全失败返回带提示的空结果，不抛异常、不裂图。国内可达性不确定 → 不绑定单一源。
 *
 * - 工具 ID：`image_search`（默认启用）
 * - 分类：[ToolCategory.BASIC]，自动执行（只读检索，无副作用）
 *
 * 输出：
 * - [ToolResult.output]：图片 markdown（`![](url)`）+ 标题 + 来源，供 LLM 引用写进正文
 * - [ToolResult.structuredData]：[List]<[SearchResultItem]>，UI 直接渲染可点卡片
 *   （url=图片直链，title=标题，snippet=来源/许可）
 */
class ImageSearchTool(
    private val toolSettingsRepository: ToolSettingsRepository? = null,
    private val imageStore: ImageStore? = null
) : Tool {
    override val id: String = "image_search"
    override val displayName: String = "图片搜索"
    override val description: String =
        "搜索公开/免版权图片，返回图片直链和来源，无需 API key。当回答需要配图、示意图或实体照片时调用。"
    override val category: ToolCategory = ToolCategory.BASIC
    override val icon: String = "🖼"

    override val options: List<ToolOptionSpec> = listOf(
        ToolOptionSpec(
            key = "max_results",
            title = "默认图片数",
            description = "每次搜索返回的图片数量（3-5）",
            type = ToolOptionType.INTEGER,
            defaultValue = "4",
            min = 3,
            max = 5
        )
    )

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = listOf(
            ParamSpec(
                name = "query",
                type = ParamType.STRING,
                description = "图片搜索关键词"
            )
        ),
        optional = listOf(
            ParamSpec(
                name = "max_results",
                type = ParamType.INTEGER,
                description = "返回图片数量，3-5，默认 4",
                default = 4
            )
        )
    )

    override suspend fun execute(
        params: Map<String, Any>,
        context: ToolContext
    ): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val rawQuery = (params["query"] as? String)?.takeIf { it.isNotBlank() }
            ?: return@withContext Outcome.Failure("Missing query")

        val opts = runCatching { toolSettingsRepository?.getOptions(id) }.getOrNull().orEmpty()
        val optionMax = opts["max_results"]?.toIntOrNull()?.coerceIn(3, 5) ?: 4
        val maxResults = (params["max_results"] as? Number)?.toInt()?.coerceIn(3, 5) ?: optionMax

        // 查询归一化：模型常把整句问句当 query 传给图源（实测「github怎么用issue」
        // 在 Bing 图片 0 结果，压成「github issue」后有 24 张）。图源要的是关键词不是问句。
        val query = normalizeQuery(rawQuery)
        LogSystem.info(TAG, "ImageSearch: raw=$rawQuery, normalized=$query, max=$maxResults")

        var usedSource = ""
        var results: List<SearchResultItem> = emptyList()
        for (source in SOURCES) {
            val fetched = runCatching { source.fetch(query, maxResults) }.getOrElse { emptyList() }
            // 相关性过滤：去掉标题/来源与查询词完全不沾边的结果（实测英文 query
            // 曾返回「姚晨武林外传」的知乎图）。保留至少一个词命中或 CC 权威源。
            val filtered = fetched.filter { relevant(it, query) || source.isTrusted }
            if (filtered.isNotEmpty()) {
                results = filtered.take(maxResults)
                usedSource = source.name
                break
            }
        }

        if (results.isEmpty()) {
            LogSystem.warn(TAG, "ImageSearch: all sources failed for query=$query")
            return@withContext Outcome.Success(
                ToolResult(
                    success = false,
                    output = "图片搜索未找到结果（所有免 API 图源均不可用）。请改用文字描述，或跳过配图。",
                    structuredData = emptyList<SearchResultItem>()
                )
            )
        }

        // 落盘：把搜到的图片 URL 下载到本地，UI 与 vision 用本地路径，绕开二次网络加载失败
        val localPaths = imageStore?.saveAll(results.map { it.url }, maxResults).orEmpty()

        // 随机图兜底（LoremFlickr）是"关键词随机图"，结果并不真的贴合语境——
        // 只在 UI 卡片里展示给用户参考，绝不写进 Markdown 正文让模型引用，否则"结果对"崩盘。
        val isFallback = usedSource.contains("LoremFlickr")
        val output = buildString {
            appendLine("图片搜索「$query」（来源: $usedSource，共 ${results.size} 张）：")
            results.forEachIndexed { i, img ->
                appendLine("${i + 1}. ${img.title}")
                appendLine("   图片URL: ${img.url}")
                if (img.snippet.isNotBlank()) appendLine("   来源: ${img.snippet}")
                if (!isFallback) appendLine("   Markdown: ![${img.title}](${img.url})")
            }
            if (isFallback) {
                appendLine("提示：本次仅命中关键词随机图（不是精确配图），结果-card 可供用户参考，但不要在正文里把它当作该主题的准确配图引用。")
            } else {
                appendLine("提示：如适合，可在回答中用上面的 Markdown 图片链接把图片放进正文；图片也可在结果卡片里直接查看。")
            }
        }

        LogSystem.info(TAG, "ImageSearch done: source=$usedSource, count=${results.size}, saved=${localPaths.size}")

        Outcome.Success(
            ToolResult(
                success = true,
                output = output,
                structuredData = results,
                images = localPaths,
                imageCredits = results.take(localPaths.size).map { it.snippet }
            )
        )
    }

    /** 一个免 key 图源。顺序降级，首个非空结果即用。 */
    private interface ImageSource {
        val name: String
        fun fetch(query: String, max: Int): List<SearchResultItem>
        /** 权威/CC 图源：自带图注与许可，结果本身就可信，可跳过相关性过滤。 */
        val isTrusted: Boolean get() = false
    }

    /**
     * 查询归一化：把自然语言问句压成适合图片搜索的关键词短语。
     * 只做保守处理，不猜语义——去掉疑问词/语气词、按空白切词，保留 2~6 个核心词。
     */
    private fun normalizeQuery(raw: String): String {
        var q = raw.trim()
        // "X怎么用Y" / "X如何使用Y" → "X Y"（实测 github怎么用issue → github issue）
        q = q.replace(Regex("([\\w\\u4e00-\\u9fa5]+)(怎么用|怎么使用|如何使用|怎样用|的使用)"), "$1 ")
        q = q.replace(Regex("(怎么用|怎么使用|如何使用|怎样用)([\\w\\u4e00-\\u9fa5]+)"), " $2")
        val stopWords = listOf(
            "怎么", "如何", "什么是", "是什么", "为什么", "帮我", "请问", "教程", "怎样", "求解", "呢", "吗", "的"
        )
        stopWords.forEach { q = q.replace(it, " ") }
        // 英文疑问短语
        q = q.replace(Regex("(?i)\\b(how to|what is|how do i|tutorial|example of)\\b"), " ")
        val tokens = q.split(Regex("[\\s,，。？?！!、:：]+")).filter { it.length >= 2 }
        return (tokens.ifEmpty { listOf(raw.trim()) }).take(6).joinToString(" ").ifBlank { raw.trim() }
    }

    /** 轻量相关性：查询词命中标题/来源任一即保留；纯兜底源（随机图）永不命中。 */
    private fun relevant(item: SearchResultItem, query: String): Boolean {
        if (item.snippet.contains("LoremFlickr")) return false
        val hay = (item.title + " " + item.snippet).lowercase()
        val terms = query.split(" ").filter { it.length >= 2 }
        if (terms.isEmpty()) return true
        return terms.any { hay.contains(it.lowercase()) }
    }

    /**
     * Bing 图片（国内可达、免 key，首位源）。
     *
     * 图片搜索页 HTML 里每张图以 JSON 片段出现，`"murl":"原始图直链"` 即原图地址。
     * 用正则提取并去重；解析失败返回空让下一源接手。
     */
    private object BingImageSource : ImageSource {
        override val name = "Bing 图片"
        override fun fetch(query: String, max: Int): List<SearchResultItem> {
            val url = "https://www.bing.com/images/search?q=${URLEncoder.encode(query, "UTF-8")}" +
                "&form=HDRSC2&first=1"
            val doc = org.jsoup.Jsoup.parse(fetchText(url))
            // Bing 每张图是一个 <a class="iusc" m="{...json...}">；jsoup 会把 &quot; 解码成引号
            val out = mutableListOf<SearchResultItem>()
            val seen = HashSet<String>()
            doc.select("a.iusc[m]").forEach { a ->
                if (out.size >= max) return@forEach
                val meta = runCatching { JSONObject(a.attr("m")) }.getOrNull() ?: return@forEach
                val imageUrl = meta.optString("murl").ifBlank { meta.optString("turl") }
                if (!imageUrl.startsWith("http")) return@forEach
                if (!seen.add(imageUrl)) return@forEach
                val title = meta.optString("t").ifBlank { query }
                out += SearchResultItem(title = title, url = imageUrl, snippet = "Bing 图片 · $query")
            }
            return out
        }
    }

    private object WikimediaSource : ImageSource {
        override val name = "Wikimedia Commons"
        override val isTrusted = true
        override fun fetch(query: String, max: Int): List<SearchResultItem> {
            val url = "https://commons.wikimedia.org/w/api.php?action=query" +
                "&generator=search&gsrsearch=${URLEncoder.encode(query, "UTF-8")}" +
                "&gsrnamespace=6&gsrlimit=$max&prop=imageinfo&iiprop=url%7Cextmetadata" +
                "&iiurlwidth=800&format=json"
            val json = JSONObject(fetchText(url))
            val pages = json.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
            val out = mutableListOf<SearchResultItem>()
            val keys = pages.keys()
            while (keys.hasNext() && out.size < max) {
                val page = pages.getJSONObject(keys.next())
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val imageUrl = info.optString("thumburl").ifBlank { info.optString("url") }
                if (imageUrl.isBlank() || !imageUrl.startsWith("http")) continue
                val title = page.optString("title").removePrefix("File:").ifBlank { query }
                val meta = info.optJSONObject("extmetadata")
                val license = meta?.optJSONObject("LicenseShortName")?.optString("value").orEmpty()
                out += SearchResultItem(
                    title = title,
                    url = imageUrl,
                    snippet = listOf("Wikimedia Commons", license).filter { it.isNotBlank() }.joinToString(" · ")
                )
            }
            return out
        }
    }

    private object OpenverseSource : ImageSource {
        override val name = "Openverse"
        override val isTrusted = true
        override fun fetch(query: String, max: Int): List<SearchResultItem> {
            val url = "https://api.openverse.org/v1/images/?q=${URLEncoder.encode(query, "UTF-8")}" +
                "&page_size=$max&license_type=commercial,modification"
            val json = JSONObject(fetchText(url))
            val arr: JSONArray = json.optJSONArray("results") ?: return emptyList()
            val out = mutableListOf<SearchResultItem>()
            for (i in 0 until arr.length()) {
                if (out.size >= max) break
                val item = arr.optJSONObject(i) ?: continue
                val imageUrl = item.optString("url").ifBlank { item.optString("thumbnail") }
                if (imageUrl.isBlank() || !imageUrl.startsWith("http")) continue
                val title = item.optString("title").ifBlank { query }
                val license = item.optString("license").ifBlank { "CC" }
                out += SearchResultItem(title = title, url = imageUrl, snippet = "Openverse · $license")
            }
            return out
        }
    }

    private object LoremFlickrSource : ImageSource {
        override val name = "LoremFlickr"
        override fun fetch(query: String, max: Int): List<SearchResultItem> {
            // 单关键词随机图，作为最终兜底；lock 参数让同一会话内多次请求尽量一致、避免刷屏
            val tag = query.split(Regex("\\s+")).firstOrNull().orEmpty()
                .ifBlank { "nature" }
            val encoded = URLEncoder.encode(tag, "UTF-8")
            return (1..max).map { i ->
                SearchResultItem(
                    title = "$query (${i})",
                    url = "https://loremflickr.com/800/600/$encoded?lock=$i",
                    snippet = "LoremFlickr · 关键词兜底"
                )
            }
        }
    }

    companion object {
        private const val TAG = "aibox.tool.image_search"
        private val SOURCES: List<ImageSource> = listOf(
            BingImageSource, WikimediaSource, OpenverseSource, LoremFlickrSource
        )
        private const val TIMEOUT_MS = 10_000
        private const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36"

        private val client = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .build()

        /** 同步 GET 文本，失败抛异常由调用方 runCatching 兜底。 */
        private fun fetchText(url: String): String {
            val request = Request.Builder().url(url).header("User-Agent", BROWSER_UA).build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                return resp.body?.string().orEmpty()
            }
        }
    }
}
