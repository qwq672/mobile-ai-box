package com.aibox.domain.tool.builtin.github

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

/**
 * 迷你 shell（受限命令解释器）。
 *
 * **不是真 shell**：不调用 Runtime.exec / ProcessBuilder，不启任何进程，
 * 完全用 Kotlin 在迷你工作区内解释白名单命令。这是"迷你工作区"计划里的
 * "受限、确定性、可丢弃"运行时——比 proot 轻得多，也安全得多。
 *
 * 命令分两级：
 * - 只读（pwd/ls/cat/tree/grep/find/git status/git log 本地索引）→ BASIC
 * - 写（write/append/mkdir/rm）→ 单工具粒度上仍归本工具的 category。
 *   因现有确认闸门是工具级，本工具整体设为 ADVANCED（含写能力），
 *   纯只读查询可用 GitHubTool 的只读 action 替代，避免每次确认。
 *
 * 路径全程限制在 workspace root 内，防 `..` 穿越（对齐 §14.3 不可信输入防线）。
 */
class ShellTool(private val workspace: WorkspaceManager) : Tool {
    override val id: String = "shell"
    override val displayName: String = "迷你 Shell"
    override val description: String =
        "在 GitHub 仓库的本地工作区里执行受限命令：pwd/ls/tree/cat/grep/find/status/write/append/mkdir/rm/help。" +
        "不是真 shell、不启动进程，只能访问已 checkout 的工作区目录。写操作会修改本地副本，需另行提交才生效到远端。"
    override val category: ToolCategory = ToolCategory.ADVANCED
    override val icon: String = "▮"

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = listOf(
            ParamSpec(name = "command", type = ParamType.STRING,
                description = "命令字符串，如 'ls', 'cat README.md', 'grep TODO', 'status', 'write a.txt Hello'"),
            ParamSpec(name = "owner", type = ParamType.STRING, description = "仓库所有者"),
            ParamSpec(name = "repo", type = ParamType.STRING, description = "仓库名")
        ),
        optional = listOf(
            ParamSpec(name = "session_id", type = ParamType.STRING, description = "会话 ID，默认 default", default = "default")
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val cmd = (params["command"] as? String)?.trim().orEmpty()
        val owner = (params["owner"] as? String)?.trim().orEmpty()
        val repo = (params["repo"] as? String)?.trim().orEmpty()
        val sessionId = (params["session_id"] as? String)?.trim()?.ifBlank { "default" } ?: "default"

        if (cmd.isEmpty() || owner.isEmpty() || repo.isEmpty()) {
            return@withContext Outcome.Success(ToolResult(false, "", error = "缺少 command/owner/repo", executionTimeMs = elapsed(startMs)))
        }
        val root = workspace.workspaceRoot(sessionId, owner, repo)
        if (!root.exists() || !File(root, ".aibox-index.json").exists()) {
            return@withContext Outcome.Success(ToolResult(false, "",
                error = "工作区未 checkout。请先用 GitHub 工具 checkout $owner/$repo", executionTimeMs = elapsed(startMs)))
        }

        try {
            val (output, ok) = interpret(cmd, root, owner, repo, sessionId)
            Outcome.Success(ToolResult(
                success = ok,
                output = output,
                executionTimeMs = elapsed(startMs)
            ))
        } catch (e: Throwable) {
            Outcome.Success(ToolResult(false, "", error = "shell 异常：${e.message}", executionTimeMs = elapsed(startMs)))
        }
    }

    /** 解析命令：按空格切（支持引号内空格的简单处理）。 */
    private suspend fun interpret(cmd: String, root: File, owner: String, repo: String, sessionId: String): Pair<String, Boolean> {
        val parts = tokenize(cmd)
        if (parts.isEmpty()) return "（空命令）" to true
        val head = parts[0].lowercase()
        return when (head) {
            "help", "?" -> HELP to true
            "pwd" -> root.absolutePath to true
            "ls", "dir" -> ls(root, parts.getOrNull(1))
            "tree" -> tree(root, parts.getOrNull(1), (parts.getOrNull(2)?.toIntOrNull() ?: 3).coerceIn(1, 8))
            "cat" -> cat(root, parts.getOrNull(1))
            "grep" -> grep(root, parts.getOrNull(1))
            "find" -> find(root, parts.getOrNull(1))
            "status", "git" -> statusCommand(parts, root, owner, repo, sessionId)
            "write" -> write(root, parts.getOrNull(1), parts.drop(2).joinToString(" "))
            "append" -> append(root, parts.getOrNull(1), parts.drop(2).joinToString(" "))
            "mkdir" -> mkdir(root, parts.getOrNull(1))
            "rm" -> rm(root, parts.getOrNull(1))
            else -> "未知命令：$head（输入 help 查看支持的命令）" to false
        }
    }

    private fun ls(root: File, arg: String?): Pair<String, Boolean> {
        val dir = resolve(root, arg) ?: return "非法路径：$arg" to false
        if (!dir.exists() || !dir.isDirectory) return "不是目录：$arg" to false
        val entries = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name })) ?: emptyList()
        if (entries.isEmpty()) return "（空目录）" to true
        return entries.joinToString("\n") { if (it.isDirectory) "${it.name}/" else it.name } to true
    }

    private fun tree(root: File, arg: String?, maxDepth: Int): Pair<String, Boolean> {
        val dir = resolve(root, arg) ?: return "非法路径：$arg" to false
        if (!dir.exists()) return "路径不存在：$arg" to false
        val sb = StringBuilder(dir.name + "/")
        val baseDepth = dir.toPath().nameCount
        dir.walkTopDown().maxDepth(maxDepth).forEach { f ->
            if (f == dir) return@forEach
            val depth = f.toPath().nameCount - baseDepth
            val indent = "  ".repeat(depth)
            val name = f.name + if (f.isDirectory) "/" else ""
            if (sb.lines().count() < 200) sb.appendLine().append(indent).append(name)
        }
        return sb.toString() to true
    }

    private fun cat(root: File, arg: String?): Pair<String, Boolean> {
        if (arg.isNullOrBlank()) return "用法：cat <path>" to false
        val f = resolve(root, arg) ?: return "非法路径：$arg" to false
        if (!f.exists() || !f.isFile) return "文件不存在：$arg" to false
        val text = f.readText(Charsets.UTF_8)
        return (if (text.length > MAX_CAT) text.take(MAX_CAT) + "\n…（截断 ${text.length} 字符）" else text) to true
    }

    private fun grep(root: File, arg: String?): Pair<String, Boolean> {
        if (arg.isNullOrBlank()) return "用法：grep <关键词>" to false
        val kw = arg
        val sb = StringBuilder()
        var hits = 0
        root.walkTopDown().filter { it.isFile && it.name != ".aibox-index.json" && it.length() < 1024 * 1024 }.forEach { f ->
            f.readLines(Charsets.UTF_8).forEachIndexed { i, line ->
                if (line.contains(kw, ignoreCase = true)) {
                    val rel = f.relativeTo(root).path
                    if (sb.lines().count() < 100) sb.appendLine("$rel:${i + 1}: ${line.take(160)}")
                    hits++
                }
            }
        }
        return (if (hits == 0) "无匹配" else sb.toString().trim()) to true
    }

    private fun find(root: File, arg: String?): Pair<String, Boolean> {
        val kw = arg.orEmpty()
        val files: List<String> = root.walkTopDown().filter { it.isFile && (kw.isEmpty() || it.name.contains(kw, ignoreCase = true)) }
            .map { it.relativeTo(root).path.replace(File.separatorChar, '/') }.toList().sorted()
        return (if (files.isEmpty()) "无匹配" else files.joinToString("\n")) to true
    }

    private suspend fun statusCommand(parts: List<String>, root: File, owner: String, repo: String, sessionId: String): Pair<String, Boolean> {
        // git status / status
        val sub = if (parts[0].lowercase() == "git") parts.getOrNull(1)?.lowercase() ?: "status" else "status"
        return when (sub) {
            "status" -> {
                val r = workspace.status(sessionId, owner, repo)
                when (r) {
                    is Outcome.Success -> (if (r.value.isClean()) "工作区干净（无本地变更）" else r.value.summary()) to true
                    is Outcome.Failure -> r.reason to false
                }
            }
            "log" -> "（迷你工作区不含 git 历史；远端提交记录请用 GitHub 工具 ci/issues action 或后续 commit log）" to true
            else -> "git 支持：status / log（迷你工作区非完整 git）" to false
        }
    }

    private fun write(root: File, arg: String?, content: String): Pair<String, Boolean> {
        if (arg.isNullOrBlank()) return "用法：write <path> <content>" to false
        val f = resolve(root, arg) ?: return "非法路径：$arg" to false
        f.parentFile?.mkdirs()
        f.writeText(content)
        return "已写入 $arg（${content.length} 字符）" to true
    }

    private fun append(root: File, arg: String?, content: String): Pair<String, Boolean> {
        if (arg.isNullOrBlank()) return "用法：append <path> <content>" to false
        val f = resolve(root, arg) ?: return "非法路径：$arg" to false
        f.parentFile?.mkdirs()
        f.appendText(content)
        return "已追加 $arg（${content.length} 字符）" to true
    }

    private fun mkdir(root: File, arg: String?): Pair<String, Boolean> {
        if (arg.isNullOrBlank()) return "用法：mkdir <path>" to false
        val f = resolve(root, arg) ?: return "非法路径：$arg" to false
        return if (f.mkdirs()) "已创建 $arg/" to true else "创建失败（可能已存在）：$arg" to false
    }

    private fun rm(root: File, arg: String?): Pair<String, Boolean> {
        if (arg.isNullOrBlank()) return "用法：rm <path>" to false
        val f = resolve(root, arg) ?: return "非法路径：$arg" to false
        if (f == root) return "拒绝删除工作区根目录" to false
        return if (f.deleteRecursively()) "已删除 $arg" to true else "删除失败：$arg" to false
    }

    private fun resolve(root: File, rel: String?): File? {
        if (rel.isNullOrBlank() || rel == "." || rel == "/") return root
        if (rel.contains("..") || rel.startsWith("/") || rel.startsWith("\\")) return null
        val f = File(root, rel).canonicalFile
        val r = root.canonicalFile
        return if (f.path == r.path || f.path.startsWith(r.path + File.separator)) f else null
    }

    /** 简单分词：支持双引号包裹含空格的参数。 */
    private fun tokenize(cmd: String): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuote = false
        for (c in cmd) {
            when {
                c == '"' -> inQuote = !inQuote
                c.isWhitespace() && !inQuote -> {
                    if (sb.isNotEmpty()) { result.add(sb.toString()); sb.clear() }
                }
                else -> sb.append(c)
            }
        }
        if (sb.isNotEmpty()) result.add(sb.toString())
        return result
    }

    private fun elapsed(startMs: Long) = System.currentTimeMillis() - startMs

    companion object {
        private const val MAX_CAT = 20000
        private const val HELP = """支持的命令（迷你 shell，仅工作区内）：
  pwd                    显示当前工作区根目录
  ls [path]              列目录
  tree [path] [depth]    树状列目录（depth 1-8）
  cat <path>             查看文件内容（截断 20000 字符）
  grep <关键词>           全文搜索
  find [关键词]           按文件名查找
  status / git status    查看本地变更（对照 checkout 索引）
  write <path> <内容>     写文件（本地，需提交才生效到远端）
  append <path> <内容>    追加文件
  mkdir <path>           建目录
  rm <path>              删文件/目录
  help                   本帮助

注意：不是真 shell，不启动进程；写操作只改本地副本。"""
    }
}
