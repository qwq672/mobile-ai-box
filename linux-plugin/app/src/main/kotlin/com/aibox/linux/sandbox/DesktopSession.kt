package com.aibox.linux.sandbox

import com.aibox.linux.shell.ExecResult
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 桌面会话（决策文档 §1–§5 的落地）：
 *   Xvfb + Openbox/tint2/pcmanfm + headed Chromium(CDP) + x11vnc(仅回环)
 *
 * 两个能力域（§6.1）：本会话属于 BROWSER 域，不提供 exec 能力；
 * AI 只通过 CDP 操作 DOM/截图，人在同一个 Chromium 实例上用 VNC 接手，不重启。
 */
class DesktopSession(
    private val runtime: SandboxRuntime,
    val arbiter: SessionArbiter = SessionArbiter(runtime.capabilities)
) {
    private val layout = runtime.layout
    private var process: Process? = null
    val cdp = CdpClient(SandboxConfig.CDP_PORT, arbiter)

    val scriptFile: File get() = File(layout.scripts, "start-desktop.sh")

    @Volatile
    var running: Boolean = false
        private set

    /** 生成桌面启动脚本（幂等）。VNC 仅绑定 127.0.0.1，绝不暴露局域网。 */
    fun ensureScript() {
        layout.scripts.mkdirs()
        if (scriptFile.exists() && scriptFile.length() > 0) return
        scriptFile.writeText(
            """
            #!/bin/sh
            export DISPLAY=${SandboxConfig.DISPLAY}
            export HOME=/root
            export LANG=C.UTF-8
            cd /workspace || exit 1

            # 清理上次残留
            pkill -f 'Xvfb ${SandboxConfig.DISPLAY}' 2>/dev/null
            sleep 1

            Xvfb ${SandboxConfig.DISPLAY} -screen 0 1280x800x24 -nolisten tcp -ac &
            sleep 2
            openbox &
            tint2 &
            pcmanfm --desktop --profile=lxde &
            # -localhost 仅回环，绝不暴露局域网（§6 安全边界）
            x11vnc -display ${SandboxConfig.DISPLAY} -localhost -rfbport ${SandboxConfig.VNC_PORT} \
              -forever -shared -nopw -noxdamage -quiet &
            chromium \
              --no-sandbox --disable-dev-shm-usage --disable-gpu \
              --enable-unsafe-swiftshader \
              --remote-debugging-port=${SandboxConfig.CDP_PORT} --remote-allow-origins='*' \
              --user-data-dir=/workspace/browser \
              --window-size=1280,800 \
              about:blank &
            wait
            """.trimIndent() + "\n"
        )
        scriptFile.setExecutable(true, false)
    }

    /** 启动常驻桌面进程（返回后进程在后台运行，需数秒等待 Xvfb/Chromium 就绪）。 */
    fun start(): ExecResult {
        if (runtime.state != SandboxRuntime.State.READY) {
            return ExecResult(-10, "", "沙盒底座未就绪", 0)
        }
        if (running) return ExecResult(0, "桌面已在运行", "", 0)

        // 前置检查：Chromium/Xvfb 必须已装（桌面栈是单独的 apt 组，未装时给出明确提示）
        val check = runtime.executor.execAs(
            "command -v chromium >/dev/null 2>&1 && command -v Xvfb >/dev/null 2>&1 && command -v x11vnc >/dev/null 2>&1",
            CapabilityManager.Actor.HUMAN
        )
        if (!check.ok) {
            return ExecResult(-13, "", "桌面栈未安装（需要 chromium/Xvfb/x11vnc），请先点「装桌面栈」", 0)
        }

        ensureScript()
        return try {
            // BROWSER 域进程：脚本只起桌面与浏览器，不向 AI 暴露 exec
            process = runtime.executor.startLongRunning("/workspace/scripts/start-desktop.sh")
            running = true
            runtime.capabilities.audit(
                CapabilityManager.Actor.HUMAN,
                CapabilityManager.Domain.BROWSER,
                "desktop_start",
                "Xvfb + Openbox + Chromium + x11vnc"
            )
            ExecResult(0, "桌面会话已启动，等待 CDP 就绪", "", 0)
        } catch (t: Throwable) {
            running = false
            ExecResult(-99, "", "桌面启动失败: ${t.message}", 0)
        }
    }

    /** 轮询 CDP 就绪（最多 [timeoutMs] 毫秒）。 */
    fun waitForCdp(timeoutMs: Long = 20_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cdp.connect()) return true
            Thread.sleep(500)
        }
        return false
    }

    /** 关键节点截图：返回 base64 PNG；命中风险信号时由 UI 触发接管弹窗。 */
    fun captureForHuman(): Pair<String?, Boolean> {
        val image = cdp.screenshotBase64()
        val dom = cdp.getDomSnapshot(20_000)
        return image to arbiter.shouldRequestTakeover(dom)
    }

    /** 取 DOM 快照（UI「DOM 快照」按钮与 AI 决策共用，§5 DOM 为主）。 */
    fun domSnapshot(maxChars: Int = 20_000): String? = cdp.getDomSnapshot(maxChars)

    fun stop() {
        cdp.close()
        // 先尝试在 proot 内 pkill 掉桌面栈（Xvfb/Chromium/x11vnc），再强制销毁 proot 主进程
        runCatching {
            runtime.executor.execAs(
                "pkill -f 'Xvfb ${SandboxConfig.DISPLAY}' 2>/dev/null; pkill -f x11vnc 2>/dev/null; " +
                    "pkill -f chromium 2>/dev/null; pkill -f openbox 2>/dev/null; pkill -f tint2 2>/dev/null",
                CapabilityManager.Actor.HUMAN,
                timeoutMs = 3000
            )
        }
        runCatching { process?.destroyForcibly() }
        process = null
        val wasRunning = running
        running = false
        if (wasRunning) {
            runtime.capabilities.audit(
                CapabilityManager.Actor.HUMAN,
                CapabilityManager.Domain.BROWSER,
                "desktop_stop",
                "桌面会话停止"
            )
        }
    }

    /** 截图/快照留档到 workspace/artifacts（人看原图，AI 用缩略图，§5）。 */
    fun saveArtifact(name: String, base64: String): File? {
        val safe = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val file = File(layout.artifacts, safe)
        return runCatching {
            file.writeBytes(android.util.Base64.decode(base64, android.util.Base64.DEFAULT))
            file
        }.getOrNull()
    }
}
