package com.aibox.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * AIBox 自绘线性图标集（去 Material 原生化）。
 *
 * 统一规范：24dp 视口、1.75dp 圆头圆角描边、内容区留白 3~4dp；Icon(tint=...) 负责染色。
 * 仅用于界面系统图标，不替代品牌标（品牌标见 BrandIcon / ic_brand_*）。
 */
object AIBoxIcons {

    private const val K = 0.55228475f
    private val SW = 1.75f

    private fun f(v: Float): String {
        val s = String.format(java.util.Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
        return if (s == "-0") "0" else s
    }

    /** 圆（三次贝塞尔闭合，不依赖 arc 解析）。 */
    private fun circ(cx: Float, cy: Float, r: Float): String {
        val k = K * r
        val x0 = cx - r; val x1 = cx + r
        val y0 = cy - r; val y1 = cy + r
        return "M${f(x0)} $cy C${f(x0)} ${f(cy - k)} ${f(cx - k)} ${f(y0)} $cx $y0 " +
            "C${f(cx + k)} ${f(y0)} ${f(x1)} ${f(cy - k)} ${f(x1)} $cy " +
            "C${f(x1)} ${f(cy + k)} ${f(cx + k)} ${f(y1)} $cx $y1 " +
            "C${f(cx - k)} ${f(y1)} ${f(x0)} ${f(cy + k)} ${f(x0)} $cy Z"
    }

    /** 圆角矩形（二次曲线圆角，Q 控制点在直角顶点）。 */
    private fun rr(l: Float, t: Float, r: Float, b: Float, rad: Float): String {
        return "M${f(l + rad)} $t H${f(r - rad)} Q${f(r)} $t ${f(r)} ${f(t + rad)} " +
            "V${f(b - rad)} Q${f(r)} $b ${f(r - rad)} $b H${f(l + rad)} " +
            "Q${f(l)} $b ${f(l)} ${f(b - rad)} V${f(t + rad)} Q${f(l)} $t ${f(l + rad)} $t Z"
    }

    private fun dot(cx: Float, cy: Float, r: Float = 1.05f): String = circ(cx, cy, r)

    private fun icon(name: String, vararg strokes: String, fills: List<String> = emptyList(), width: Float = SW): ImageVector {
        val b = ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        )
        if (strokes.isNotEmpty()) {
            b.addPath(
                pathData = addPathNodes(strokes.joinToString(" ")),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
        if (fills.isNotEmpty()) {
            b.addPath(
                pathData = addPathNodes(fills.joinToString(" ")),
                fill = SolidColor(Color.Black)
            )
        }
        return b.build()
    }

    // ---------------- 导航 / 模块 ----------------

    val Home by lazy { icon("ab_home", "M3.4 10.8 12 3.8l8.6 7", "M5.8 9.3V18.4a1.8 1.8 0 0 0 1.8 1.8h8.8a1.8 1.8 0 0 0 1.8-1.8V9.3", "M9.8 20.2v-5.4h4.4v5.4") }

    val Chat by lazy { icon("ab_chat", "M20.2 11.4a7.4 7.4 0 0 1-7.4 7.4c-1.3 0-2.5-.3-3.6-.8L4.2 19.4l1.4-4.6A7.4 7.4 0 1 1 20.2 11.4Z") }

    val Chip by lazy {
        icon(
            "ab_chip",
            rr(6.6f, 6.6f, 17.4f, 17.4f, 3.2f),
            rr(9.8f, 9.8f, 14.2f, 14.2f, 1.4f),
            "M10 3.4v3.2M14 3.4v3.2M10 17.4v3.2M14 17.4v3.2M3.4 10h3.2M3.4 14h3.2M17.4 10h3.2M17.4 14h3.2"
        )
    }

    val History by lazy { icon("ab_history", "M4.4 12a7.8 7.8 0 1 0 2.3-5.6", "M4 4v4.2h4.2", "M12 7.6v4.6l3.1 1.9") }

    val Sliders by lazy {
        icon(
            "ab_sliders",
            "M4 7h2.8M11.2 7H20",
            "M4 12h6.8M15.2 12H20",
            "M4 17h4.8M13.2 17H20",
            fills = listOf(circ(9f, 7f, 1.9f), circ(13f, 12f, 1.9f), circ(11f, 17f, 1.9f))
        )
    }

    val SlidersCircle by lazy {
        icon(
            "ab_sliders_c",
            "M4 8h3.2M10.8 8H20",
            "M4 16h7.2M14.8 16H20",
            circ(9f, 8f, 1.8f),
            circ(13f, 16f, 1.8f)
        )
    }

    val Search by lazy { icon("ab_search", circ(10.6f, 10.6f, 6.4f), "M15.3 15.3 20.2 20.2") }

    val Thermometer by lazy { icon("ab_thermo", "M10 14.3V5.6a2 2 0 0 1 4 0v8.7a4 4 0 1 1-4 0Z") }

    val Wrench by lazy { icon("ab_wrench", "M14.6 6.2a1 1 0 0 0 0 1.4l1.8 1.8a1 1 0 0 0 1.4 0l3.2-3.2a5.8 5.8 0 0 1-7.6 7.6l-6.5 6.5a2.1 2.1 0 0 1-3-3l6.5-6.5a5.8 5.8 0 0 1 7.6-7.6Z") }

    val Mic by lazy { icon("ab_mic", rr(9f, 3.2f, 15f, 13.4f, 3f), "M5.8 11.2a6.2 6.2 0 0 0 12.4 0", "M12 17.4v3.4", "M8.6 20.8h6.8") }

    val MicOff by lazy { icon("ab_mic_off", "M9 3.2h6v10.2h-6z", "M5.8 11.2c0 3.4 2.8 6.2 6.2 6.2 1.4 0 2.7-.5 3.8-1.2", "M12 17.4v3.4", "M3.5 3.5 20.5 20.5", "M9 6.4V13.4c0 1.7 1.3 3 3 3") }

    val Volume by lazy { icon("ab_volume", "M11.5 4.5 6.5 8.6H3.6v6.8h2.9l5 4.1Z", "M15 8.6a4.8 4.8 0 0 1 0 6.8", "M17.8 6a8.5 8.5 0 0 1 0 12") }

    val Chart by lazy { icon("ab_chart", "M5.5 20v-6.5M12 20V4.5M18.5 20v-10") }

    val Terminal by lazy { icon("ab_terminal", rr(3f, 4.5f, 21f, 19.5f, 3.5f), "M7 9.5l3 3-3 3", "M12.5 15.5H17") }

    val Book by lazy { icon("ab_book", "M12 6.4C10.5 5 8.5 4.6 4 4.8v13.8c4.5-.2 6.5.2 8 1.6 1.5-1.4 3.5-1.8 8-1.6V4.8c-4.5-.2-6.5.2-8 1.6Z", "M12 6.4v14") }

    val Hub by lazy { icon("ab_hub", "M6 9.5 10.5 5M14 5l4.5 4.5M12 13v6.5", fills = listOf(circ(12f, 12f, 1.8f), circ(4.6f, 11f, 1.5f), circ(19.4f, 11f, 1.5f), circ(12f, 20.2f, 1.5f))) }

    val ImageGen by lazy { icon("ab_image_gen", "M12 3.6 13.7 8l4.3 1.7-4.3 1.7L12 15.6l-1.7-4.2L6 9.7 10.3 8Z", "M19 15.2v3.6M17.2 17h3.6", "M4.5 17.5 4.9 19l1.5.4-1.5.4-.4 1.5-.4-1.5-1.5-.4L4.1 19Z") }

    val Mask by lazy {
        icon(
            "ab_mask",
            "M4 4.8h16v6.8c0 4.8-3.2 7.6-8 7.6s-8-2.8-8-7.6Z",
            "M7.4 10.2c1-.9 2.4-.9 3.2 0-1 1.3-2.4 1.3-3.2 0Z",
            "M13.4 10.2c1-.9 2.4-.9 3.2 0-1 1.3-2.4 1.3-3.2 0Z",
            "M9.5 15.2c1.6.9 3.4.9 5 0"
        )
    }

    val Grid by lazy { icon("ab_grid", rr(4f, 4f, 10.5f, 10.5f, 2.4f), rr(13.5f, 4f, 20f, 10.5f, 2.4f), rr(4f, 13.5f, 10.5f, 20f, 2.4f), rr(13.5f, 13.5f, 20f, 20f, 2.4f)) }

    val Globe by lazy { icon("ab_globe", circ(12f, 12f, 8.5f), "M3.5 12h17", "M12 3.5c4.6 4.6 4.6 12.4 0 17-4.6-4.6-4.6-12.4 0-17Z") }

    val Translate by lazy { icon("ab_translate", "M4 5h9M8.5 3.5V5M10.5 5c-.6 3.6-3 6.6-6.5 8", "M5.5 8.6c1 2.2 2.8 3.7 5 4.3", "M12 20l4.3-10 4.2 10", "M13.3 17h5.9") }

    val ListDoc by lazy { icon("ab_list_doc", rr(4.5f, 3.5f, 19.5f, 20.5f, 3f), "M8.5 8.2h7M8.5 12.2h7M8.5 16.2h4.5") }

    val Info by lazy { icon("ab_info", circ(12f, 12f, 8.6f), "M12 11.2v5.2", fills = listOf(dot(12f, 8f))) }

    val Help by lazy { icon("ab_help", circ(12f, 12f, 8.6f), "M9.6 9.3a2.5 2.5 0 0 1 4.8.8c0 1.7-2.4 2-2.4 3.5", fills = listOf(dot(12f, 16.6f))) }

    val Cloud by lazy { icon("ab_cloud", "M6.4 18.8a4.4 4.4 0 0 1-.4-8.8A6 6 0 0 1 17.6 11a4 4 0 0 1 .3 7.8Z") }

    val CloudDownload by lazy { icon("ab_cloud_dl", "M7 16.5H6a4 4 0 0 1-.4-8A5.8 5.8 0 0 1 17 9.4a3.6 3.6 0 0 1 .4 7.1H17", "M12 11v8.5", "M9 17l3 3 3-3") }

    val Restart by lazy { icon("ab_restart", "M4.5 12a7.6 7.6 0 1 0 2.2-5.4", "M4.2 4.2v4.4h4.4") }

    val Settings by lazy { SlidersCircle }

    // ---------------- 操作 / 聊天 ----------------

    val Menu by lazy { icon("ab_menu", "M4 7h16M4 12h16M4 17h10") }

    val MoreVert by lazy { icon("ab_more_v", fills = listOf(dot(12f, 5.2f, 1.2f), dot(12f, 12f, 1.2f), dot(12f, 18.8f, 1.2f))) }

    val MoreHoriz by lazy { icon("ab_more_h", fills = listOf(dot(5.2f, 12f, 1.2f), dot(12f, 12f, 1.2f), dot(18.8f, 12f, 1.2f))) }

    val ArrowLeft by lazy { icon("ab_back", "M19 12H5", "M11 6l-6 6 6 6") }

    val ArrowUp by lazy { icon("ab_send_up", "M12 19V5.5", "M6.5 11 12 5.5 17.5 11") }

    val Send by lazy { icon("ab_send", "M4.5 4.8 20.2 12 4.5 19.2l2-5.8 8.2-1.4-8.2-1.4Z") }

    val StopSquare by lazy { icon("ab_stop", fills = listOf(rr(6.8f, 6.8f, 17.2f, 17.2f, 3.2f))) }

    val Add by lazy { icon("ab_add", "M12 5.2v13.6M5.2 12h13.6") }

    val Close by lazy { icon("ab_close", "M6.5 6.5l11 11M17.5 6.5l-11 11") }

    val ChevronDown by lazy { icon("ab_chev_down", "M6.5 9.5 12 15l5.5-5.5") }

    val ChevronUp by lazy { icon("ab_chev_up", "M6.5 14.5 12 9l5.5 5.5") }

    val ChevronRight by lazy { icon("ab_chev_right", "M9.5 6.5 15 12l-5.5 5.5") }

    val ChevronLeft by lazy { icon("ab_chev_left", "M14.5 6.5 9 12l5.5 5.5") }

    val SearchClose: ImageVector get() = Close

    val Check by lazy { icon("ab_check", "M5 12.5l4.5 4.5L19 7.5") }

    val Edit by lazy { icon("ab_edit", "M15.5 4.8a2.3 2.3 0 0 1 3.3 3.3L8.2 18.7 4 19.7l1-4.2Z", "M13.6 6.7l3.4 3.4") }

    val Copy by lazy { icon("ab_copy", rr(9f, 9f, 20f, 20f, 2.8f), "M15 9V6.8A2.8 2.8 0 0 0 12.2 4H6.8A2.8 2.8 0 0 0 4 6.8v5.4A2.8 2.8 0 0 0 6.8 15H9") }

    val Refresh by lazy { icon("ab_refresh", "M19.5 12a7.5 7.5 0 1 1-2.2-5.3", "M19.6 4.5v4.3h-4.3") }

    val Swap by lazy { icon("ab_swap", "M7 4.5v15M7 4.5 3.5 8M7 4.5 10.5 8", "M17 19.5v-15M17 19.5 20.5 16M17 19.5 13.5 16") }

    val Trash by lazy { icon("ab_trash", "M4.5 7h15", "M9.2 7V4.8h5.6V7", "M6.5 7l.9 12.2h9.2L17.5 7", "M10.2 10.8v5.2M13.8 10.8v5.2") }

    val Save by lazy { icon("ab_save", "M5.5 4h11.5L20 7v13H4V4Z", "M8 4v5h8V4", "M8 20v-6h8v6") }

    val Download by lazy { icon("ab_download", "M12 4v11", "M7.5 11 12 15.5 16.5 11", "M4.5 19.5h15") }

    val Camera by lazy { icon("ab_camera", "M4 7.5h3.4l1.6-2.2h6l1.6 2.2H20a1.2 1.2 0 0 1 1.2 1.2v9.5a1.2 1.2 0 0 1-1.2 1.2H4a1.2 1.2 0 0 1-1.2-1.2V8.7A1.2 1.2 0 0 1 4 7.5Z", circ(12f, 12.8f, 3.5f)) }

    val Image by lazy { icon("ab_image", rr(3.5f, 4.5f, 20.5f, 19.5f, 3f), circ(8.6f, 9.5f, 1.4f), "M4 17.5l4.6-4.4 3.6 3.3 3-2.7 5 4.6") }

    val Attach by lazy { icon("ab_attach", "M18.5 11.5 11.6 18.4a4.2 4.2 0 0 1-6-6l8-8a2.8 2.8 0 0 1 4 4l-8 8a1.4 1.4 0 0 1-2-2l7.4-7.4") }

    val Brain by lazy {
        icon(
            "ab_brain",
            "M12 5.2a3 3 0 0 0-5.6 1.4A2.8 2.8 0 0 0 4.4 11c-.4 1.6.4 3.2 1.8 3.9a3 3 0 0 0 5.8.9Z",
            "M12 5.2a3 3 0 0 1 5.6 1.4A2.8 2.8 0 0 1 19.6 11c.4 1.6-.4 3.2-1.8 3.9a3 3 0 0 1-5.8.9Z",
            "M12 5.2v14.6"
        )
    }

    val Bulb by lazy { icon("ab_bulb", "M9.2 18h5.6", "M10.2 20.6h3.6", "M12 3.4a5.8 5.8 0 0 0-3.4 10.5c.9.7 1.5 1.4 1.5 2.1h3.8c0-.7.6-1.4 1.5-2.1A5.8 5.8 0 0 0 12 3.4Z") }

    val SmartToy by lazy { icon("ab_robot", rr(4f, 7.5f, 20f, 19.5f, 4f), "M12 7.5V4.2", circ(12f, 3.4f, 1f), "M8.6 12.2h.2M15.2 12.2h.2", "M9 15.8h6") }

    val Plug by lazy { icon("ab_plug", "M9 3.8V8M15 3.8V8", "M6.5 8h11v3.2a5.5 5.5 0 0 1-11 0Z", "M12 16.7v3.5") }

    val KeyboardDown by lazy { icon("ab_kb_down", "M7 13.5l5 5 5-5", "M12 5v12") }

    val ErrorCircle by lazy { icon("ab_err", circ(12f, 12f, 8.6f), "M12 7.6v5.2", fills = listOf(dot(12f, 16.3f))) }

    val Expand by lazy { icon("ab_expand", "M8.5 4.5H4.5v4M15.5 4.5h4v4M8.5 19.5h-4v-4M15.5 19.5h4v-4") }

    val Bookmark by lazy { icon("ab_bookmark", "M6.5 4h11v16l-5.5-3.8L6.5 20Z") }

    val Sparkle by lazy { icon("ab_sparkle", "M12 3.5 14 9l5.5 2-5.5 2-2 5.5-2-5.5L2.5 11 8 9Z") }
}
