package com.aibox.domain.tool.builtin

import com.aibox.domain.linux.LinuxRuntimeProvider
import com.aibox.domain.linux.ProotLinuxRuntime
import com.aibox.domain.tool.ParamSpec
import com.aibox.domain.tool.ParamType
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolCategory
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolParameterSchema
import com.aibox.domain.tool.ToolResult
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 内置真实 Linux / Shell 执行工具（不再依赖 GitHub 仓库 checkout，也不再用纯 Kotlin 假 shell 冒充）。 */
class LinuxExecTool(private val runtime: ProotLinuxRuntime) : Tool {
    override val id: String = "linux_exec"
    override val displayName: String = "Linux 终端执行"
    override val description: String =
        "在工作区（挂载于 Linux 容器内 /workspace）执行真实 shell 命令。已安装 Alpine/Debian 底座时走 proot 容器；" +
            "未安装底座时自动用 Android 宿主 /system/bin/sh（toybox）执行。" +
            "用户上传的文件位于 uploads/，生成产物建议写入 outputs/。命令支持管道、重定向与脚本，超时强杀。"
    override val category: ToolCategory = ToolCategory.ADVANCED
    override val icon: String = "▮"

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = listOf(
            ParamSpec(name = "command", type = ParamType.STRING, description = "要执行的 shell 命令，例如 ls -la uploads 或 python3 script.py")
        ),
        optional = listOf(
            ParamSpec(name = "cwd", type = ParamType.STRING, description = "工作区内相对工作目录（默认工作区根目录 /workspace，如 uploads）", default = ""),
            ParamSpec(name = "timeout_ms", type = ParamType.INTEGER, description = "超时毫秒数，默认 60000，范围 1000~300000", default = 60_000)
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val command = (params["command"] as? String)?.trim().orEmpty()
        if (command.isBlank()) {
            return@withContext Outcome.Success(ToolResult(success = false, output = "", error = "缺少 command 参数", executionTimeMs = 0))
        }
        val cwd = (params["cwd"] as? String)?.trim().orEmpty()
        val timeoutMs = (params["timeout_ms"] as? Number)?.toLong()
            ?: (params["timeout_ms"] as? String)?.toLongOrNull() ?: 60_000L

        val r = runtime.exec(command, cwd, timeoutMs.coerceIn(1_000L, 300_000L))
        val out = buildString {
            append("[运行环境] ").append(r.modeLabel)
            append("  [退出码] ").append(r.exitCode)
            append("  [耗时] ").append(r.elapsedMs).append("ms\n")
            if (r.timedOut) append("[超时已强制终止]\n")
            if (r.stdout.isNotBlank()) append(r.stdout.trimEnd()).append('\n')
            if (r.stderr.isNotBlank()) append("[stderr]\n").append(r.stderr.trimEnd().take(6000)).append('\n')
        }.trim()
        Outcome.Success(
            ToolResult(
                success = r.success,
                output = out.take(16_000),
                error = if (r.success) null else (if (r.stderr.isNotBlank()) r.stderr.trim().take(800) else "命令退出码 ${r.exitCode}"),
                executionTimeMs = System.currentTimeMillis() - start
            )
        )
    }
}

/** 列出工作区目录内容（BASIC 只读，默认开启，让模型能发现 uploads/ 里的用户上传文件）。 */
class WorkspaceListTool(private val ws: com.aibox.domain.linux.LinuxWorkspaceManager) : Tool {
    override val id: String = "workspace_list"
    override val displayName: String = "列出工作区文件"
    override val description: String =
        "列出工作区指定相对目录下的文件与子目录（默认根目录）。用户上传的文件统一在 uploads/ 下，AI 生成文件建议在 outputs/。"
    override val category: ToolCategory = ToolCategory.BASIC
    override val icon: String = "▤"

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = emptyList(),
        optional = listOf(
            ParamSpec(name = "path", type = ParamType.STRING, description = "工作区相对路径，默认空串表示根目录", default = "")
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val rel = (params["path"] as? String)?.trim().orEmpty()
        val dir = ws.resolveSafe(rel)
        if (dir == null || !dir.exists() || !dir.isDirectory) {
            return@withContext Outcome.Success(
                ToolResult(success = false, output = "", error = "目录不存在或不在工作区内：${rel.ifBlank { "/" }}", executionTimeMs = System.currentTimeMillis() - start)
            )
        }
        val children = ws.listChildren(rel).orEmpty()
        val text = if (children.isEmpty()) {
            "（目录为空：${rel.ifBlank { "/" }}；用户上传文件会在 uploads/ 下出现）"
        } else {
            buildString {
                append("工作区目录 ${rel.ifBlank { "/" }}（共 ${children.size} 项）：\n")
                children.forEach { f ->
                    if (f.isDirectory) append("[目录] ${f.name}/\n")
                    else append("[文件] ${f.name}（${humanBytes(f.length())}）\n")
                }
                append("\n提示：可用 linux_exec 读取/处理文件（如 cat、python3），文本文件也可直接用 file_read。")
            }
        }
        Outcome.Success(ToolResult(success = true, output = text, executionTimeMs = System.currentTimeMillis() - start))
    }

    private fun humanBytes(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> "%.1f KB".format(n / 1024.0)
        else -> "%.2f MB".format(n / 1048576.0)
    }
}
