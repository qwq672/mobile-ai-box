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
import org.json.JSONObject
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
        "免 key 地图查询：search 按关键词查地点/地址，reverse 按经纬度反查地址。" +
        "反查地址已内置多后端自动降级（国内 uapis + 海外 nominatim），国内网络可用。" +
        "返回名称、地址、坐标与地图链接；不渲染地图瓦片。" +
        "【重要】gps_location 拿到坐标后若要反查地名/地址，必须用本工具的 reverse 操作（传 lat/lon），" +
        "不要自己拼 nominatim/openstreetmap 的 URL 去让 url_reader 抓——海外域名在国内常连不上。"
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
            when (action.lowercase()) {
                "reverse" -> {
                    val lat = (params["lat"] as? Number)?.toDouble()
                    val lon = (params["lon"] as? Number)?.toDouble()
                    if (lat == null || lon == null) {
                        return@withContext Outcome.Failure("reverse 操作需要 lat 与 lon 参数")
                    }
                    reverseGeocode(lat, lon)
                }
                else -> {
                    if (query.isEmpty()) return@withContext Outcome.Failure("缺少 query")
                    searchPlace(query, limit)
                }
            }
        } catch (e: Throwable) {
            LogSystem.error(TAG, "MapSearch error: ${e.message}", e)
            Outcome.Failure("地图查询失败：${e.message ?: e::class.java.simpleName}（检查网络后重试）", e)
        }
    }

    /**
     * 反向地理编码：多后端自动降级。
     *
     * 国内网络下 nominatim.openstreetmap.org 经常连不上（实测超时），
     * 因此先用国内可达、免 key 的 uapis.cn 行政区划接口拿"省市县乡"，
     * 失败再退回 nominatim 拿详细地址；两者都失败也不裸抛，
     * 而是返回坐标 + 地图链接，让模型/用户至少能定位。
     */
    private suspend fun reverseGeocode(lat: Double, lon: Double): Outcome<ToolResult> {
        val errors = mutableListOf<String>()

        // 后端 1：uapis.cn 行政区划反查（国内服务器，免 key，支持中国四级行政区）
        runCatching {
            val url = "https://uapis.cn/api/v1/misc/district?lat=$lat&lng=$lon"
            val body = get(url, throttle = false, ua = SERVER_UA)
            val obj = JSONObject(body)
            val arr = obj.optJSONArray("results")
            if (arr != null && arr.length() > 0) {
                val best = arr.getJSONObject(0)
                val country = best.optString("country", "")
                val province = best.optString("province", "")
                val city = best.optString("city", "")
                val district = best.optString("district", "")
                val street = best.optString("street", "")
                val parts = linkedMapOf<String, String>().apply {
                    if (country.isNotBlank()) put("country", country)
                    if (province.isNotBlank()) put("province", province)
                    if (city.isNotBlank()) put("city", city)
                    if (district.isNotBlank()) put("district", district)
                    if (street.isNotBlank()) put("street", street)
                }
                val address = parts.values.distinct().joinToString("")
                val geo = JSONObject().apply {
                    put("source", "uapis.cn")
                    put("lat", lat)
                    put("lon", lon)
                    put("address", address)
                    for ((k, v) in parts) put(k, v)
                }
                val output = buildString {
                    appendLine("该坐标的位置：$address")
                    appendLine("坐标（WGS84）：${"%.6f".format(lat)}, ${"%.6f".format(lon)}")
                    appendLine("地图：https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=16/$lat/$lon")
                }.trim()
                return Outcome.Success(
                    ToolResult(
                        success = true,
                        output = output + "\n\n行政区划数据 © uapis.cn",
                        structuredData = geo.toString()
                    )
                )
            }
            errors += "uapis 无结果"
        }.onFailure { errors += "uapis: ${it.message ?: "error"}" }

        // 后端 2：nominatim（海外，详细地址；国内可能超时）
        runCatching {
            val url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=$lat&lon=$lon&addressdetails=1&accept-language=zh-CN"
            val body = get(url, throttle = true, ua = USER_AGENT)
            val o = JSONObject(body)
            val name = o.optString("display_name", "")
            if (name.isNotBlank()) {
                val output = formatReverse(body) + "\n\n数据 © OpenStreetMap contributors（ODbL）"
                return Outcome.Success(
                    ToolResult(success = true, output = output, structuredData = body)
                )
            }
            errors += "nominatim 无结果"
        }.onFailure { errors += "nominatim: ${it.message ?: "error"}" }

        // 全部失败：返回坐标兜底，不让模型裸失败后自己手搓 URL 再撞墙
        LogSystem.warn(TAG, "reverse all backends failed: ${errors.joinToString("; ")}")
        val fallback = buildString {
            appendLine("反向地址查询暂不可用（${errors.joinToString("；")}）。")
            appendLine("坐标（WGS84）：${"%.6f".format(lat)}, ${"%.6f".format(lon)}")
            appendLine("可在地图打开：https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=16/$lat/$lon")
        }.trim()
        return Outcome.Success(
            ToolResult(
                success = true,
                output = fallback,
                structuredData = JSONObject().apply {
                    put("source", "fallback"); put("lat", lat); put("lon", lon)
                }.toString()
            )
        )
    }

    /** 关键词地点搜索：nominatim 主，失败降级 uapis.cn 城市名检索。 */
    private suspend fun searchPlace(query: String, limit: Int): Outcome<ToolResult> {
        val q = URLEncoder.encode(query, "UTF-8")
        runCatching {
            val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&q=$q&limit=$limit&addressdetails=1&accept-language=zh-CN"
            val body = get(url, throttle = true, ua = USER_AGENT)
            val output = formatSearch(body, query) + "\n\n数据 © OpenStreetMap contributors（ODbL）"
            return Outcome.Success(
                ToolResult(success = true, output = output, structuredData = body)
            )
        }.onFailure { LogSystem.warn(TAG, "nominatim search failed: ${it.message}") }

        // 降级：uapis.cn 关键词查城市/区县
        runCatching {
            val url = "https://uapis.cn/api/v1/misc/district?keywords=${URLEncoder.encode(query, "UTF-8")}&limit=$limit"
            val body = get(url, throttle = false, ua = SERVER_UA)
            val obj = JSONObject(body)
            val arr = obj.optJSONArray("results")
            if (arr != null && arr.length() > 0) {
                val sb = StringBuilder("“$query”的地点结果（行政区划）：\n")
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val name = o.optString("name", "未命名")
                    val province = o.optString("province", "")
                    val city = o.optString("city", "")
                    val c = o.optJSONObject("center")
                    val lat = c?.optDouble("lat") ?: 0.0
                    val lng = c?.optDouble("lng") ?: 0.0
                    sb.appendLine("${i + 1}. $province $city $name（$lat, $lng）")
                }
                return Outcome.Success(
                    ToolResult(
                        success = true,
                        output = sb.toString().trim() + "\n\n行政区划数据 © uapis.cn",
                        structuredData = body
                    )
                )
            }
        }.onFailure { LogSystem.warn(TAG, "uapis search failed: ${it.message}") }

        return Outcome.Failure("地点查询失败：nominatim 与 uapis 均不可用，请检查网络后重试")
    }

    /**
     * 发起 GET。
     * @param throttle 是否遵守 Nominatim 1 req/s 节流；uapis 等国内接口不限流可跳过。
     * @param ua User-Agent；Nominatim 要求可识别 UA，uapis 用常规服务端 UA 即可。
     */
    private suspend fun get(url: String, throttle: Boolean, ua: String): String {
        if (throttle) {
            val now = System.currentTimeMillis()
            val wait = MIN_INTERVAL_MS - (now - lastRequestAt)
            if (wait > 0) kotlinx.coroutines.delay(wait)
            lastRequestAt = System.currentTimeMillis()
        }

        val request = Request.Builder().url(url).header("User-Agent", ua).build()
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
        /** 国内接口（uapis.cn）用的常规 UA，避免服务端 UA 被部分 CDN 拦。 */
        private const val SERVER_UA = "AIBox-Android/1.0 (MapSearchTool)"
        private var lastRequestAt = 0L
        private val client = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
