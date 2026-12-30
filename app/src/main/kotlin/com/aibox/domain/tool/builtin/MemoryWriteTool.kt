package com.aibox.domain.tool.builtin

import com.aibox.AIBoxApp
import com.aibox.data.db.AppDatabase
import com.aibox.data.db.MemoryEntryEntity
import com.aibox.domain.tool.ParamSpec
import com.aibox.domain.tool.ParamType
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolCategory
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolParameterSchema
import com.aibox.domain.tool.ToolResult
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome

/**
 * 写入 / 删除总记忆（scope = GLOBAL）的内置工具。
 *
 * 工具本身只写全局库；模型能不能看见并调用本工具由调用方控制：
 * - 普通助手 / Agent：受设置「允许自动写入总记忆」控制；
 * - 角色扮演：仅当该角色开启「能否写入总记忆」开关时才会注入本工具 schema。
 */
class MemoryWriteTool : Tool {
    override val id: String = "memory_write"
    override val displayName: String = "写入总记忆"
    override val description: String =
        "把关于用户偏好、雷点或重要事实的长期记忆写入全局总记忆（跨会话生效）。仅用于确实值得长期记住的事实，不要写临时闲聊或剧本台词。"
    override val category: ToolCategory = ToolCategory.BASIC
    override val icon: String = "@drawable/ic_proc_spark"

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = listOf(
            ParamSpec(
                name = "content",
                type = ParamType.STRING,
                description = "要记住的事实内容，用一句精炼中文陈述（50 字内最佳）"
            )
        ),
        optional = listOf(
            ParamSpec(
                name = "category",
                type = ParamType.STRING,
                description = "分类标签，如 偏好 / 雷点 / 事实 / 习惯，默认「偏好」",
                default = "偏好"
            )
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> {
        return try {
            val content = (params["content"] as? String).orEmpty().trim().take(240)
            if (content.isBlank()) return Outcome.Failure("content 不能为空")
            val category = (params["category"] as? String).orEmpty().trim().ifBlank { "偏好" }.take(16)
            val dao = AppDatabase.get(AIBoxApp.instance).memoryEntryDao()
            val existing = dao.getEnabledGlobal()
            val dup = existing.firstOrNull { it.content == content || (it.category == category && it.content.length > 8 && content.contains(it.content)) }
            if (dup != null) {
                return Outcome.Success(ToolResult(success = true, output = "总记忆中已有等价记录，未重复写入：${dup.content}"))
            }
            val count = existing.size
            if (count >= 200) return Outcome.Failure("总记忆条目已达 200 条上限，请让用户在「设置 → 总记忆」中清理后再写入")
            dao.upsert(
                MemoryEntryEntity(
                    scope = "GLOBAL",
                    characterId = null,
                    category = category,
                    content = content,
                    pinned = true,
                    enabled = true,
                    sourceLabel = "模型自动写入 · 总记忆"
                )
            )
            LogSystem.info("aibox.memory", "memory_write saved category=$category len=${content.length}")
            Outcome.Success(ToolResult(success = true, output = "已保存到总记忆（常驻）：[$category] $content"))
        } catch (t: Throwable) {
            LogSystem.warn("aibox.memory", "memory_write failed: ${t.message}")
            Outcome.Failure(t.message ?: "写入总记忆失败")
        }
    }
}
