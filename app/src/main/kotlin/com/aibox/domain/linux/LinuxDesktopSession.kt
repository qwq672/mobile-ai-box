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
                statusText = "正在检查桌面组件…", lastError = null
            )

            val pre = runtime.exec(
                "command -v Xvfb >/dev/null 2>&1 && command -v x11vnc >/dev/null 2>&1 && [ -f /usr/share/novnc/vnc.html ]",
                timeoutMs = 20_000L, distroId = targetDistro
            )
            if (pre.exitCode != 0) {
                val msg = "桌面组件尚未安装完整（需要 Xvfb / x11vnc / noVNC）。请到「组件中心」安装「轻桌面环境 + 远程画面」后再启动。"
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
                _state.value = _state.value.copy(
                    starting = false, running = true, statusText = "桌面运行中（仅本机回环监听，带随机密码保护）", lastError = null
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
            statusText = "桌面已停止", lastError = null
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

        Xvfb :99 -screen 0 1280x720x24 -nolisten tcp -extension MIT-SHM -ac &
        # 等 X socket 真正出现再往下走：固定 sleep 2 在慢设备上会让 x11vnc 抢跑失败。
        for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25 26 27 28 29 30; do
          [ -S /tmp/.X11-unix/X99 ] && break
          sleep 0.2
        done
        sleep 0.3

        if command -v openbox >/dev/null 2>&1; then
          openbox >/tmp/aibox-openbox.log 2>&1 &
        fi
        if command -v tint2 >/dev/null 2>&1; then
          tint2 >/tmp/aibox-tint2.log 2>&1 &
        fi

        CHROME="${'$'}(command -v chromium || command -v chromium-browser || true)"
        if [ -n "${'$'}CHROME" ]; then
          "${'$'}CHROME" --no-sandbox --disable-dev-shm-usage --disable-gpu --enable-unsafe-swiftshader --remote-debugging-port=9222 --remote-allow-origins='*' --user-data-dir=/workspace/.browser-profile --window-size=1280,720 --no-first-run --no-default-browser-check about:blank >/tmp/aibox-chromium.log 2>&1 &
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

}
