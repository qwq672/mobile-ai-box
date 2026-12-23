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
        "Debian bookworm arm64 + proot (${layout.rootfs.absolutePath})"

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
        if (!layout.installedMarker.exists()) {
            return ExecResult(-10, "", "沙盒底座未安装，请先下载 rootfs", 0)
        }
        // 显式授权 + 审计链（§6.1 护栏 2）
        val token = capabilities.issueExecToken(domain, execActor, command)
            ?: return ExecResult(-11, "", "能力域拒绝了 exec 授权", 0)
        if (capabilities.consume(token.value) != token) {
            return ExecResult(-12, "", "能力凭证无效或已过期", 0)
        }

        val started = System.currentTimeMillis()
        // cwd 只允许落在 workspace 内；其他路径回退到 /workspace
        val cwdInside = cwd?.let { layout.resolveAllowed(it)?.absolutePath }
            ?.let { "/" + it.removePrefix(layout.workspace.absolutePath).trimStart('/') }
            ?.takeIf { it != "/" } ?: "/workspace"

        return try {
            val pb = ProcessBuilder(buildCommand(command, cwdInside))
            pb.environment().clear()
            pb.environment().putAll(baseEnvironment())
            pb.directory(layout.workspace)
            val process = pb.start()

            val stdout = readAll(process.inputStream)
            val stderr = readAll(process.errorStream)
            val done = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            val elapsed = System.currentTimeMillis() - started
            val result = if (!done) {
                process.destroyForcibly()
                ExecResult(-1, stdout, stderr + "\n[超时 ${timeoutMs}ms，已强制终止]", elapsed)
            } else {
                ExecResult(process.exitValue(), stdout, stderr, elapsed)
            }
            capabilities.audit(execActor, domain, "exec", command, result.exitCode)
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

    private fun readAll(stream: java.io.InputStream): String =
        stream.bufferedReader().use { reader ->
            val sb = StringBuilder()
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
            sb.toString()
        }
}
