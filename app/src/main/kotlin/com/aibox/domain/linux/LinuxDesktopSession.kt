package com.aibox.domain.linux

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class LinuxDesktopState(
    val starting: Boolean = false,
    val running: Boolean = false,
    val distroId: String = "",
    val webPort: Int = 0,
    val vncPort: Int = 0,
    val password: String = "",
    val url: String = "",
    val statusText: String = "未启动（需先在组件中心安装「轻桌面环境 + 远程画面」）",
    val lastError: String? = null,
    /** 最近一次启动收集的桌面诊断（各进程/窗口/日志摘要），用于排查"连上但空白"等问题。 */
    val diagnostics: String = "",
    val cdpPort: Int = 9222
)

/**
 * 内置 Linux 桌面会话（按需组件装好后可用）：
 * Xvfb(:99) + Openbox + tint2 + Chromium + x11vnc(127.0.0.1 随机端口+密码) + websockify/noVNC。
 * 安全边界：
 * - VNC 与 websockify 只监听 127.0.0.1，绝不暴露到局域网；
 * - 密码为每次会话随机生成的 8 位字符；
 * - 生命周期绑定前台服务（[LinuxDesktopService]）与用户显式停止，停止时通过 --kill-on-exit 清理整棵子进程树。
 */
class LinuxDesktopSession(
    private val appContext: Context,
    private val runtime: ProotLinuxRuntime,
    private val ws: LinuxWorkspaceManager
) {
    private val mutex = Mutex()
    private val generation = AtomicLong(0)
    private var process: Process? = null

    private val _state = MutableStateFlow(LinuxDesktopState())
    val state: StateFlow<LinuxDesktopState> = _state.asStateFlow()

    private val http = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    suspend fun start(distroId: String? = null): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (_state.value.running && _state.value.starting.not() && isHttpReady(_state.value.webPort)) {
                return@withContext Result.success(Unit)
            }
            val targetDistro = distroId?.takeIf { it.isNotBlank() && runtime.isInstalled(it) }
                ?: runtime.status.value.activeDistro
            if (targetDistro == null || !runtime.isInstalled(targetDistro)) {
                val msg = "尚未安装 Linux 系统底座，请先在「概览与底座」安装 Debian 12 或 Alpine"
                _state.value = _state.value.copy(lastError = msg, statusText = "底座未安装")
                return@withContext Result.failure(IllegalStateException(msg))
            }

            val myGen = generation.incrementAndGet()
            _state.value = _state.value.copy(
                starting = true, running = false, distroId = targetDistro,
                statusText = "正在检查桌面组件…", lastError = null, diagnostics = ""
            )

            // 除 Xvfb/x11vnc/noVNC 外，还必须要有 openbox/tint2/Chromium：
            // 缺窗口管理器或浏览器时 VNC 能连上，但屏幕上是空白 X 根窗口。
            val pre = runtime.exec(
                "command -v Xvfb >/dev/null 2>&1 && command -v x11vnc >/dev/null 2>&1 && " +
                    "[ -f /usr/share/novnc/vnc.html ] && command -v openbox >/dev/null 2>&1 && " +
                    "command -v tint2 >/dev/null 2>&1 && " +
                    "{ command -v chromium >/dev/null 2>&1 || command -v chromium-browser >/dev/null 2>&1; }",
                timeoutMs = 20_000L, distroId = targetDistro
            )
            if (pre.exitCode != 0) {
                val msg = "桌面组件尚未安装完整（需要 Xvfb / x11vnc / noVNC / openbox / tint2 / Chromium）。请到「组件中心」重新安装「轻桌面环境 + 远程画面」（会自动补装 Chromium 浏览器栈）后再启动。"
                _state.value = _state.value.copy(starting = false, statusText = "桌面组件未安装", lastError = msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }

            stopInternal(killTracked = false)

            val webPort = findFreePort()
            var vncPort = findFreePort()
            if (vncPort == webPort) vncPort = findFreePort()
            val password = randomPassword(8)

            _state.value = _state.value.copy(
                webPort = webPort, vncPort = vncPort, password = password,
                url = "http://127.0.0.1:$webPort/vnc.html?autoconnect=true&resize=scale&password=$password",
                statusText = "正在启动 Xvfb、窗口管理器、Chromium 与画面桥…"
            )

            val script = buildDesktopScript(webPort, vncPort, password)
            val tmpDir = File(runtime.rootfsDir(targetDistro), "tmp")
            val scriptFile = File(tmpDir, "aibox-desktop.sh")
            try {
                tmpDir.mkdirs()
                // 确保 tmp 目录可写（历史版本可能被改成异常权限）
                runCatching { android.system.Os.chmod(tmpDir.absolutePath, 0x3ff) } // 0777
                // 历史 bug：曾把十六进制 0x755 当八进制 0755 传给 chmod，实际模式是 03525（属主无写权限），
                // 第二次启动 writeText 就会 EACCES。这里先恢复写权限并清掉旧文件再重写。
                if (scriptFile.exists()) {
                    runCatching { android.system.Os.chmod(scriptFile.absolutePath, 0x1a4) } // 0644
                    runCatching { scriptFile.setWritable(true) }
                    runCatching { scriptFile.delete() }
                }
                scriptFile.writeText(script)
                scriptFile.setExecutable(true, false)
                runCatching { android.system.Os.chmod(scriptFile.absolutePath, 0x1ed) } // 0755
                // 桌面起始页：避免 Chromium 默认打开 about:blank 导致整屏看起来"空白"。
                runCatching {
                    val home = File(tmpDir, "aibox-home.html")
                    if (home.exists()) runCatching { android.system.Os.chmod(home.absolutePath, 0x1a4) }
                    home.writeText(DESKTOP_HOME_HTML)
                }

                val proc = runtime.startBackgroundProcess(targetDistro, "sh /tmp/aibox-desktop.sh")
                process = proc
                // 持续排空合并输出流，避免 64KB 管道缓冲写满导致桌面假死
                val logTail = StringBuilder()
                Thread {
                    runCatching {
                        proc.inputStream.bufferedReader().use { reader ->
                            val buf = CharArray(1024)
                            while (true) {
                                val n = reader.read(buf)
                                if (n <= 0) break
                                synchronized(logTail) {
                                    logTail.append(buf, 0, n)
                                    if (logTail.length > 12_000) logTail.delete(0, logTail.length - 12_000)
                                }
                            }
                        }
                    }
                }.apply { isDaemon = true; name = "aibox-desktop-log"; start() }

                // 等待 noVNC HTTP 就绪（最长 25 秒）
                val deadline = System.currentTimeMillis() + 25_000L
                var ready = false
                while (System.currentTimeMillis() < deadline) {
                    if (myGen != generation.get()) return@withContext Result.failure(InterruptedException("桌面启动已取消"))
                    if (isHttpReady(webPort)) { ready = true; break }
                    if (!proc.isAlive) break
                    kotlinx.coroutines.delay(500)
                }
                if (!ready) {
                    val tail = synchronized(logTail) { logTail.toString().takeLast(900) }
                    runCatching { proc.destroyForcibly() }
                    process = null
                    val msg = buildString {
                        append("桌面服务 25 秒内未就绪（进程存活=${proc.isAlive}）。")
                        if (tail.isNotBlank()) append("\n最近日志：\n").append(tail)
                    }
                    _state.value = _state.value.copy(starting = false, running = false, statusText = "启动失败", lastError = msg)
                    return@withContext Result.failure(IllegalStateException(msg))
                }

                // 等 x11vnc 真正开始监听 VNC 端口再宣告「运行中」。
                // 旧实现只等 websockify 的 HTTP 起来就报运行中：noVNC 页面能打开，
                // 点「連線」却提示「无法连接到服务器」（x11vnc 没起来，websockify 后端 Connection refused）。
                var vncReady = false
                val vncDeadline = System.currentTimeMillis() + 12_000L
                while (System.currentTimeMillis() < vncDeadline) {
                    if (myGen != generation.get()) return@withContext Result.failure(InterruptedException("桌面启动已取消"))
                    if (isPortOpen(vncPort)) { vncReady = true; break }
                    if (!proc.isAlive) break
                    kotlinx.coroutines.delay(300)
                }
                if (!vncReady) {
                    val vncLog = runCatching {
                        runtime.exec("tail -c 600 /tmp/aibox-x11vnc.log 2>/dev/null", timeoutMs = 8_000L, distroId = targetDistro).stdout
                    }.getOrNull().orEmpty().trim()
                    runCatching { proc.destroyForcibly() }
                    process = null
                    val msg = buildString {
                        append("x11vnc 没有监听 127.0.0.1:").append(vncPort)
                        append("（noVNC 页面能开但连不上）。")
                        if (vncLog.isNotBlank()) append("\nx11vnc 日志：\n").append(vncLog)
                    }
                    com.aibox.util.log.LogSystem.error("aibox.linux.desktop", msg)
                    _state.value = _state.value.copy(starting = false, running = false, statusText = "启动失败", lastError = msg)
                    return@withContext Result.failure(IllegalStateException(msg))
                }
                val diag = collectDiagnostics(targetDistro)
                com.aibox.util.log.LogSystem.info("aibox.linux.desktop", "desktop diagnostics:\n$diag")
                _state.value = _state.value.copy(
                    starting = false, running = true,
                    statusText = "桌面运行中（仅本机回环监听，带随机密码保护）",
                    lastError = null,
                    diagnostics = diag
                )
                Result.success(Unit)
            } catch (t: Throwable) {
                runCatching { process?.destroyForcibly() }
                process = null
                val msg = "桌面启动异常：${t.message ?: t.javaClass.simpleName}"
                _state.value = _state.value.copy(starting = false, running = false, statusText = "启动异常", lastError = msg)
                Result.failure(t)
            }
        }
    }

    private val ioScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    fun stop() {
        ioScope.launch { stopFromService() }
        runCatching { LinuxDesktopService.stop(appContext) }
    }

    suspend fun stopFromService() = mutex.withLock {
        generation.incrementAndGet()
        stopInternal(killTracked = true)
    }

    /** 收集桌面进程 / 可见窗口 / 各组件日志摘要，用于定位"能连上但空白"等问题。 */
    private suspend fun collectDiagnostics(distroId: String): String {
        val cmd = """
            echo "== visible windows =="
            (xdotool search --onlyvisible --name '.*' 2>&1 | head -n 20) || true
            echo "== processes =="
            (ps -ef 2>/dev/null | grep -E 'Xvfb|openbox|tint2|chromium|x11vnc|websockify' | grep -v grep) || true
            echo "== openbox.log =="
            tail -n 15 /tmp/aibox-openbox.log 2>/dev/null || true
            echo "== tint2.log =="
            tail -n 15 /tmp/aibox-tint2.log 2>/dev/null || true
            echo "== chromium.log =="
            tail -n 25 /tmp/aibox-chromium.log 2>/dev/null || true
            echo "== x11vnc.log =="
            tail -n 10 /tmp/aibox-x11vnc.log 2>/dev/null || true
        """.trimIndent()
        val r = runCatching { runtime.exec(cmd, timeoutMs = 15_000L, distroId = distroId) }.getOrNull()
        return ((r?.stdout.orEmpty() + "\n" + r?.stderr.orEmpty()).trim()).takeLast(5000)
    }

    private suspend fun stopInternal(killTracked: Boolean) {
        process?.let { p ->
            runCatching { p.destroy() }
            kotlinx.coroutines.withTimeoutOrNull(1500L) {
                while (p.isAlive) kotlinx.coroutines.delay(80)
            }
            if (p.isAlive) runCatching { p.destroyForcibly() }
        }
        process = null
        if (killTracked) {
            val distro = _state.value.distroId
            if (distro.isNotBlank() && runtime.isInstalled(distro)) {
                runCatching {
                    runtime.exec(
                        "pkill -f 'Xvfb :99' 2>/dev/null; pkill -x x11vnc 2>/dev/null; rm -f /tmp/.X99-lock /tmp/.X11-unix/X99; true",
                        timeoutMs = 8_000L, distroId = distro
                    )
                }
            }
        }
        _state.value = _state.value.copy(
            starting = false, running = false, url = "", password = "",
            statusText = "桌面已停止", lastError = null, diagnostics = ""
        )
    }

    private fun buildDesktopScript(webPort: Int, vncPort: Int, pass: String): String =
        """
        #!/bin/sh
        export DISPLAY=:99
        export HOME=/root
        export LANG=C.UTF-8
        export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
        export XDG_RUNTIME_DIR=/tmp/runtime-root
        mkdir -p "${'$'}XDG_RUNTIME_DIR" /root/.vnc /tmp/.X11-unix
        chmod 700 "${'$'}XDG_RUNTIME_DIR" /root/.vnc
        chmod 1777 /tmp/.X11-unix
        rm -f /tmp/.X99-lock /tmp/.X11-unix/X99 2>/dev/null

        rm -f /tmp/aibox-openbox.log /tmp/aibox-tint2.log /tmp/aibox-chromium.log /tmp/aibox-x11vnc.log 2>/dev/null
        Xvfb :99 -screen 0 1280x720x24 -nolisten tcp -extension MIT-SHM -ac &
        # 等 X 真正可接受连接再往下走（只看 socket 文件会抢跑）：优先 xdpyinfo 探测，缺失时退回 socket 检查。
        n=0
        while [ "${'$'}n" -lt 50 ]; do
          if command -v xdpyinfo >/dev/null 2>&1; then
            xdpyinfo -display :99 >/dev/null 2>&1 && break
          else
            [ -S /tmp/.X11-unix/X99 ] && break
          fi
          n=${'$'}((n + 1))
          sleep 0.2
        done
        sleep 0.3

        export NO_AT_BRIDGE=1
        export LIBGL_ALWAYS_SOFTWARE=1
        if command -v openbox >/dev/null 2>&1; then
          openbox >/tmp/aibox-openbox.log 2>&1 &
        fi
        if command -v tint2 >/dev/null 2>&1; then
          tint2 >/tmp/aibox-tint2.log 2>&1 &
        fi
        sleep 0.4

        CHROME="${'$'}(command -v chromium || command -v chromium-browser || true)"
        if [ -n "${'$'}CHROME" ]; then
          # --no-zygote / --ozone-platform=x11：proot 下 zygote 容易崩，显式指定 X11 后端；
          # 用户数据目录放 rootfs 内 /tmp，避免绑定挂载 /workspace 上硬链接/权限问题。
          "${'$'}CHROME" --no-sandbox --no-zygote --disable-setuid-sandbox --disable-dev-shm-usage --disable-gpu --enable-unsafe-swiftshader --ozone-platform=x11 --remote-debugging-port=9222 --remote-allow-origins='*' --user-data-dir=/tmp/aibox-chromium-profile --start-maximized --no-first-run --no-default-browser-check file:///tmp/aibox-home.html >/tmp/aibox-chromium.log 2>&1 &
        fi

        x11vnc -storepasswd "$pass" /root/.vnc/passwd >/dev/null 2>&1
        chmod 600 /root/.vnc/passwd
        # -noshm 必须加：Xvfb 用 -extension MIT-SHM 关掉了 XShm，x11vnc 检测不到 SHM 会直接退出
        # （日志只有 "XShm extension is not available ... Restart with -noshm to override this"），
        # VNC 端口永不监听 → noVNC 页面能开、点「連線」报「无法连接到服务器」。
        x11vnc -display :99 -localhost -rfbport $vncPort -rfbauth /root/.vnc/passwd -forever -shared -noxdamage -noshm -quiet >/tmp/aibox-x11vnc.log 2>&1 &

        if command -v websockify >/dev/null 2>&1; then
          exec websockify --web /usr/share/novnc 127.0.0.1:$webPort 127.0.0.1:$vncPort
        else
          exec python3 -m websockify --web /usr/share/novnc 127.0.0.1:$webPort 127.0.0.1:$vncPort
        fi
        """.trimIndent()

    private fun isHttpReady(port: Int): Boolean {
        if (port <= 0) return false
        return runCatching {
            val req = Request.Builder().url("http://127.0.0.1:$port/vnc.html").head().build()
            http.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /** 端口是否已经能被连上：用来确认 x11vnc 真的开始监听（而不是只看 websockify 的 HTTP）。 */
    private fun isPortOpen(port: Int): Boolean = runCatching {
        java.net.Socket().use { s ->
            s.connect(java.net.InetSocketAddress("127.0.0.1", port), 400)
        }
        true
    }.getOrDefault(false)

    private fun findFreePort(): Int = ServerSocket().use { ss ->
        ss.reuseAddress = true
        ss.bind(InetSocketAddress("127.0.0.1", 0))
        ss.localPort
    }

    private fun randomPassword(len: Int): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        val rnd = SecureRandom()
        return buildString { repeat(len) { append(chars[rnd.nextInt(chars.length)]) } }
    }

    companion object {
        /** Chromium 起始页：DOM 内联单文件，离线可用；避免 about:blank 看起来像"空白桌面"。 */
        private val DESKTOP_HOME_HTML = """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>AIBox Linux 桌面</title>
              <style>
                html,body{margin:0;height:100%;background:#111318;color:#e6e6e6;
                  font-family:system-ui,-apple-system,"Noto Sans CJK SC",sans-serif;}
                .wrap{height:100%;display:flex;align-items:center;justify-content:center;}
                .card{max-width:720px;padding:36px 42px;border-radius:18px;
                  background:#1b1e26;border:1px solid #2c313d;box-shadow:0 12px 40px rgba(0,0,0,.35);}
                h1{margin:0 0 10px;font-size:26px;font-weight:600;letter-spacing:.3px;}
                p{margin:8px 0;color:#aab1bd;font-size:14px;line-height:1.7;}
                code{background:#262b36;padding:2px 6px;border-radius:6px;color:#f0a38c;}
                .links{margin-top:18px;display:flex;flex-wrap:wrap;gap:10px;}
                a{display:inline-block;padding:9px 14px;border-radius:10px;background:#2a3040;
                  color:#f0b3a2;text-decoration:none;font-size:13px;border:1px solid #3a4254;}
                a:hover{background:#333b4e;}
              </style>
            </head>
            <body>
              <div class="wrap"><div class="card">
                <h1>AIBox Linux 桌面</h1>
                <p>这是运行在沙盒 proot 内的 <b>Debian 12 + Xvfb + Openbox + Chromium</b>。
                   Chromium 已开启本机回环 CDP：<code>127.0.0.1:9222</code>（仅设备内可访问）。</p>
                <p>可以用地址栏打开网页；桌面左下/底部的 tint2 面板可启动其它程序（右键桌面也有 Openbox 菜单）。
                   需要帮助时可在 App 的「桌面」页查看「诊断」信息。</p>
                <div class="links">
                  <a href="https://www.bing.com" target="_blank" rel="noopener">Bing</a>
                  <a href="https://duckduckgo.com" target="_blank" rel="noopener">DuckDuckGo</a>
                  <a href="https://example.com" target="_blank" rel="noopener">example.com</a>
                </div>
              </div></div>
            </body>
            </html>
        """.trimIndent()
    }

}
