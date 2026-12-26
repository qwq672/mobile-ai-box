package com.aibox.domain.inference.qnn

import org.json.JSONObject
import java.io.File
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.regex.Pattern

/**
 * Qwen3.5 官方 tokenizer.json 对应的 Byte-Level BPE 分词器（纯 Kotlin 实现）。
 *
 * - added_tokens 优先按字面匹配（normalized=false），保留 `<|im_start|>`、`<think>` 等特殊控制 token；
 * - 普通文本段做 NFC 归一化 + 官方 Split 正则 + GPT-2 byte-to-unicode + BPE merges；
 * - [IncrementalDecoder] 增量反解 UTF-8 字节，保留末尾未完整的 1~3 字节，避免半个汉字乱码；
 * - `special == true` 的 token（如 `<|im_end|>`）跳过输出，`<think>`/`</think>`（special=false）正常输出供 UI 思考块解析。
 */
class QwenBpeTokenizer private constructor(jsonFile: File) {

    companion object {
        private const val PRE_TOKENIZER_REGEX =
            "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?[\\p{L}\\p{M}]+|\\p{N}| ?[^\\s\\p{L}\\p{M}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+"

        @Volatile
        private var cached: Pair<String, QwenBpeTokenizer>? = null

        fun load(jsonFile: File): QwenBpeTokenizer {
            val key = jsonFile.absolutePath + ":" + jsonFile.length()
            cached?.let { if (it.first == key) return it.second }
            synchronized(this) {
                cached?.let { if (it.first == key) return it.second }
                val t = QwenBpeTokenizer(jsonFile)
                cached = key to t
                return t
            }
        }

        private fun buildByteToChar(): CharArray {
            val map = CharArray(256)
            var n = 0
            for (b in 0..255) {
                val printable = (b in 33..126) || (b in 161..172) || (b in 174..255)
                if (printable) map[b] = b.toChar()
                else { map[b] = (256 + n).toChar(); n++ }
            }
            return map
        }

        private val BYTE_TO_CHAR: CharArray by lazy { buildByteToChar() }
        private val CHAR_TO_BYTE: IntArray by lazy {
            val inv = IntArray(1024) { -1 }
            for (b in 0..255) inv[BYTE_TO_CHAR[b].code] = b
            inv
        }
        private val UTF8: Charset = Charsets.UTF_8
    }

    private val vocab = HashMap<String, Int>(300_000, 0.75f)
    private val mergesRank = HashMap<String, Int>(350_000, 0.75f)
    private val idToStr = ArrayList<String>()
    private val addedById = HashMap<Int, Pair<String, Boolean>>() // id -> (content, special)
    private val addedPattern: Pattern
    // 注意：Android 的 java.util.regex.Pattern 不支持 UNICODE_CHARACTER_CLASS flag（会抛
    // IllegalArgumentException: UNICODE_CHARACTER_CLASS flag not supported）。
    // 模式中的 \p{L}/\p{N}/\p{M} 在 Android(ICU) 与 JVM 上默认就是 Unicode 类别匹配。
    private val prePattern: Pattern = runCatching {
        Pattern.compile(PRE_TOKENIZER_REGEX)
    }.getOrElse {
        Pattern.compile("""(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\r\n\p{L}\p{N}]?\p{L}+|\p{N}| ?[^\s\p{L}\p{N}]+[\r\n]*|\s*[\r\n]+|\s+(?!\S)|\s+""")
    }
    private val maxId: Int

    init {
        val root = JSONObject(jsonFile.readText(Charsets.UTF_8))
        val model = root.getJSONObject("model")
        val vObj = model.getJSONObject("vocab")
        var maxV = 0
        val keys = vObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val id = vObj.getInt(k)
            vocab[k] = id
            if (id > maxV) maxV = id
        }
        val merges = model.getJSONArray("merges")
        for (i in 0 until merges.length()) {
            mergesRank.putIfAbsent(merges.getString(i), i)
        }
        idToStr.ensureCapacity(maxV + 64)
        for (i in 0..maxV + 64) idToStr.add("")
        for ((k, v) in vocab) {
            if (v in idToStr.indices) idToStr[v] = k
        }

        val addedArr = root.optJSONArray("added_tokens")
        val literals = ArrayList<String>()
        if (addedArr != null) {
            for (i in 0 until addedArr.length()) {
                val obj = addedArr.getJSONObject(i)
                val id = obj.getInt("id")
                val content = obj.getString("content")
                val special = obj.optBoolean("special", false)
                addedById[id] = content to special
                if (id < idToStr.size) idToStr[id] = content
                vocab.putIfAbsent(content, id)
                if (id > maxV) maxV = id
                if (content.isNotEmpty()) literals.add(content)
            }
        }
        maxId = maxV
        // 长字面量优先匹配
        literals.sortWith { a, b -> b.length - a.length }
        addedPattern = Pattern.compile(literals.joinToString("|") { Pattern.quote(it) })
    }

    fun stopIds(): Set<Int> = setOf(248044, 248046).filter { addedById.containsKey(it) }.toSet().ifEmpty { setOf(248046) }

    fun encode(text: String): IntArray {
        if (text.isEmpty()) return IntArray(0)
        val out = ArrayList<Int>(text.length / 2 + 16)
        val m = addedPattern.matcher(text)
        var last = 0
        while (m.find()) {
            if (m.start() > last) encodePlain(text.substring(last, m.start()), out)
            val matched = m.group()
            val entry = addedById.entries.firstOrNull { it.value.first == matched }
            val id = entry?.key ?: vocab[matched]
            if (id != null) out.add(id)
            last = m.end()
        }
        if (last < text.length) encodePlain(text.substring(last), out)
        return out.toIntArray()
    }

    private fun encodePlain(raw: String, out: MutableList<Int>) {
        if (raw.isEmpty()) return
        val norm = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val matcher = prePattern.matcher(norm)
        while (matcher.find()) {
            val piece = matcher.group()
            if (piece.isEmpty()) continue
            bpePiece(piece, out)
        }
    }

    private fun bpePiece(piece: String, out: MutableList<Int>) {
        // Byte-level: UTF-8 字节映射为 unicode 字符序列
        val bytes = piece.toByteArray(UTF8)
        val byteChars = StringBuilder(bytes.size)
        for (b in bytes) byteChars.append(BYTE_TO_CHAR[b.toInt() and 0xFF])
        val s = byteChars.toString()

        // 单字符快速路径
        vocab[s]?.let { out.add(it); return }

        val parts = ArrayList<String>(s.length)
        for (ch in s) parts.add(ch.toString())

        while (parts.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestIdx = -1
            for (i in 0 until parts.size - 1) {
                val r = mergesRank[parts[i] + " " + parts[i + 1]]
                if (r != null && r < bestRank) {
                    bestRank = r
                    bestIdx = i
                }
            }
            if (bestIdx < 0) break
            // 合并当前词中所有该最优 pair 的非重叠出现（标准 GPT-2 BPE）
            val left = parts[bestIdx]
            val right = parts[bestIdx + 1]
            val merged = left + right
            val next = ArrayList<String>(parts.size)
            var i = 0
            while (i < parts.size) {
                if (i + 1 < parts.size && parts[i] == left && parts[i + 1] == right) {
                    next.add(merged)
                    i += 2
                } else {
                    next.add(parts[i])
                    i++
                }
            }
            parts.clear()
            parts.addAll(next)
        }

        for (p in parts) {
            val id = vocab[p]
            if (id != null) out.add(id)
            else {
                // 兜底：拆成单字节 unicode 字符逐个查表
                for (c in p) {
                    val cid = vocab[c.toString()]
                    if (cid != null) out.add(cid)
                }
            }
        }
    }

    inner class IncrementalDecoder {
        private var pending = ByteArray(0)

        fun feed(tokens: IntArray): String {
            if (tokens.isEmpty()) return ""
            val chunk = ByteArrayOutputStreamSafe(tokens.size * 4)
            for (t in tokens) {
                val s = if (t in 0..maxId && t < idToStr.size) idToStr[t] else ""
                if (s.isEmpty()) continue
                val sp = addedById[t]?.second ?: false
                if (sp) continue
                for (ch in s) {
                    val code = ch.code
                    val b = if (code < CHAR_TO_BYTE.size) CHAR_TO_BYTE[code] else -1
                    if (b >= 0) chunk.writeByte(b) else chunk.writeUtf8(ch.toString())
                }
            }
            val merged = ByteArray(pending.size + chunk.size())
            System.arraycopy(pending, 0, merged, 0, pending.size)
            System.arraycopy(chunk.buffer(), 0, merged, pending.size, chunk.size())
            val completeLen = completeUtf8Length(merged)
            val result = String(merged, 0, completeLen, UTF8)
            pending = merged.copyOfRange(completeLen, merged.size)
            return result
        }

        fun flush(): String {
            if (pending.isEmpty()) return ""
            val s = String(pending, UTF8)
            pending = ByteArray(0)
            return s
        }

        private fun completeUtf8Length(bytes: ByteArray): Int {
            var i = 0
            var lastComplete = 0
            while (i < bytes.size) {
                val b = bytes[i].toInt() and 0xFF
                val len = when {
                    b < 0x80 -> 1
                    b and 0xE0 == 0xC0 -> 2
                    b and 0xF0 == 0xE0 -> 3
                    b and 0xF8 == 0xF0 -> 4
                    else -> 1
                }
                if (i + len > bytes.size) break
                i += len
                lastComplete = i
            }
            return lastComplete
        }

        fun reset() {
            pending = ByteArray(0)
        }
    }

    private class ByteArrayOutputStreamSafe(cap: Int) {
        private var arr = ByteArray(cap.coerceAtLeast(32))
        private var pos = 0
        fun size() = pos
        fun buffer() = arr
        fun writeByte(b: Int) {
            ensure(1)
            arr[pos++] = b.toByte()
        }
        fun writeUtf8(s: String) {
            val b = s.toByteArray(UTF8)
            ensure(b.size)
            System.arraycopy(b, 0, arr, pos, b.size)
            pos += b.size
        }
        private fun ensure(extra: Int) {
            if (pos + extra > arr.size) {
                arr = arr.copyOf((pos + extra) * 2)
            }
        }
    }

    /** 按 Qwen3.5 官方 Jinja chat template 拼接对话字符串。 */
    fun buildChatPrompt(
        messages: List<com.aibox.infra.jni.NativeBridge.ChatMsg>,
        thinkingMode: Boolean,
        addGenerationPrompt: Boolean = true
    ): String {
        val cleaned = messages.map { msg ->
            val c = msg.content
            val trimmedEnd = c.trim()
            // assistant 含 </think> 时拆出 reasoning 与正文
            var reasoning: String? = null
            var body = trimmedEnd
            if (msg.role == "assistant") {
                val idx = c.lastIndexOf("</think>")
                if (idx >= 0) {
                    val before = c.substring(0, idx)
                    val openIdx = before.lastIndexOf("<think>")
                    reasoning = if (openIdx >= 0) before.substring(openIdx + "<think>".length).trim() else before.trim()
                    body = c.substring(idx + "</think>".length).trim()
                }
            }
            Triple(msg.role, body, reasoning)
        }

        var lastQueryIdx = -1
        for (i in cleaned.indices.reversed()) {
            val (role, body, _) = cleaned[i]
            if (role == "user" && !body.startsWith("<tool_response>")) {
                lastQueryIdx = i
                break
            }
        }

        val sb = StringBuilder()
        for ((index, item) in cleaned.withIndex()) {
            val (role, content, reasoning) = item
            when (role) {
                "system" -> {
                    if (index == 0) {
                        sb.append("<|im_start|>system\n").append(content.trim()).append("<|im_end|>\n")
                    } else {
                        sb.append("<|im_start|>user\n").append(content.trim()).append("<|im_end|>\n")
                    }
                }
                "user" -> sb.append("<|im_start|>user\n").append(content.trim()).append("<|im_end|>\n")
                "assistant" -> {
                    if (index > lastQueryIdx && reasoning != null && reasoning.isNotEmpty()) {
                        sb.append("<|im_start|>assistant\n<think>\n")
                            .append(reasoning.trim())
                            .append("\n</think>\n\n")
                            .append(content.trim())
                            .append("<|im_end|>\n")
                    } else {
                        sb.append("<|im_start|>assistant\n").append(content.trim()).append("<|im_end|>\n")
                    }
                }
                "tool" -> {
                    // 官方 template 对连续 tool 消息合并到一个 user 块里；这里对每条单独包裹兼容
                    sb.append("<|im_start|>user\n<tool_response>\n")
                        .append(content.trim())
                        .append("\n</tool_response><|im_end|>\n")
                }
                else -> sb.append("<|im_start|>user\n").append(content.trim()).append("<|im_end|>\n")
            }
        }
        if (addGenerationPrompt) {
            sb.append("<|im_start|>assistant\n")
            if (thinkingMode) sb.append("<think>\n")
            else sb.append("<think>\n\n</think>\n\n")
        }
        return sb.toString()
    }
}
