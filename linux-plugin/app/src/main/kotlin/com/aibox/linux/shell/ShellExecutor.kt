package com.aibox.linux.shell

import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 终端命令执行抽象。
 *
 * 这一层是「底座可替换点」：
 *  - [AndroidShellExecutor]：当前实现，直接在 App 私有目录用 /system/bin/sh 执行，
 *    用于实验骨架跑通 UI 与通用接口连通性。
 *  - 下一步可换 [ProotShellExecutor]：在 Debian rootfs + proot 里执行，
 *    带 capability 授权 / 工作区挂载 / 审计日志（见决策文档 §6.1 两个能力域）。
 *
 * 契约：执行结果统一封装，不向调用方抛异常；超时/失败都落到 [ExecResult]。
 */
interface ShellExecutor {
    /** 在 [cwd] 目录下执行一条命令，超时 [timeoutMs] 毫秒。 */
    fun exec(command: String, cwd: String? = null, timeoutMs: Long = 15_000): ExecResult

    /** 当前执行环境描述（用于 UI 顶部状态与 runtimeInfo）。 */
    fun describe(): String
}

data class ExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val elapsedMs: Long
) {
    val ok: Boolean get() = exitCode == 0
}

/**
 * 最小可用实现：/system/bin/sh -c。
 * 注意：这不是完整 Linux 终端（无 proot / 无 Debian userland），
 * 仅用于验证「插件自包含 UI + 通用接口接入」这条架构路径。
 */
class AndroidShellExecutor(
    private val homeDir: String
) : ShellExecutor {

    override fun describe(): String = "Android /system/bin/sh (proot 未接入)"

    override fun exec(command: String, cwd: String?, timeoutMs: Long): ExecResult {
        val started = System.currentTimeMillis()
        return try {
            val workDir = cwd?.takeIf { it.isNotBlank() } ?: homeDir
            val process = ProcessBuilder("/system/bin/sh", "-c", command)
                .directory(java.io.File(workDir))
                .redirectErrorStream(false)
                .start()

            val stdout = readAll(process.inputStream)
            val stderr = readAll(process.errorStream)

            val done = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!done) {
                process.destroyForcibly()
                return ExecResult(
                    exitCode = -1,
                    stdout = stdout,
                    stderr = stderr + "\n[超时: ${timeoutMs}ms 已强制终止]",
                    elapsedMs = System.currentTimeMillis() - started
                )
            }

            ExecResult(
                exitCode = process.exitValue(),
                stdout = stdout,
                stderr = stderr,
                elapsedMs = System.currentTimeMillis() - started
            )
        } catch (t: Throwable) {
            ExecResult(
                exitCode = -99,
                stdout = "",
                stderr = "执行失败: ${t.message ?: t::class.java.simpleName}",
                elapsedMs = System.currentTimeMillis() - started
            )
        }
    }

    private fun readAll(stream: java.io.InputStream): String {
        val sb = StringBuilder()
        BufferedReader(InputStreamReader(stream)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
        }
        return sb.toString()
    }
}
