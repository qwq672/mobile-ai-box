package com.aibox.domain.roleplay

import com.aibox.domain.tool.builtin.ChubCardParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Chub.ai 等在线角色卡来源客户端（兼容 Chub 官方 API、卡片 PNG 直链与纯 JSON URL）。
 *
 * 端点已用真实网络请求核实：
 * - 搜索：GET {apiBase}/search?search=<q>&first=<n>&page=<p>&sort=last_activity_at&nsfw=false
 *   请求头 `User-Agent: SillyTavern`，返回 `data.nodes`（每项含 fullPath / name / tagline / max_res_url / avatar_url / topics）。
 * - 元数据：GET {apiBase}/api/characters/{author}/{slug}?full=true → `node.definition` 与 `node.max_res_url`。
 * - 卡片 PNG：`max_res_url`（形如 https://avatars.charhub.io/avatars/{author}/{slug}/chara_card_v2.png）内嵌 chara JSON 并自带立绘。
 */
class ChubOnlineClient(
    private val defaultApiBaseProvider: () -> String = { "https://api.chub.ai" }
) {
    data class OnlineCardSummary(
        val fullPath: String,
        val name: String,
        val tagline: String,
        val tags: List<String>,
        val avatarUrl: String,
        val maxResPngUrl: String,
        val tokens: Int,
        val stars: Int
    ) {
        val author: String get() = fullPath.substringBefore('/', "")
    }

    data class DownloadedCard(
        val card: ChubCardParser.ParsedCard,
        val pngBytes: ByteArray?,
        val sourceLabel: String
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private fun baseUrl(overrideBase: String = ""): String {
        val raw = overrideBase.trim().ifBlank { defaultApiBaseProvider() }.trim().trimEnd('/')
        return raw.ifBlank { "https://api.chub.ai" }
    }

    private fun getBytes(url: String, timeoutSec: Int = 45): Pair<Int, ByteArray> {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "SillyTavern")
            .header("Accept", "application/json, image/png, */*")
            .build()
        client.newBuilder()
            .readTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
            .build().newCall(req).execute().use { resp ->
                return resp.code to (resp.body?.bytes() ?: ByteArray(0))
            }
    }

    private fun looksHtml(bytes: ByteArray): Boolean {
        val head = String(bytes.copyOfRange(0, minOf(bytes.size, 200)), Charsets.UTF_8).trimStart().lowercase()
        return head.startsWith("<!doctype") || head.startsWith("<html")
    }

    suspend fun search(
        query: String,
        page: Int = 1,
        first: Int = 20,
        apiBase: String = ""
    ): Result<List<OnlineCardSummary>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "${baseUrl(apiBase)}/search?search=$q&first=$first&page=$page&sort=last_activity_at&nsfw=false"
            val (code, body) = getBytes(url, 30)
            val text = String(body, Charsets.UTF_8)
            if (code !in 200..299 || looksHtml(body)) {
                throw IllegalStateException("Chub 返回 HTTP $code（可能被地区限制/风控拦截）。可在下方配置反代 API 地址，或改用链接/本地文件导入。")
            }
            val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: throw IllegalStateException("Chub 响应不是有效 JSON（HTTP $code）")
            val nodes: JsonArray = ((obj["data"] as? JsonObject)?.get("nodes") as? JsonArray)
                ?: (obj["nodes"] as? JsonArray) ?: JsonArray(emptyList())
            nodes.mapNotNull { el ->
                runCatching {
                    val raw = el as? JsonObject ?: return@mapNotNull null
                    val n = (raw["node"] as? JsonObject) ?: raw
                    fun str(k: String) = runCatching { n[k]?.jsonPrimitive?.content.orEmpty() }.getOrDefault("")
                    val fullPath = str("fullPath").ifBlank { str("full_path") }
                    if (fullPath.isBlank()) return@mapNotNull null
                    val tags = (n["topics"] as? JsonArray)?.mapNotNull { t -> runCatching { t.jsonPrimitive.content }.getOrNull() }?.take(4) ?: emptyList()
                    OnlineCardSummary(
                        fullPath = fullPath,
                        name = str("name").ifBlank { fullPath.substringAfter('/') },
                        tagline = str("tagline").ifBlank { str("description") }.replace('\n', ' ').take(120),
                        tags = tags,
                        avatarUrl = str("avatar_url"),
                        maxResPngUrl = str("max_res_url"),
                        tokens = runCatching { str("nTokens").toInt() }.getOrDefault(0),
                        stars = runCatching { str("starCount").toInt() }.getOrDefault(0)
                    )
                }.getOrNull()
            }
        }
    }

    /** 支持粘贴 chub.ai/characters/作者/slug 页面链接、PNG/JSON 直链、直接粘贴 JSON 文本、或 author/slug。 */
    suspend fun importFromInput(input: String, apiBase: String = ""): Result<DownloadedCard> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = input.trim()
            require(raw.isNotEmpty()) { "请粘贴角色卡链接、PNG/JSON 直链或 JSON 内容" }
            val base = baseUrl(apiBase)

            if (raw.startsWith("{")) {
                val card = ChubCardParser.parseJsonText(raw)
                    ?: throw IllegalStateException("粘贴的 JSON 不是有效的角色卡（缺少 name/description）")
                return@runCatching DownloadedCard(card, null, "粘贴的 JSON 角色卡")
            }

            val chubPage = Regex("""(?:chub\.ai|characterhub\.org)/characters/([^/?#\s]+)/([^/?#\s]+)""", RegexOption.IGNORE_CASE).find(raw)
            val plainPath = if (chubPage == null && Regex("""^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$""").matches(raw)) raw else null
            val fullPath: String? = when {
                chubPage != null -> "${chubPage.groupValues[1]}/${chubPage.groupValues[2]}"
                plainPath != null -> plainPath
                else -> null
            }

            if (fullPath != null) {
                return@runCatching importChubFullPath(fullPath, base).getOrThrow()
            }

            require(raw.startsWith("http://") || raw.startsWith("https://")) {
                "无法识别的输入：请输入 chub.ai/characters/... 链接、http(s) 图片/JSON 直链，或角色卡 JSON"
            }
            val (code, bytes) = getBytes(raw)
            if (code !in 200..299) throw IllegalStateException("下载失败：HTTP $code（链接 $raw）")
            if (bytes.size >= 8 && bytes[0] == 0x89.toByte()) {
                val card = ChubCardParser.parseBytes(bytes)
                    ?: throw IllegalStateException("PNG 中未找到内嵌的 chara / ccv3 角色卡数据（纯图片不含卡数据）")
                return@runCatching DownloadedCard(card, bytes, raw)
            }
            if (looksHtml(bytes)) throw IllegalStateException("该 URL 返回的是网页而不是角色卡文件，请粘贴卡片文件直链或 Chub 角色页链接")
            val text = String(bytes, Charsets.UTF_8)
            ChubCardParser.parseJsonText(text)?.let { return@runCatching DownloadedCard(it, null, raw) }

            // 若是 Chub API 元数据 JSON 链接，继续抓 max_res_url
            val metaObj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            val node = metaObj?.get("node") as? JsonObject
            val maxRes = runCatching { (node?.get("max_res_url"))?.jsonPrimitive?.content.orEmpty() }.getOrDefault("")
            if (maxRes.isNotBlank()) {
                val (_, pngBytes) = getBytes(maxRes)
                val card = ChubCardParser.parseBytes(pngBytes)
                    ?: throw IllegalStateException("元数据指向的 PNG 无法解析角色卡")
                return@runCatching DownloadedCard(card, pngBytes, raw)
            }
            throw IllegalStateException("下载到的内容不是可识别的角色卡格式")
        }
    }

    suspend fun importOnlineSummary(item: OnlineCardSummary, apiBase: String = ""): Result<DownloadedCard> = withContext(Dispatchers.IO) {
        runCatching {
            importChubFullPath(item.fullPath, baseUrl(apiBase), item.maxResPngUrl).getOrThrow()
        }
    }

    private suspend fun importChubFullPath(fullPath: String, base: String, knownPngUrl: String = ""): Result<DownloadedCard> = runCatching {
        // 1) 优先走 CDN 卡片 PNG（含立绘 + 完整 V2/V3 字段 + character_book，实测 CDN 可用性高于 API）
        val cdnPng = knownPngUrl.trim().ifBlank { "https://avatars.charhub.io/avatars/$fullPath/chara_card_v2.png" }
        val pngAttempt = runCatching {
            val (code, bytes) = getBytes(cdnPng, 45)
            if (code in 200..299 && !looksHtml(bytes)) ChubCardParser.parseBytes(bytes)?.let { it to bytes } else null
        }.getOrNull()

        if (pngAttempt != null) {
            return@runCatching DownloadedCard(pngAttempt.first, pngAttempt.second, "Chub · $fullPath")
        }

        // 2) PNG 失败回退元数据接口 definition 字段映射
        val (code, metaBytes) = getBytes("$base/api/characters/$fullPath?full=true", 30)
        if (code !in 200..299 || looksHtml(metaBytes)) {
            throw IllegalStateException("Chub 卡片下载失败（PNG CDN 与 API 均不可达，HTTP $code）。可尝试配置反代 API 地址或本地上传 PNG。")
        }
        val obj = json.parseToJsonElement(String(metaBytes, Charsets.UTF_8)) as? JsonObject
            ?: throw IllegalStateException("Chub 元数据响应非 JSON")
        val node = (obj["node"] as? JsonObject) ?: obj
        val d = (node["definition"] as? JsonObject) ?: node
        fun ds(k: String) = runCatching { d[k]?.jsonPrimitive?.content.orEmpty() }.getOrDefault("").trim()
        val alt = (d["alternate_greetings"] as? JsonArray)?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: emptyList()
        val mainDesc = ds("personality").ifBlank { ds("description") }
        val tavernPersonality = ds("tavern_personality")
        val card = ChubCardParser.ParsedCard(
            name = ds("name").ifBlank { fullPath.substringAfter('/') },
            description = mainDesc,
            personality = tavernPersonality,
            scenario = ds("scenario"),
            firstMes = ds("first_message"),
            exampleDialogue = ds("example_dialogs"),
            systemPrompt = ds("system_prompt"),
            postHistoryInstructions = ds("post_history_instructions"),
            alternateGreetings = alt,
            loreEntries = parseEmbeddedLore(d["embedded_lorebook"])
        )
        DownloadedCard(card, null, "Chub 元数据 · $fullPath")
    }

    private fun parseEmbeddedLore(el: kotlinx.serialization.json.JsonElement?): List<ChubCardParser.ParsedLore> {
        val out = mutableListOf<ChubCardParser.ParsedLore>()
        runCatching {
            val entries: JsonArray? = when (el) {
                is JsonArray -> el
                is JsonObject -> (el["entries"] as? JsonArray)
                else -> null
            }
            entries?.forEach { entry ->
                val eo = entry as? JsonObject ?: return@forEach
                val keys = (eo["keys"] as? JsonArray)?.mapNotNull { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }?.filter { it.isNotBlank() } ?: emptyList()
                val content = runCatching { eo["content"]?.jsonPrimitive?.content.orEmpty() }.getOrDefault("").trim()
                if (content.isNotBlank() && keys.isNotEmpty()) {
                    out += ChubCardParser.ParsedLore(
                        title = runCatching { eo["name"]?.jsonPrimitive?.content.orEmpty() }.getOrDefault("").ifBlank { keys.first() }.take(60),
                        keys = keys.take(8),
                        content = content.take(4000)
                    )
                }
            }
        }
        return out.take(60)
    }
}
