package com.aibox.linux.sandbox

import com.aibox.linux.shell.ExecResult
import com.aibox.linux.shell.ShellExecutor
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 完整 Linux 终端执行器：在 Debian rootfs + Termux proot 内执行命令。
 *
 * 替换实验骨架里的 AndroidShellExecutor（/system/bin/sh），实现 ShellExecutor 抽象。
 * 两个能力域中仅 TERMINAL/HUMAN 可调用；BROWSER 域拿不到 exec 能力（§6.1 护栏 1）。
 */
class ProotExecutor(
    private val layout: SandboxConfig.Layout,
    private val capabilities: CapabilityManager,
    private val actor: CapabilityManager.Actor = CapabilityManager.Actor.AI
) : ShellExecutor {

    private val domain = CapabilityManager.Domain.TERMINAL

    override fun describe(): String =
        if (useProot()) "Debian bookworm arm64 + proot (${layout.rootfs.absolutePath})"
        else "Android 宿主 /system/bin/sh 兜底（未安装 Debian 底座）"

    private fun useProot(): Boolean = layout.installedMarker.exists() && layout.prootBinary.isFile

    /** 清理 Android 宿主环境对 proot 的干扰项（Termux-exec 的 LD_PRELOAD 冲突）。 */
    private fun baseEnvironment(): MutableMap<String, String> {
        val env = LinkedHashMap<String, String>()
        System.getenv().forEach { (k, v) -> if (k != "LD_PRELOAD") env[k] = v }
        env["PROOT_LOADER"] = layout.prootLoader.absolutePath
        env["PROOT_TMP_DIR"] = layout.tmp.absolutePath
        env["LD_LIBRARY_PATH"] = listOf(layout.lib.absolutePath, env["LD_LIBRARY_PATH"])
            .filterNotNull().joinToString(":")
        env["HOME"] = "/root"
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["TERM"] = "xterm-256color"
        env["LANG"] = "C.UTF-8"
        return env
    }

    /** 构建 proot 参数。--kill-on-exit 保证停止会话时连带清理 Xvfb/Chromium 子进程。 */
    fun buildCommand(shellCommand: String, cwdInside: String = "/workspace"): List<String> = listOf(
        layout.prootBinary.absolutePath,
        "--link2symlink",
        "--kill-on-exit",
        "-0",
        "-r", layout.rootfs.absolutePath,
        "-b", "/dev",
        "-b", "/proc",
        "-b", "/sys",
        "-b", "${layout.workspace.absolutePath}:/workspace",
        "-w", cwdInside,
        "/bin/sh", "-c", shellCommand
    )

    fun environment(): Map<String, String> = baseEnvironment()

    override fun exec(command: String, cwd: String?, timeoutMs: Long): ExecResult =
        execAs(command, actor, cwd, timeoutMs)

    /** 以指定 actor 执行：UI 里人敲命令记 HUMAN，AI 工具调用记 AI（§6.1 审计要区分）。 */
    fun execAs(
        command: String,
        execActor: CapabilityManager.Actor,
        cwd: String? = null,
        timeoutMs: Long = SandboxConfig.DEFAULT_COMMAND_TIMEOUT_MS
    ): ExecResult {
        // 显式授权 + 审计链（§6.1 护栏 2）
        val token = capabilities.issueExecToken(domain, execActor, command)
            ?: return ExecResult(-11, "", "能力域拒绝了 exec 授权", 0)
        if (capabilities.consume(token.value) != token) {
            return ExecResult(-12, "", "能力凭证无效或已过期", 0)
        }

        layout.workspace.mkdirs()
        layout.tmp.mkdirs()
        val prootMode = useProot()
        val started = System.currentTimeMillis()
        val safeTimeout = timeoutMs.coerceIn(1_000L, 1_200_000L)

        // cwd 相对 workspace 解析；容器内必须映射为 /workspace/<rel>（修复旧版漏掉 /workspace 前缀）
        val hostCwd: File = (cwd?.takeIf { it.isNotBlank() }?.let { layout.resolveAllowed(it) })
            ?.takeIf { it.isDirectory || !it.exists() } ?: layout.workspace
        val rel = hostCwd.absolutePath.removePrefix(layout.workspace.absolutePath).trimStart('/')
        val cwdInside = if (rel.isEmpty()) "/workspace" else "/workspace/$rel"

        return try {
            val pb: ProcessBuilder
            if (prootMode) {
                pb = ProcessBuilder(buildCommand(command, cwdInside))
                pb.environment().clear()
                pb.environment().putAll(baseEnvironment())
            } else {
                // 未安装底座时用宿主 toybox sh 兜底，工作目录仍锁死在模块 workspace 内
                pb = ProcessBuilder("/system/bin/sh", "-c", command)
                pb.environment().clear()
                pb.environment()["HOME"] = hostCwd.absolutePath
                pb.environment()["PATH"] = "/system/bin:/system/xbin"
                pb.environment()["TERM"] = "xterm-256color"
                pb.environment()["LANG"] = "C.UTF-8"
            }
            pb.directory(hostCwd)
            pb.redirectErrorStream(false)
            val process = pb.start()

            // 并发排空 stdout / stderr，防止任一管道写满导致进程卡死；持续读到底但只保留上限字符
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val tOut = Thread { drainInto(process.inputStream, outBuf) }.apply { isDaemon = true; start() }
            val tErr = Thread { drainInto(process.errorStream, errBuf) }.apply { isDaemon = true; start() }

            val finished = process.waitFor(safeTimeout, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(3, TimeUnit.SECONDS)
            }
            // 给流排空线程少量时间读完尾部缓冲；若后台孙进程仍占着 fd，守护线程不阻塞退出
            tOut.join(2_000L)
            tErr.join(2_000L)
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }

            val elapsed = System.currentTimeMillis() - started
            val modeLabel = if (prootMode) "debian-proot" else "android-sh-fallback"
            val errOut = buildString {
                if (errBuf.isNotBlank()) append(errBuf.trimEnd())
                if (!finished) {
                    if (isNotEmpty()) append('\n')
                    append("[超时 ${safeTimeout}ms，已强制终止]")
                }
            }
            val result = if (!finished) {
                ExecResult(-1, outBuf.toString(), errOut, elapsed)
            } else {
                ExecResult(process.exitValue(), outBuf.toString(), errOut, elapsed)
            }
            capabilities.audit(execActor, domain, "exec", "[$modeLabel] $command", result.exitCode)
            result
        } catch (t: Throwable) {
            val result = ExecResult(-99, "", "执行失败: ${t.message ?: t::class.java.simpleName}",
                System.currentTimeMillis() - started)
            capabilities.audit(execActor, domain, "exec_error", command, result.exitCode)
            result
        }
    }

    /** 长驻进程启动（桌面会话用），返回 Process，不在此处等待。 */
    fun startLongRunning(
        command: String,
        cwdInside: String = "/workspace",
        extraEnv: Map<String, String> = emptyMap()
    ): Process {
        val pb = ProcessBuilder(buildCommand(command, cwdInside))
        pb.environment().clear()
        pb.environment().putAll(baseEnvironment())
        pb.environment().putAll(extraEnv)
        pb.directory(layout.workspace)
        return pb.start()
    }

    private fun drainInto(stream: java.io.InputStream, sb: StringBuilder, maxChars: Int = 262_144) {
        runCatching {
            stream.bufferedReader().use { reader ->
                val buf = CharArray(8192)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    if (sb.length < maxChars) {
                        val keep = minOf(n, maxChars - sb.length)
                        synchronized(sb) { sb.append(buf, 0, keep) }
                    }
                }
            }
        }
    }
}
