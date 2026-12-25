package com.aibox.domain.tool.builtin.amap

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
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 高德地图 Web 服务只读工具（amap_weather / amap_search_poi / amap_geocode）。
 *
 * - 走 Web 服务 REST（`https://restapi.amap.com/v3`），Key 必须是「Web 服务」类型；
 * - Key 绝不写进源码；三个工具兄弟互查 options，用户在任意一个里填一次即可；
 * - 坐标系为 **GCJ-02（火星坐标）**，与 WGS84（GPS / OSM map_search）不同，输出明确标注；
 * - 失败透传 `info` + `infocode`，裁剪字段防上下文膨胀。
 */

private const val AMAP_BASE = "https://restapi.amap.com/v3"
private val AMAP_IDS = listOf("amap_weather", "amap_search_poi", "amap_geocode")

private val amapClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
}

private class AmapApiException(val infocode: String, val info: String) : Exception("info=$info, infocode=$infocode")

private fun commonAmapOptions(): List<ToolOptionSpec> = listOf(
    ToolOptionSpec(
        key = "web_service_key",
        title = "高德 Web 服务 Key",
        description = "需「Web 服务」类型 Key（不是 Android SDK Key）。三个高德工具共用，填任意一个即可；加密保存在本机。",
        type = ToolOptionType.TEXT,
        defaultValue = ""
    ),
    ToolOptionSpec(
        key = "default_city",
        title = "默认城市",
        description = "城市名（如「深圳」）或 adcode；未指定 city 参数时使用",
        type = ToolOptionType.TEXT,
        defaultValue = ""
    ),
    ToolOptionSpec(
        key = "result_limit",
        title = "默认返回条数",
        description = "POI 默认返回条数（1~10，模型 limit 参数可临时覆盖）",
        type = ToolOptionType.INTEGER,
        defaultValue = "5",
        min = 1,
        max = 10
    )
)

private suspend fun amapOpt(repo: ToolSettingsRepository, key: String): String {
    for (id in AMAP_IDS) {
        val v = runCatching { repo.getOptions(id)[key] }.getOrNull()?.trim().orEmpty()
        if (v.isNotBlank()) return v
    }
    return ""
}

private fun amapErrorHint(code: String, info: String): String = when (code) {
    "10001", "10002", "10006" -> "Key 无效或已过期，请检查是否复制完整。"
    "10009" -> "Key 平台类型不匹配：本工具走 Web 服务 REST 接口，请使用「Web 服务」类型的 Key（Android SDK Key 不能用于 Web 服务）。"
    "10003" -> "当日调用配额已用完，请明天再用或在高德控制台调整配额。"
    "10004", "10014", "10044", "10019", "10020" -> "触发调用频率限制，请稍后重试或减少连续查询次数。"
    "10021" -> "超出接口配额或受限（超配额/限流），请到高德控制台检查配额与 Key 状态。"
    "20000", "20003" -> "查询参数有误或缺失，请检查关键词、城市名或 adcode。"
    else -> if (info.contains("USERKEY", ignoreCase = true)) "请确认使用的是「Web 服务」类型的 Key。" else ""
}

private fun amapGet(path: String, params: Map<String, String?>): JSONObject {
    val builder: HttpUrl.Builder = "$AMAP_BASE$path".toHttpUrl().newBuilder()
    params.forEach { (k, v) -> if (v != null && v.isNotBlank()) builder.addQueryParameter(k, v) }
    builder.addQueryParameter("output", "json")
    amapClient.newCall(Request.Builder().url(builder.build()).header("User-Agent", "AIBox-Android-Tool").build())
        .execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw AmapApiException("HTTP_${resp.code}", raw.take(200))
            val root = runCatching { JSONObject(raw) }.getOrElse {
                throw AmapApiException("PARSE", "响应非 JSON：${raw.take(160)}")
            }
            if (root.optString("status", "") != "1") {
                throw AmapApiException(root.optString("infocode", "?"), root.optString("info", "未知错误"))
            }
            return root
        }
}

private fun limitOf(raw: Any?, fallback: Int): Int {
    val n = when (raw) {
        is Number -> raw.toInt()
        is String -> raw.toIntOrNull()
        else -> null
    } ?: fallback
    return n.coerceIn(1, 10)
}

private fun booleanOf(raw: Any?, fallback: Boolean): Boolean = when (raw) {
    is Boolean -> raw
    is String -> raw.toBooleanStrictOrNull() ?: fallback
    else -> fallback
}

private fun failureMessage(t: Throwable): String = when (t) {
    is AmapApiException -> {
        val hint = amapErrorHint(t.infocode, t.info)
        "高德接口返回失败：info=${t.info}（infocode=${t.infocode}）" + if (hint.isNotBlank()) "\n提示：$hint" else ""
    }
    is IllegalArgumentException -> t.message ?: "参数错误"
    else -> "高德请求网络或解析异常：${t.javaClass.simpleName}: ${t.message ?: "未知"}"
}

abstract class BaseAmapTool(protected val repo: ToolSettingsRepository) : Tool {
    override val category: ToolCategory = ToolCategory.BASIC
    override val options: List<ToolOptionSpec> get() = commonAmapOptions()

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> =
        withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            try {
                val key = amapOpt(repo, "web_service_key")
                if (key.isBlank()) {
                    return@withContext Outcome.Failure(
                        "尚未配置高德 Web 服务 Key。请打开「工具」→「高德天气 / 高德 POI 搜索 / 高德地理编码」任意一个的详情，" +
                            "在「高德 Web 服务 Key」中填入「Web 服务」类型 Key（加密保存在本机，三个高德工具共用），然后手动开启工具。"
                    )
                }
                try {
                    val out = runAmap(params, key)
                    Outcome.Success(ToolResult(success = true, output = out, executionTimeMs = System.currentTimeMillis() - started))
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    Outcome.Failure(failureMessage(t), t)
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Outcome.Failure(failureMessage(t), t)
            }
        }

    protected abstract suspend fun runAmap(params: Map<String, Any>, key: String): String
}

/** 高德天气查询（实况或预报）。 */
class AmapWeatherTool(repo: ToolSettingsRepository) : BaseAmapTool(repo) {
    override val id = "amap_weather"
    override val displayName = "高德天气"
    override val icon = "气"
    override val description =
        "查询中国城市实时天气或未来天气预报（高德 Web 服务，需在工具选项配置 Web 服务 Key）。" +
            "返回天气、温度、风向风力、湿度等精简字段；城市名或 adcode 均可。"

    override fun getParameterSchema() = ToolParameterSchema(
        optional = listOf(
            ParamSpec("city", ParamType.STRING, "城市名（如“深圳”）或 adcode（如 440300）；不填用默认城市"),
            ParamSpec("forecast", ParamType.BOOLEAN, "true（默认）未来预报；false 实时天气", default = true)
        )
    )

    override suspend fun runAmap(params: Map<String, Any>, key: String): String {
        val city = (params["city"] as? String)?.trim().orEmpty().ifBlank { amapOpt(repo, "default_city") }
        require(city.isNotBlank()) { "未指定城市：请传 city 参数，或在工具选项中设置默认城市。" }
        val forecast = booleanOf(params["forecast"], true)
        val root = amapGet("/weather/weatherInfo", mapOf(
            "key" to key, "city" to city, "extensions" to if (forecast) "all" else "base"
        ))
        if (forecast) {
            val f0 = root.optJSONArray("forecasts")?.optJSONObject(0)
                ?: throw IllegalStateException("接口成功但未返回预报数据（city=$city）")
            val sb = StringBuilder("【${f0.optString("city", city)}天气预报】（adcode ${f0.optString("adcode")}，发布时间 ${f0.optString("reporttime")}）\n")
            val casts = f0.optJSONArray("casts")
            for (i in 0 until (casts?.length() ?: 0)) {
                val c = casts!!.optJSONObject(i) ?: continue
                sb.append(
                    "${c.optString("date")} 周${c.optString("week")}：" +
                        "白天 ${c.optString("dayweather")} ${c.optString("daytemp")}°C（${c.optString("daywind")}风 ${c.optString("daypower")}级），" +
                        "夜间 ${c.optString("nightweather")} ${c.optString("nighttemp")}°C\n"
                )
            }
            return sb.toString().trim()
        }
        val live = root.optJSONArray("lives")?.optJSONObject(0)
            ?: throw IllegalStateException("接口成功但未返回实时天气（city=$city）")
        return buildString {
            append("【${live.optString("province")} ${live.optString("city")}实时天气】（发布时间 ${live.optString("reporttime")}）\n")
            append("天气：${live.optString("weather")}，气温：${live.optString("temperature")}°C，")
            append("${live.optString("winddirection")}风 ${live.optString("windpower")}级，湿度：${live.optString("humidity")}%")
        }
    }
}

/** 高德 POI 搜索（关键词或周边）。 */
class AmapSearchPoiTool(repo: ToolSettingsRepository) : BaseAmapTool(repo) {
    override val id = "amap_search_poi"
    override val displayName = "高德 POI 搜索"
    override val icon = "点"
    override val description =
        "搜索高德 POI（餐饮、景点、酒店、车站、医院等）：传 keywords 关键词查地点；传 location（经度,纬度，GCJ-02 坐标）做周边搜索。" +
            "需在工具选项配置 Web 服务 Key；返回坐标为 GCJ-02（火星坐标），与 GPS/OSM 的 WGS84 不同。"

    override fun getParameterSchema() = ToolParameterSchema(
        optional = listOf(
            ParamSpec("keywords", ParamType.STRING, "搜索关键词，如“咖啡店”“深圳北站”；周边搜索时可选填"),
            ParamSpec("city", ParamType.STRING, "限定城市（城市名或 adcode），不填用默认城市"),
            ParamSpec("location", ParamType.STRING, "周边搜索中心点坐标，格式为“经度,纬度”（GCJ-02 火星坐标系，如 113.93,22.53）"),
            ParamSpec("types", ParamType.STRING, "可选 POI 分类编码或名称过滤，如“餐饮服务”“140100”"),
            ParamSpec("limit", ParamType.INTEGER, "返回条数 1~10，默认取工具选项值", default = 5)
        )
    )

    override suspend fun runAmap(params: Map<String, Any>, key: String): String {
        val keywords = (params["keywords"] as? String)?.trim().orEmpty()
        val location = (params["location"] as? String)?.trim().orEmpty()
        val city = (params["city"] as? String)?.trim().orEmpty().ifBlank { amapOpt(repo, "default_city") }
        require(keywords.isNotBlank() || location.isNotBlank()) {
            "请至少提供 keywords（关键词）或 location（周边中心点坐标）之一。"
        }
        if (location.isNotBlank() && !Regex("^\\d+(\\.\\d+)?,\\d+(\\.\\d+)?$").matches(location)) {
            throw IllegalArgumentException("location 格式应为“经度,纬度”（如 113.93,22.53），收到：$location")
        }
        val limit = limitOf(params["limit"], amapOpt(repo, "result_limit").toIntOrNull() ?: 5)
        val isAround = location.isNotBlank()
        val query = linkedMapOf(
            "key" to key,
            "keywords" to keywords.ifBlank { null },
            "types" to (params["types"] as? String)?.trim(),
            "offset" to limit.toString(),
            "page" to "1",
            "extensions" to "base"
        )
        if (isAround) {
            query["location"] = location
            if (city.isNotBlank()) query["city"] = city
        } else if (city.isNotBlank()) {
            query["city"] = city
        }
        val root = amapGet(if (isAround) "/place/around" else "/place/text", query)
        val pois = root.optJSONArray("pois")
        val count = root.optInt("count", pois?.length() ?: 0)
        val sb = StringBuilder("【高德 POI 搜索】关键词「${keywords.ifBlank { "周边" }}」")
        if (city.isNotBlank()) sb.append("（城市：$city）")
        sb.append("，共约 $count 条结果，展示前 ${pois?.length() ?: 0} 条（坐标系 GCJ-02）：\n")
        if (pois == null || pois.length() == 0) {
            return sb.append("未找到匹配的地点，可尝试放宽关键词或更换城市。").toString()
        }
        for (i in 0 until pois.length()) {
            val p = pois.optJSONObject(i) ?: continue
            val addr = p.optString("address", "").let { if (it == "[]" || it.isBlank()) "未提供地址" else it }
            val region = listOf(p.optString("pname"), p.optString("cityname"), p.optString("adname"))
                .filter { it.isNotBlank() }.distinct().joinToString("")
            sb.append("${i + 1}. ${p.optString("name")}｜$region $addr")
            if (p.optString("type").isNotBlank()) sb.append("｜类型 ${p.optString("type")}")
            if (p.optString("location").isNotBlank()) sb.append("｜坐标(GCJ-02) ${p.optString("location")}")
            if (p.optString("tel").isNotBlank() && p.optString("tel") != "[]") sb.append("｜电话 ${p.optString("tel")}")
            if (isAround && p.optString("distance").isNotBlank()) sb.append("｜距离 ${p.optString("distance")}m")
            sb.append("\n")
        }
        return sb.toString().trim()
    }
}

/** 高德地理编码 / 逆地理编码。 */
class AmapGeocodeTool(repo: ToolSettingsRepository) : BaseAmapTool(repo) {
    override val id = "amap_geocode"
    override val displayName = "高德地理编码"
    override val icon = "位"
    override val description =
        "地址与坐标互转（高德 Web 服务）：geocode 把详细地址转坐标；reverse 把坐标（经度,纬度）转详细地址。" +
            "输入输出坐标均为 GCJ-02（火星坐标），与 GPS/OSM 的 WGS84 不同；需在工具选项配置 Web 服务 Key。"

    override fun getParameterSchema() = ToolParameterSchema(
        required = listOf(
            ParamSpec("address", ParamType.STRING, "geocode 时填详细地址；reverse 时可填坐标“经度,纬度”")
        ),
        optional = listOf(
            ParamSpec("action", ParamType.STRING, "geocode（地址→坐标）或 reverse（坐标→地址）；不传则自动识别坐标格式", enum = listOf("geocode", "reverse"), default = "geocode"),
            ParamSpec("city", ParamType.STRING, "geocode 时指定城市可提升准确率"),
            ParamSpec("location", ParamType.STRING, "reverse 时的“经度,纬度”（GCJ-02），优先于 address"),
            ParamSpec("lat", ParamType.NUMBER, "reverse 纬度（WGS/GCJ 纬度数值）"),
            ParamSpec("lon", ParamType.NUMBER, "reverse 经度（GCJ-02 经度数值）")
        )
    )

    override suspend fun runAmap(params: Map<String, Any>, key: String): String {
        val locParam = (params["location"] as? String)?.trim().orEmpty()
        val addrParam = (params["address"] as? String)?.trim().orEmpty()
        val lat = (params["lat"] as? Number)?.toDouble()
        val lon = (params["lon"] as? Number)?.toDouble()
        val coordCandidate = when {
            locParam.isNotBlank() -> locParam
            lat != null && lon != null -> "$lon,$lat"
            else -> addrParam
        }
        val isCoord = Regex("^\\d+(\\.\\d+)?\\s*,\\s*\\d+(\\.\\d+)?$").matches(coordCandidate.replace(" ", ""))
        val action = (params["action"] as? String)?.lowercase()?.trim()
        val reverse = action == "reverse" || (action.isNullOrBlank() && isCoord)
        val city = (params["city"] as? String)?.trim().orEmpty().ifBlank { amapOpt(repo, "default_city") }

        if (reverse) {
            val loc = if (isCoord) coordCandidate.replace(" ", "") else ""
            require(loc.isNotBlank()) { "逆地理编码需要坐标，请用 location 传“经度,纬度”（如 113.93,22.53）。" }
            val root = amapGet("/geocode/regeocode", mapOf("key" to key, "location" to loc, "extensions" to "base"))
            val rg = root.optJSONObject("regeocode") ?: throw IllegalStateException("接口成功但未返回逆地理编码结果")
            val sb = StringBuilder("【逆地理编码结果】（GCJ-02 输入坐标 $loc）\n")
            sb.append("格式化地址：${rg.optString("formatted_address")}\n")
            val ac = rg.optJSONObject("addressComponent")
            if (ac != null) {
                val parts = listOf("country", "province", "city", "district", "township", "street", "streetNumber")
                    .mapNotNull { k -> ac.optString(k).takeIf { s -> s.isNotBlank() && s != "[]" } }
                    .distinct()
                if (parts.isNotEmpty()) sb.append("行政与街道：${parts.joinToString(" / ")}\n")
            }
            val pois = rg.optJSONArray("pois")
            if (pois != null && pois.length() > 0) {
                sb.append("附近参考 POI（前 5 个）：")
                sb.append((0 until pois.length().coerceAtMost(5)).mapNotNull { i ->
                    pois.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }
                }.joinToString("、"))
            }
            return sb.toString().trim()
        }

        require(addrParam.isNotBlank()) { "地理编码需要详细地址 address。" }
        val root = amapGet("/geocode/geo", mapOf("key" to key, "address" to addrParam, "city" to city.ifBlank { null }))
        val geos = root.optJSONArray("geocodes")
        if (geos == null || geos.length() == 0) return "未找到地址「$addrParam」对应的地理编码结果，请补充城市/区县后重试。"
        val sb = StringBuilder("【地理编码结果】（坐标系 GCJ-02，不可直接当作 WGS84 GPS 坐标使用）：\n")
        for (i in 0 until geos.length().coerceAtMost(5)) {
            val g = geos.optJSONObject(i) ?: continue
            sb.append(
                "${i + 1}. ${g.optString("formatted_address")}｜坐标 ${g.optString("location")}" +
                    "｜级别 ${g.optString("level")}｜adcode ${g.optString("adcode")}\n"
            )
        }
        return sb.toString().trim()
    }
}
