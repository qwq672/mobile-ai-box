package com.aibox.domain.tool.builtin

import com.aibox.domain.skill.SkillManager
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

/** 按需读取 Skill 完整手册或附带文件（BASIC 只读，自动执行）。 */
class SkillLoadTool(private val manager: SkillManager) : Tool {
    override val id: String = "skill_load"
    override val displayName: String = "读取技能手册"
    override val description: String = "按名称读取已安装技能（Skill）的完整操作手册，或读取该技能目录内的附带脚本/参考文件内容。"
    override val category: ToolCategory = ToolCategory.BASIC
    override val icon: String = "§"

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = listOf(
            ParamSpec(name = "name", type = ParamType.STRING, description = "技能名称或 slug（取自系统提示里的可用技能索引）")
        ),
        optional = listOf(
            ParamSpec(name = "path", type = ParamType.STRING, description = "可选：技能目录内相对文件路径，如 scripts/extract_pdf.py 或 references/style.md；留空则返回 SKILL.md 正文与文件清单", default = "")
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val name = (params["name"] as? String)?.trim().orEmpty()
        val relPath = (params["path"] as? String)?.trim().orEmpty()
        val skill = manager.findSkill(name)
        if (skill == null) {
            val avail = manager.skills.value.filter { it.enabled }.joinToString(", ") { it.name }
            return@withContext Outcome.Success(
                ToolResult(
                    success = false, output = "", error = "未找到技能「$name」。当前可用技能：$avail",
                    executionTimeMs = System.currentTimeMillis() - start
                )
            )
        }

        val skillDir = manager.dirOf(skill.slug)
        if (relPath.isNotEmpty()) {
            val f = manager.resolveSkillFile(skill.slug, relPath)
                ?: return@withContext Outcome.Success(
                    ToolResult(
                        success = false, output = "",
                        error = "文件不存在或路径越界：$relPath（可用附带文件：${skill.bundledFiles.joinToString(", ")}）",
                        executionTimeMs = System.currentTimeMillis() - start
                    )
                )
            if (f.length() > 512 * 1024) {
                return@withContext Outcome.Success(
                    ToolResult(success = false, output = "", error = "文件过大（超过 512KB），请用 linux_exec 分段读取", executionTimeMs = System.currentTimeMillis() - start)
                )
            }
            val text = runCatching { f.readText(Charsets.UTF_8) }.getOrElse {
                return@withContext Outcome.Success(
                    ToolResult(success = false, output = "", error = "文件不是可读文本：${it.message}", executionTimeMs = System.currentTimeMillis() - start)
                )
            }
            val containerPath = "/skills/${skill.slug}/$relPath"
            return@withContext Outcome.Success(
                ToolResult(
                    success = true,
                    output = "文件：$containerPath\n```text\n$text\n```",
                    executionTimeMs = System.currentTimeMillis() - start
                )
            )
        }

        val filesSection = if (skill.bundledFiles.size > 1) {
            buildString {
                append("\n\n附带文件清单（可用 path 参数读取内容，或在 Linux 容器内通过 /skills/").append(skill.slug).append("/ 路径访问）：\n")
                skill.bundledFiles.filter { it != "SKILL.md" }.forEach { rel ->
                    append("- /skills/").append(skill.slug).append("/").append(rel).append('\n')
                }
            }
        } else ""

        val runHint = "\n\n[运行提示] 脚本在 Linux 容器内路径为 /skills/${skill.slug}/...，可用 linux_exec 调用（如 `python3 /skills/${skill.slug}/scripts/xxx.py 参数`）；" +
            "上传文件在 /workspace/uploads/，产物写到 /workspace/outputs/。若技能目录尚未同步到容器 /skills，也可直接用 path 参数读源码后用 file_write 保存到工作区执行。"

        Outcome.Success(
            ToolResult(
                success = true,
                output = "# 技能：${skill.name}\n\n${skill.body}$filesSection$runHint",
                executionTimeMs = System.currentTimeMillis() - start
            )
        )
    }
}
