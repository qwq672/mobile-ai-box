package com.aibox.ui.chat

/**
 * 会话标题展示清洗：清理存量数据里已被污染的 CoT 标题（如 "The user wants …"），
 * 供抽屉最近会话、历史页与顶栏统一调用。
 */
private val COT_PREFIX = Regex(
    "^(the user|we need|we should|i need|i should|i will|i am|i'm|let me|let's|first,? |okay,? |ok,? |so,? |now |well,? |" +
        "用户(想|要|问|说|让)|我先|我需要|我们来|需要(先|判断|确认))",
    RegexOption.IGNORE_CASE
)

fun cleanSessionTitle(raw: String, fallback: String = "未命名对话"): String {
    var s = raw.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
        .replace(Regex("<think>[\\s\\S]*$", RegexOption.IGNORE_CASE), "")
        .lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotBlank() }
        .orEmpty()
    s = s.replace(Regex("^(标题|题目|Title)\\s*[:：]\\s*", RegexOption.IGNORE_CASE), "")
        .replace(Regex("^[-*•#\\d.、]+\\s*"), "")
        .trim('"', '\'', '「', '」', '《', '》', '“', '”', '『', '』', ' ', '*', '_')
        .trim()
    if (s.isBlank()) return fallback
    if (COT_PREFIX.containsMatchIn(s)) return fallback
    if (s.none { it in '\u4e00'..'\u9fa5' } && s.split(Regex("\\s+")).size >= 5) return fallback
    return if (s.length > 28) s.take(28) + "…" else s
}

/** 首条用户消息兜底默认标题：取首个非空行 16 字，避免换行符/长前缀把标题切碎。 */
fun defaultSessionTitleFromText(text: String, fallback: String = "新话题"): String {
    val line = text.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotBlank() }
        .orEmpty()
        .trimStart('#', '>', '*', '-', ' ')
        .trim()
    if (line.isBlank()) return fallback
    return if (line.length <= 16) line else line.take(16).trimEnd() + "…"
}
