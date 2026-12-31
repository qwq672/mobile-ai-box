package com.aibox.domain.tool.builtin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.aibox.domain.linux.LinuxRuntimeProvider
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
import java.io.ByteArrayOutputStream

/**
 * AI 操控 Linux 沙盒桌面的「观察」工具（BASIC，只读，自动执行）。
 *
 * - 截取 Xvfb :99 当前整屏并落盘为图片（经 [ToolResult.images] 注入聊天卡片与云端 vision）
 * - 同时返回屏幕分辨率、当前活动窗口、可见窗口列表，给不支持看图的本地模型兜底
 * - 只操作沙盒内桌面，不触碰 Android 系统输入；桌面未启动时明确报错
 * - 首次缺少截图组件 scrot 时会尝试自动安装一次（apt/apk），失败给出可操作提示
 */
class DesktopObserveTool(private val appContext: Context) : Tool {
    override val id: String = "desktop_observe"
    override val displayName: String = "观察 Linux 桌面"
    override val description: String =
        "观察 Linux 沙盒桌面：截取当前整屏（作为图片返回）并列出屏幕分辨率、活动窗口与可见窗口。" +
            "需要先在「Linux 沙盒与工作区 → 桌面」点「启动桌面」。操作桌面之前先用本工具看屏幕，每次 desktop_act 之后也用它确认结果。"
    override val category: ToolCategory = ToolCategory.BASIC
    override val icon: String = "🖥"

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = emptyList(),
        optional = listOf(
            ParamSpec(
                name = "include_screenshot",
                type = ParamType.BOOLEAN,
                description = "是否附带整屏截图，默认 true。只想看窗口列表时可设 false 节省时间",
                default = true
            )
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> =
        withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            val session = LinuxRuntimeProvider.desktop(appContext)
            if (!session.state.value.running) {
                return@withContext fail("桌面未运行：请先进入「Linux 沙盒与工作区 → 桌面」点击「启动桌面」，再让 AI 操作桌面。", start)
            }
            val runtime = LinuxRuntimeProvider.runtime(appContext)
            val ws = LinuxRuntimeProvider.workspace(appContext)
            val distro = runtime.status.value.activeDistro
            val includeShot = boolParam(params, "include_screenshot", true)

            val observation = runCatching {
                collectWindows(runtime, distro)
            }.getOrElse {
                LogSystem.warn(TAG, "observe windows failed: ${it.message}")
                WindowObservation()
            }

            var shotPath: String? = null
            var shotError: String = ""
            var shotSize: Pair<Int, Int>? = null
            if (includeShot) {
                val shotRel = "outputs/.ai-desktop/desktop_${System.currentTimeMillis()}.png"
                val shot = captureScreenshot(runtime, distro, shotRel)
                if (shot != null) {
                    val raw = ws.resolveSafe(shotRel)
                    if (raw != null && raw.isFile) {
                        val bmp = runCatching { BitmapFactory.decodeFile(raw.absolutePath) }.getOrNull()
                        if (bmp != null) {
                            shotSize = bmp.width to bmp.height
                            val jpeg = runCatching {
                                ByteArrayOutputStream().use { bos ->
                                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos)
                                    bos.toByteArray()
                                }
                            }.getOrDefault(ByteArray(0))
                            if (jpeg.isNotEmpty()) {
                                shotPath = ImageStore(appContext).saveBytes(jpeg, "desktop", "jpg")
                            }
                            runCatching { bmp.recycle() }
                        }
                        if (shotPath == null) shotError = "截图文件解码或保存失败"
                        runCatching { raw.delete() }
                    } else {
                        shotError = "截图文件未生成"
                    }
                } else {
                    shotError = "截图失败（scrot 不可用或抓取画面失败），请在终端执行 apt-get install -y scrot 后重试"
                }
            }

            val out = buildString {
                append("屏幕分辨率：").append(observation.screen.ifBlank { "未知" })
                append("（坐标原点左上角，x 向右 y 向下；desktop_act 使用同一坐标系）\n")
                append("活动窗口：").append(observation.active.ifBlank { "(无)" }).append('\n')
                if (observation.windows.isEmpty()) {
                    append("可见窗口：无\n")
                } else {
                    append("可见窗口（id | 标题 | 位置几何）：\n")
                    observation.windows.forEach { append("- ").append(it).append('\n') }
                }
                if (shotPath != null) {
                    val sizeText = shotSize?.let { " ${it.first}x${it.second}" }.orEmpty()
                    append("已附带当前整屏截图$sizeText，可直接据此决定下一步桌面操作。")
                } else if (includeShot && shotError.isNotBlank()) {
                    append("截图未获取：").append(shotError)
                }
            }.trim()

            Outcome.Success(
                ToolResult(
                    success = true,
                    output = out,
                    images = listOfNotNull(shotPath),
                    structuredData = mapOf<String, Any>(
                        "screen" to observation.screen,
                        "active" to observation.active,
                        "windows" to observation.windows,
                        "screenshot" to (shotPath ?: "")
                    ),
                    executionTimeMs = System.currentTimeMillis() - start
                )
            )
        }

    private data class WindowObservation(
        val screen: String = "",
        val active: String = "",
        val windows: List<String> = emptyList()
    )

    private suspend fun collectWindows(
        runtime: com.aibox.domain.linux.ProotLinuxRuntime,
        distro: String?
    ): WindowObservation {
        val cmd = """
            export DISPLAY=:99
            echo "SCREEN:${'$'}(xdotool getdisplaygeometry 2>/dev/null | tr ' ' 'x')"
            echo "ACTIVE:${'$'}(xdotool getactivewindow getwindowname 2>/dev/null | head -n 1)"
            xdotool search --onlyvisible --name '.*' 2>/dev/null | head -n 15 | while IFS= read -r wid; do
              name=${'$'}(xdotool getwindowname "${'$'}wid" 2>/dev/null | tr '\n' ' ' | cut -c1-80)
              [ -z "${'$'}name" ] && continue
              geo=${'$'}(xdotool getwindowgeometry --shell "${'$'}wid" 2>/dev/null | tr '\n' ' ')
              echo "WIN:${'$'}wid | ${'$'}name | ${'$'}geo"
            done
        """.trimIndent()
        val r = runtime.exec(cmd, timeoutMs = 15_000L, distroId = distro)
        val screen = r.stdout.lineSequence().firstOrNull { it.startsWith("SCREEN:") }
            ?.removePrefix("SCREEN:").orEmpty().trim()
        val active = r.stdout.lineSequence().firstOrNull { it.startsWith("ACTIVE:") }
            ?.removePrefix("ACTIVE:").orEmpty().trim()
        val windows = r.stdout.lineSequence()
            .filter { it.startsWith("WIN:") }
            .map { it.removePrefix("WIN:").trim() }
            .toList()
        return WindowObservation(screen, active, windows)
    }

    /** 截图成功返回说明文本；失败返回 null（调用方给统一错误）。 */
    private suspend fun captureScreenshot(
        runtime: com.aibox.domain.linux.ProotLinuxRuntime,
        distro: String?,
        shotRel: String
    ): String? {
        val script = """
            export DISPLAY=:99
            mkdir -p /workspace/outputs/.ai-desktop
            rm -f /workspace/$shotRel
            if ! command -v scrot >/dev/null 2>&1; then echo SHOT_MISSING; exit 0; fi
            scrot -o /workspace/$shotRel >/tmp/aibox-scrot.log 2>&1
            if [ -s /workspace/$shotRel ]; then echo SHOT_OK; else echo SHOT_FAIL; tail -n 5 /tmp/aibox-scrot.log 2>/dev/null; fi
        """.trimIndent()
        val first = runtime.exec(script, timeoutMs = 20_000L, distroId = distro)
        if (first.stdout.contains("SHOT_OK")) return "ok"
        if (!first.stdout.contains("SHOT_MISSING")) {
            LogSystem.warn(TAG, "scrot failed: ${(first.stdout + first.stderr).take(300)}")
            return null
        }
        // 首次缺少 scrot：尝试自动安装一次（Debian apt / Alpine apk）；失败后 5 分钟内不重复等待
        val now = System.currentTimeMillis()
        if (now - lastInstallFailAt < 5 * 60_000L) return null
        val install = runtime.exec(
            """
            if command -v apt-get >/dev/null 2>&1; then
              (apt-get update -y >/tmp/aibox-scrot-install.log 2>&1 && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends scrot >>/tmp/aibox-scrot-install.log 2>&1)
            elif command -v apk >/dev/null 2>&1; then
              apk add --no-cache scrot >/tmp/aibox-scrot-install.log 2>&1
            fi
            command -v scrot >/dev/null 2>&1 && echo SCROT_OK || { echo SCROT_FAIL; tail -n 6 /tmp/aibox-scrot-install.log 2>/dev/null; }
            """.trimIndent(),
            timeoutMs = 180_000L,
            distroId = distro
        )
        if (!install.stdout.contains("SCROT_OK")) {
            lastInstallFailAt = System.currentTimeMillis()
            LogSystem.warn(TAG, "auto install scrot failed: ${(install.stdout + install.stderr).take(400)}")
            return null
        }
        lastInstallFailAt = 0L
        val second = runtime.exec(script, timeoutMs = 20_000L, distroId = distro)
        if (second.stdout.contains("SHOT_OK")) return "ok"
        LogSystem.warn(TAG, "scrot after install failed: ${(second.stdout + second.stderr).take(300)}")
        return null
    }

    private fun boolParam(params: Map<String, Any>, key: String, default: Boolean): Boolean {
        val raw = params[key] ?: return default
        return when (raw) {
            is Boolean -> raw
            is String -> raw.toBooleanStrictOrNull() ?: default
            else -> default
        }
    }

    private fun fail(msg: String, start: Long): Outcome<ToolResult> =
        Outcome.Success(
            ToolResult(
                success = false,
                output = "",
                error = msg,
                executionTimeMs = System.currentTimeMillis() - start
            )
        )

    companion object {
        private const val TAG = "aibox.tool.desktop"
        @Volatile private var lastInstallFailAt = 0L
    }
}

/**
 * AI 操控 Linux 沙盒桌面的「动作」工具（ADVANCED，每次执行前需用户确认）。
 *
 * 所有动作只作用于沙盒 Xvfb :99（经 xdotool），绝不会注入到 Android 系统输入。
 * 支持 click / move / drag / scroll / type / key / focus_window / open_url / wait。
 */
class DesktopActTool(private val appContext: Context) : Tool {
    override val id: String = "desktop_act"
    override val displayName: String = "操作 Linux 桌面"
    override val description: String =
        "在 Linux 沙盒桌面上执行鼠标/键盘操作（需先启动桌面；每次执行都会请用户确认）。" +
            "推荐流程：desktop_observe 看屏幕与窗口 → desktop_act 操作 → 再次 desktop_observe 验证。" +
            "action 可选：click(点击 x,y) / move(移动 x,y) / drag(从 x1,y1 拖到 x2,y2) / scroll(x,y 滚动) / " +
            "type(输入文本 text) / key(按键 key，如 ctrl+l、Return) / focus_window(按 window_id 或 title 激活窗口) / " +
            "open_url(在桌面浏览器打开 http(s) url) / wait(等待 ms)。" +
            "坐标使用 desktop_observe 返回的屏幕像素坐标。"
    override val category: ToolCategory = ToolCategory.ADVANCED
    override val icon: String = "🖱"

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = listOf(
            ParamSpec(
                name = "action",
                type = ParamType.STRING,
                description = "要执行的桌面动作",
                enum = listOf(
                    "click", "move", "drag", "scroll", "type", "key",
                    "focus_window", "open_url", "wait"
                )
            )
        ),
        optional = listOf(
            ParamSpec(name = "x", type = ParamType.INTEGER, description = "click/move/scroll 的目标 x 坐标（像素）"),
            ParamSpec(name = "y", type = ParamType.INTEGER, description = "click/move/scroll 的目标 y 坐标（像素）"),
            ParamSpec(name = "button", type = ParamType.STRING, description = "click 按钮：left/right/middle，默认 left", default = "left"),
            ParamSpec(name = "clicks", type = ParamType.INTEGER, description = "click 点击次数（1 单次，2 双击），默认 1", default = 1),
            ParamSpec(name = "x1", type = ParamType.INTEGER, description = "drag 起点 x"),
            ParamSpec(name = "y1", type = ParamType.INTEGER, description = "drag 起点 y"),
            ParamSpec(name = "x2", type = ParamType.INTEGER, description = "drag 终点 x"),
            ParamSpec(name = "y2", type = ParamType.INTEGER, description = "drag 终点 y"),
            ParamSpec(name = "direction", type = ParamType.STRING, description = "scroll 方向：up/down/left/right，默认 down", default = "down"),
            ParamSpec(name = "amount", type = ParamType.INTEGER, description = "scroll 滚动格数（1~20），默认 3", default = 3),
            ParamSpec(name = "text", type = ParamType.STRING, description = "type 要输入的文本（建议先点中目标输入框）"),
            ParamSpec(name = "key", type = ParamType.STRING, description = "key 按键组合，如 Return、ctrl+l、ctrl+shift+t"),
            ParamSpec(name = "window_id", type = ParamType.INTEGER, description = "focus_window 窗口 id（来自 desktop_observe）"),
            ParamSpec(name = "title", type = ParamType.STRING, description = "focus_window 按窗口标题关键字匹配（无 window_id 时使用）"),
            ParamSpec(name = "url", type = ParamType.STRING, description = "open_url 要打开的 http(s) 地址"),
            ParamSpec(name = "ms", type = ParamType.INTEGER, description = "wait 等待毫秒数（100~10000），默认 800", default = 800)
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> =
        withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            val session = LinuxRuntimeProvider.desktop(appContext)
            if (!session.state.value.running) {
                return@withContext fail("桌面未运行：请先进入「Linux 沙盒与工作区 → 桌面」点击「启动桌面」，再让 AI 操作桌面。", start)
            }
            val action = (params["action"] as? String)?.trim()?.lowercase().orEmpty()
            if (action.isBlank()) return@withContext fail("缺少参数 action", start)

            val runtime = LinuxRuntimeProvider.runtime(appContext)
            val distro = runtime.status.value.activeDistro
            val script = buildActionScript(action, params)
                ?: return@withContext fail("参数不合法或缺少必需参数（action=$action）", start)

            val r = runtime.exec("export DISPLAY=:99\n$script", timeoutMs = 20_000L, distroId = distro)
            val stdout = r.stdout.trim()
            val stderr = r.stderr.trim()
            val failed = !r.success || stdout.contains("ACTION_FAIL")
            val outText = buildString {
                append("已执行 desktop_act: ").append(action)
                if (stdout.isNotBlank()) append('\n').append(stdout.take(1200))
                if (failed && stderr.isNotBlank()) append("\n[stderr] ").append(stderr.take(800))
                append("\n建议随后调用 desktop_observe 查看屏幕确认效果。")
            }
            LogSystem.info(TAG, "desktop_act $action -> success=${!failed} stdout=${stdout.take(200)}")
            Outcome.Success(
                ToolResult(
                    success = !failed,
                    output = outText,
                    error = if (failed) (stderr.ifBlank { stdout }.ifBlank { "执行失败（退出码 ${r.exitCode}）" }).take(500) else null,
                    structuredData = mapOf<String, Any>("action" to action),
                    executionTimeMs = System.currentTimeMillis() - start
                )
            )
        }

    private fun buildActionScript(action: String, params: Map<String, Any>): String? {
        return when (action) {
        "click" -> {
            val x = intParam(params, "x") ?: return null
            val y = intParam(params, "y") ?: return null
            val button = when ((params["button"] as? String)?.lowercase()) {
                null, "", "left" -> "1"
                "middle" -> "2"
                "right" -> "3"
                else -> return null
            }
            val clicks = (intParam(params, "clicks") ?: 1).coerceIn(1, 3)
            "xdotool mousemove --sync ${clampCoord(x)} ${clampCoord(y)} click --repeat $clicks --delay 80 $button"
        }
        "move" -> {
            val x = intParam(params, "x") ?: return null
            val y = intParam(params, "y") ?: return null
            "xdotool mousemove --sync ${clampCoord(x)} ${clampCoord(y)}"
        }
        "drag" -> {
            val x1 = intParam(params, "x1") ?: return null
            val y1 = intParam(params, "y1") ?: return null
            val x2 = intParam(params, "x2") ?: return null
            val y2 = intParam(params, "y2") ?: return null
            "xdotool mousemove --sync ${clampCoord(x1)} ${clampCoord(y1)} mousedown 1 sleep 0.15 mousemove --sync ${clampCoord(x2)} ${clampCoord(y2)} sleep 0.15 mouseup 1"
        }
        "scroll" -> {
            val x = intParam(params, "x") ?: return null
            val y = intParam(params, "y") ?: return null
            val amount = (intParam(params, "amount") ?: 3).coerceIn(1, 20)
            val button = when ((params["direction"] as? String)?.lowercase()) {
                null, "", "down" -> "5"
                "up" -> "4"
                "left" -> "6"
                "right" -> "7"
                else -> return null
            }
            "xdotool mousemove --sync ${clampCoord(x)} ${clampCoord(y)} click --repeat $amount --delay 60 $button"
        }
        "type" -> {
            val text = params["text"] as? String
            if (text.isNullOrEmpty()) return null
            if (text.length > 2000) return null
            "xdotool type --clearmodifiers --delay 25 -- ${shQuote(text)}"
        }
        "key" -> {
            val key = (params["key"] as? String)?.trim().orEmpty()
            if (key.isBlank() || key.length > 64 || !KEY_PATTERN.matches(key)) return null
            "xdotool key --clearmodifiers -- ${shQuote(key)}"
        }
        "focus_window" -> {
            val wid = intParam(params, "window_id")
            val title = (params["title"] as? String)?.trim().orEmpty()
            when {
                wid != null -> "xdotool windowactivate --sync $wid 2>/dev/null || xdotool windowfocus --sync $wid 2>/dev/null || { echo ACTION_FAIL; exit 1; }"
                title.isNotBlank() -> """
                    wid=${'$'}(xdotool search --onlyvisible --name ${shQuote(escapeRegexChars(title))} 2>/dev/null | head -n 1)
                    if [ -z "${'$'}wid" ]; then echo "ACTION_FAIL: window_not_found"; exit 1; fi
                    xdotool windowactivate --sync "${'$'}wid" 2>/dev/null || xdotool windowfocus --sync "${'$'}wid" 2>/dev/null || { echo ACTION_FAIL; exit 1; }
                """.trimIndent()
                else -> return null
            }
        }
        "open_url" -> {
            val url = (params["url"] as? String)?.trim().orEmpty()
            if (!url.startsWith("http://") && !url.startsWith("https://")) return null
            if (url.length > 2000) return null
            """
            wid=${'$'}(xdotool search --onlyvisible --class 'chromium' 2>/dev/null | head -n 1)
            [ -z "${'$'}wid" ] && wid=${'$'}(xdotool search --onlyvisible --class 'Chromium' 2>/dev/null | head -n 1)
            [ -z "${'$'}wid" ] && wid=${'$'}(xdotool getactivewindow 2>/dev/null)
            if [ -z "${'$'}wid" ]; then echo "ACTION_FAIL: 桌面没有可用浏览器窗口"; exit 1; fi
            xdotool windowactivate --sync "${'$'}wid" 2>/dev/null || true
            sleep 0.2
            xdotool key --clearmodifiers ctrl+t
            sleep 0.3
            xdotool key --clearmodifiers ctrl+l
            sleep 0.2
            xdotool type --clearmodifiers --delay 10 -- ${shQuote(url)}
            xdotool key --clearmodifiers Return
            echo "OPEN_URL_OK"
            """.trimIndent()
        }
        "wait" -> {
            val ms = (intParam(params, "ms") ?: 800).coerceIn(100, 10_000)
            "sleep ${"%.1f".format(java.util.Locale.US, ms / 1000.0)}"
        }
        else -> null
        }
    }

    private fun intParam(params: Map<String, Any>, key: String): Int? {
        val raw = params[key] ?: return null
        return when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toDoubleOrNull()?.toInt()
            else -> null
        }
    }

    private fun clampCoord(v: Int): Int = v.coerceIn(0, 8192)

    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun escapeRegexChars(s: String): String = buildString {
        for (c in s) {
            if (c in "\\\\.^$|?*+()[]{}") append('\\')
            append(c)
        }
    }

    private fun fail(msg: String, start: Long): Outcome<ToolResult> =
        Outcome.Success(
            ToolResult(
                success = false,
                output = "",
                error = msg,
                executionTimeMs = System.currentTimeMillis() - start
            )
        )

    companion object {
        private const val TAG = "aibox.tool.desktop"
        private val KEY_PATTERN = Regex("^[A-Za-z0-9_+ -]+$")
    }
}
