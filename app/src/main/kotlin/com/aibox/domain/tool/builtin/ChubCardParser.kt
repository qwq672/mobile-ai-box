package com.aibox.domain.tool.builtin

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.Inflater

/**
 * Chub / TavernAI / SillyTavern 角色卡解析器（支持 V1 / V2 / V3 PNG tEXt、ccv3、zTXt 与纯 JSON）。
 *
 * PNG 同时含 V2 `chara` 与 V3 `ccv3` 时优先采用 `ccv3`（与 SillyTavern 行为一致）。
 */
object ChubCardParser {

    data class ParsedLore(
        val title: String = "",
        val keys: List<String> = emptyList(),
        val content: String = ""
    )

    data class ParsedCard(
        val name: String = "",
        val description: String = "",
        val personality: String = "",
        val scenario: String = "",
        val firstMes: String = "",
        val exampleDialogue: String = "",
        val systemPrompt: String = "",
        val postHistoryInstructions: String = "",
        val alternateGreetings: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val loreEntries: List<ParsedLore> = emptyList()
    ) {
        fun toSystemPrompt(): String = listOf(
            scenario.takeIf { it.isNotBlank() }?.let { "世界观：$it" },
            personality.takeIf { it.isNotBlank() }?.let { "性格：$it" },
            description.takeIf { it.isNotBlank() }
        ).filterNotNull().joinToString("\n\n").trim()
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun parse(context: Context, uri: Uri): ParsedCard? = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@withContext null
        parseBytes(bytes)
    }

    fun parseBytes(bytes: ByteArray): ParsedCard? {
        if (bytes.size < 8) return null
        val isPng = bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte()
        val jsonText = if (isPng) extractCardJsonFromPng(bytes) else String(bytes, StandardCharsets.UTF_8)
        return jsonText?.let { parseJsonText(it) }
    }

    fun parseJsonText(text: String): ParsedCard? {
        val trimmed = text.trim().trim('\uFEFF')
        val root = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject ?: return null
        val data = (root["data"] as? JsonObject) ?: root
        fun s(key: String) = runCatching { (data[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim() }.getOrNull().orEmpty()
        fun strList(key: String): List<String> {
            val arr = data[key] as? JsonArray ?: return emptyList()
            return arr.mapNotNull { el -> runCatching { el.jsonPrimitive.content.trim() }.getOrNull() }.filter { it.isNotBlank() }
        }
        val name = s("name")
        val description = s("description")
        if (name.isBlank() && description.isBlank()) return null

        val lore = mutableListOf<ParsedLore>()
        runCatching {
            val book = data["character_book"] as? JsonObject
            val entries = book?.get("entries") as? JsonArray
            entries?.forEach { el ->
                val eo = el as? JsonObject ?: return@forEach
                val keysArr = eo["keys"] as? JsonArray
                val keys = keysArr?.mapNotNull { it.runCatching { jsonPrimitive.content.trim() }.getOrNull() }?.filter { it.isNotEmpty() }
                    ?: listOfNotNull(eo["key"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }).filter { it.isNotBlank() }
                val content = runCatching { eo["content"]?.jsonPrimitive?.content.orEmpty() }.getOrDefault("").trim()
                if (content.isNotBlank() && keys.isNotEmpty()) {
                    val namePart = runCatching { eo["name"]?.jsonPrimitive?.content.orEmpty() }.getOrDefault("")
                    val commentPart = runCatching { eo["comment"]?.jsonPrimitive?.content.orEmpty() }.getOrDefault("")
                    val title = (namePart.ifBlank { commentPart }.ifBlank { keys.take(2).joinToString(" / ") }).trim()
                    lore += ParsedLore(title = title.take(80), keys = keys.take(8), content = content.take(4000))
                }
            }
        }

        return ParsedCard(
            name = name,
            description = description,
            personality = s("personality"),
            scenario = s("scenario"),
            firstMes = s("first_mes"),
            exampleDialogue = s("mes_example"),
            systemPrompt = s("system_prompt"),
            postHistoryInstructions = s("post_history_instructions"),
            alternateGreetings = strList("alternate_greetings"),
            tags = strList("tags"),
            loreEntries = lore.take(80)
        )
    }

    private fun extractCardJsonFromPng(bytes: ByteArray): String? {
        var pos = 8
        var v2Text: String? = null
        var v3Text: String? = null
        while (pos + 12 <= bytes.size) {
            val len = readInt(bytes, pos)
            if (len < 0 || pos + 12 + len > bytes.size) break
            val type = String(bytes, pos + 4, 4, StandardCharsets.ISO_8859_1)
            val dataStart = pos + 8
            if (type == "tEXt" || type == "zTXt") {
                val chunk = bytes.copyOfRange(dataStart, dataStart + len)
                val nul = chunk.indexOf(0)
                if (nul > 0) {
                    val keyword = String(chunk, 0, nul, StandardCharsets.ISO_8859_1)
                    if (keyword == "chara" || keyword == "ccv3") {
                        val textContent = if (type == "tEXt") {
                            String(chunk, nul + 1, chunk.size - nul - 1, StandardCharsets.ISO_8859_1)
                        } else {
                            if (nul + 2 > chunk.size) "" else inflateBytes(chunk, nul + 2)
                        }
                        if (textContent.isNotBlank()) {
                            val trimmed = textContent.trim()
                            if (trimmed.startsWith("{")) {
                                if (keyword == "ccv3") v3Text = trimmed else v2Text = trimmed
                            } else {
                                val decoded = runCatching {
                                    String(Base64.decode(trimmed, Base64.DEFAULT), StandardCharsets.UTF_8)
                                }.getOrNull()
                                if (decoded != null && decoded.trim().startsWith("{")) {
                                    if (keyword == "ccv3") v3Text = decoded.trim() else v2Text = decoded.trim()
                                }
                            }
                        }
                    }
                }
            }
            pos += 12 + len
            if (type == "IEND") break
        }
        return v3Text ?: v2Text
    }

    private fun inflateBytes(chunk: ByteArray, offset: Int): String {
        val out = ByteArrayOutputStream()
        val inflater = Inflater()
        return try {
            inflater.setInput(chunk, offset, chunk.size - offset)
            val buf = ByteArray(4096)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                if (out.size() > 16 * 1024 * 1024) break
            }
            out.toString(StandardCharsets.UTF_8.name())
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { inflater.end() }
        }
    }

    private fun readInt(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0xFF) shl 24) or
            ((b[offset + 1].toInt() and 0xFF) shl 16) or
            ((b[offset + 2].toInt() and 0xFF) shl 8) or
            (b[offset + 3].toInt() and 0xFF)
}
