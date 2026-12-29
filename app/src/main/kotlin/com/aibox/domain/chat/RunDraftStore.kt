package com.aibox.domain.chat

import android.content.Context
import com.aibox.data.model.MsgPart
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.io.File

/**
 * 运行中草稿快照（防进程被杀 / 闪退 / 系统回收导致半截推理与已执行工具结果白费）。
 *
 * 使用原子写（先写 .tmp 再 rename 成 .json）：
 * 正常完成或手动停止落正式消息后删除对应草稿；启动时发现残留草稿才恢复成「已停止（中断恢复）」消息。
 */
class RunDraftStore(context: Context) {
    private val dir = File(context.filesDir, "run_drafts")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    data class Draft(
        val sessionId: Long,
        val lastUserTs: Long,
        val startedAtMs: Long,
        val parts: List<MsgPart>,
        val turnText: String
    )

    @Synchronized
    fun write(draft: Draft) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val tmp = File(dir, "draft_${draft.sessionId}.json.tmp")
            val out = File(dir, "draft_${draft.sessionId}.json")
            val partsStr = json.encodeToString(ListSerializer(MsgPart.serializer()), draft.parts)
            val obj = JSONObject()
                .put("sessionId", draft.sessionId)
                .put("lastUserTs", draft.lastUserTs)
                .put("startedAtMs", draft.startedAtMs)
                .put("updatedAtMs", System.currentTimeMillis())
                .put("parts", partsStr)
                .put("turn", draft.turnText)
            tmp.writeText(obj.toString())
            if (!tmp.renameTo(out)) {
                out.delete()
                tmp.renameTo(out)
            }
        }
    }

    fun readAll(): List<Draft> {
        if (!dir.exists()) return emptyList()
        val files = dir.listFiles { _, name -> name.startsWith("draft_") && name.endsWith(".json") }
            ?: return emptyList()
        return files.mapNotNull { f ->
            runCatching {
                val obj = JSONObject(f.readText())
                val partsStr = obj.optString("parts", "[]")
                val parts = runCatching {
                    json.decodeFromString(ListSerializer(MsgPart.serializer()), partsStr)
                }.getOrDefault(emptyList())
                Draft(
                    sessionId = obj.getLong("sessionId"),
                    lastUserTs = obj.optLong("lastUserTs", 0L),
                    startedAtMs = obj.optLong("startedAtMs", 0L),
                    parts = parts,
                    turnText = obj.optString("turn", "")
                )
            }.getOrNull()
        }
    }

    @Synchronized
    fun clear(sessionId: Long) {
        File(dir, "draft_${sessionId}.json").delete()
        File(dir, "draft_${sessionId}.json.tmp").delete()
    }
}
