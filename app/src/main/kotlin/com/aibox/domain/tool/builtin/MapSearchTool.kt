package com.aibox.domain.tool.builtin

import com.aibox.domain.tool.ParamSpec
import com.aibox.domain.tool.ParamType
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolCategory
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolParameterSchema
import com.aibox.domain.tool.ToolResult
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 免 key 地图工具（OSM Nominatim）。
 *
 * 定位：**AI 工具**形态——查地点 / 地址 / 周边，返回文字 + 地图链接，
 * 不在 App 内渲染地图瓦片。这样最省事、也最稳，不引入地图 SDK 与 key。
 *
 * 合规要点（Nominatim Usage Policy）：
 * - 免 key、免注册，但**严格限流 1 req/s**：本类用 [lastRequestAt] 做进程内节流，
 *   两次请求间隔不足 1s 时等待，避免被封 IP。
 * - 必须带**可识别的 User-Agent**（含 App 标识 + 联系方式占位），不用浏览器默认 UA 伪装。
 * - 数据 ODbL 署名：输出里附 "© OpenStreetMap contributors" 与结果链接。
 * - 不适合高频 / 大规模商用；本工具是"用户主动问地点"的低频场景，符合政策。
 *
 * 两种操作：
 * - `search`（默认）：按关键词查地点，返回名称 / 地址 / 坐标 / OSM 链接。
 * - `reverse`：按经纬度反查地址（结合 GpsLocationTool 的坐标使用）。
 *
 * 零异常约定：网络 / 解析失败转 [Outcome.Failure]，含原因。
 */
class MapSearchTool : Tool {
    override val id: String = "map_search"
    override val displayName: String = "地图查询"
    override val description: String =
        "免 key 地图查询（OpenStreetMap Nominatim）：search 按关键词查地点/地址，reverse 按经纬度反查地址。" +
        "返回名称、完整地址、坐标与 OSM 地图链接。适合查地点位置、地址解析；不渲染地图瓦片。数据 © OpenStreetMap contributors。"
    override val category: ToolCategory = ToolCategory.BASIC
    override val icon: String = "🗺"

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = listOf(
            ParamSpec(
                name = "query",
                type = ParamType.STRING,
                description = "查询内容：地点/地址关键词（如“北京故宫”“Cambridge MA”）；reverse 操作时传坐标"
            )
        ),
        optional = listOf(
            ParamSpec(
                name = "action",
                type = ParamType.STRING,
                description = "search（默认，按关键词查地点）或 reverse（按经纬度反查地址）",
                default = "search"
            ),
            ParamSpec(
                name = "lat",
                type = ParamType.NUMBER,
                description = "reverse 操作的纬度；与 lon 一起提供"
            ),
            ParamSpec(
                name = "lon",
                type = ParamType.NUMBER,
                description = "reverse 操作的经度；与 lat 一起提供"
            ),
            ParamSpec(
                name = "limit",
                type = ParamType.INTEGER,
                description = "search 返回结果数，1-8，默认 5",
                default = 5
            )
        )
    )

    override suspend fun execute(
        params: Map<String, Any>,
        context: ToolContext
    ): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val action = (params["action"] as? String) ?: "search"
        val query = (params["query"] as? String)?.trim().orEmpty()
        val limit = (params["limit"] as? Number)?.toInt()?.coerceIn(1, 8) ?: 5

        try {
            val (url, isReverse) = when (action.lowercase()) {
                "reverse" -> {
                    val lat = (params["lat"] as? Number)?.toDouble()
                    val lon = (params["lon"] as? Number)?.toDouble()
                    if (lat == null || lon == null) {
                        return@withContext Outcome.Failure("reverse 操作需要 lat 与 lon 参数")
                    }
                    val q = URLEncoder.encode("$lat,$lon", "UTF-8")
                    "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=$lat&lon=$lon&addressdetails=1&accept-language=zh-CN" to true
                }
                else -> {
                    if (query.isEmpty()) return@withContext Outcome.Failure("缺少 query")
                    val q = URLEncoder.encode(query, "UTF-8")
                    "https://nominatim.openstreetmap.org/search?format=jsonv2&q=$q&limit=$limit&addressdetails=1&accept-language=zh-CN" to false
                }
            }

            val body = get(url)
            val output = if (isReverse) formatReverse(body) else formatSearch(body, query)
            Outcome.Success(
                ToolResult(
                    success = true,
                    output = output + "\n\n数据 © OpenStreetMap contributors（ODbL）",
                    structuredData = body
                )
            )
        } catch (e: Throwable) {
            LogSystem.error(TAG, "MapSearch error: ${e.message}", e)
            Outcome.Failure("地图查询失败：${e.message ?: e::class.java.simpleName}（检查网络后重试）", e)
        }
    }

    /** Nominatim 严格 1 req/s：进程内节流，两次请求间隔不足 1s 就等待。 */
    private suspend fun get(url: String): String {
        val now = System.currentTimeMillis()
        val wait = MIN_INTERVAL_MS - (now - lastRequestAt)
        if (wait > 0) kotlinx.coroutines.delay(wait)
        lastRequestAt = System.currentTimeMillis()

        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
            val text = resp.body?.string().orEmpty()
            if (text.isEmpty()) throw java.io.IOException("空响应")
            return text
        }
    }

    private fun formatSearch(body: String, query: String): String {
        val arr = runCatching { JSONArray(body) }.getOrElse { return "未解析到结果：$query" }
        if (arr.length() == 0) return "没有找到“$query”相关的地点，换个关键词或更具体的名称试试。"
        return buildString {
            appendLine("“$query”的地点结果：")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("display_name", "未命名")
                val lat = o.optString("lat", "")
                val lon = o.optString("lon", "")
                val osmId = o.optLong("osm_id", 0L)
                val type = o.optString("osm_type", "")
                appendLine("${i + 1}. $name")
                appendLine("   坐标：$lat, $lon")
                if (osmId > 0 && type.isNotBlank()) {
                    appendLine("   地图：https://www.openstreetmap.org/$type/$osmId")
                }
            }
        }.trim()
    }

    private fun formatReverse(body: String): String {
        val o = runCatching { org.json.JSONObject(body) }.getOrElse { return "未解析到地址" }
        val name = o.optString("display_name", "")
        if (name.isEmpty()) return "该坐标附近没有找到可识别的地址。"
        val lat = o.optString("lat", "")
        val lon = o.optString("lon", "")
        val osmId = o.optLong("osm_id", 0L)
        val type = o.optString("osm_type", "")
        return buildString {
            appendLine("该坐标的地址：$name")
            appendLine("坐标：$lat, $lon")
            if (osmId > 0 && type.isNotBlank()) {
                appendLine("地图：https://www.openstreetmap.org/$type/$osmId")
            }
        }.trim()
    }

    companion object {
        private const val TAG = "aibox.tool.map"
        private const val MIN_INTERVAL_MS = 1100L
        /** 可识别的 UA：含 App 标识，符合 Nominatim policy（不用浏览器 UA 伪装）。 */
        private const val USER_AGENT = "AIBox-Android/1.0 (offline-first AI assistant; contact: aibox-app@example.com)"
        private var lastRequestAt = 0L
        private val client = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
