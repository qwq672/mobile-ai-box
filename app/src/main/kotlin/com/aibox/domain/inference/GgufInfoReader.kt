package com.aibox.domain.inference

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/** GGUF 文件头元数据（只读 metadata KV 区，几 KB 量级，不读张量数据、不需要加载模型）。 */
data class GgufModelMeta(
    val arch: String? = null,
    val displayName: String? = null,
    val quant: String? = null,
    val paramCount: Long? = null,
    val contextLength: Int? = null,
    val blockCount: Int? = null,
    val embeddingLength: Int? = null,
    val headCount: Int? = null,
    val sizeBytes: Long = 0L
)

object GgufInfoReader {

    private val FILE_TYPE_NAMES = mapOf(
        0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1", 6 to "Q5_0", 7 to "Q5_1",
        8 to "Q8_0", 9 to "Q8_1", 10 to "Q2_K", 11 to "Q3_K_S", 12 to "Q3_K_M", 13 to "Q3_K_L",
        14 to "Q4_K_S", 15 to "Q4_K_M", 16 to "Q5_K_S", 17 to "Q5_K_M", 18 to "Q6_K",
        19 to "IQ2_XXS", 20 to "IQ2_XS", 21 to "IQ3_XXS", 22 to "IQ1_S", 23 to "IQ4_NL",
        24 to "IQ3_S", 25 to "IQ2_S", 26 to "IQ4_XS", 27 to "I8", 28 to "I4", 29 to "I2",
        30 to "IQ1_M", 31 to "BF16"
    )

    private val QUANT_NAME_RE = Regex("(?i)(q[2-8]_[a-z0-9_]+|q[2-8]_0|q8_0|iq[1-4]_[a-z0-9_]+|f16|bf16|f32)")

    fun read(filePath: String): GgufModelMeta? {
        val f = File(filePath)
        if (!f.isFile) return null
        return runCatching {
            RandomAccessFile(f, "r").use { raf ->
                val magic = readU32(raf)
                if (magic != 0x46554747L) return null // "GGUF" LE
                val version = readU32(raf)
                if (version !in 2L..3L) return null
                readU64(raf) // tensor_count
                val kvCount = readU64(raf).coerceIn(0L, 20000L)

                var arch: String? = null
                var name: String? = null
                var fileType: Int? = null
                var paramCount: Long? = null
                var contextLength: Int? = null
                var blockCount: Int? = null
                var embeddingLength: Int? = null
                var headCount: Int? = null

                repeat(kvCount.toInt()) {
                    val key = readStr(raf)
                    val type = readU32(raf).toInt()
                    when (type) {
                        8 -> {
                            val v = readStr(raf)
                            when (key) {
                                "general.architecture" -> arch = v
                                "general.name" -> name = v
                            }
                        }
                        9 -> {
                            val elemType = readU32(raf).toInt()
                            val len = readU64(raf).coerceAtMost(2_000_000L)
                            repeat(len.toInt()) { skipValue(raf, elemType) }
                        }
                        else -> {
                            val num = readNumeric(raf, type)
                            if (num != null) {
                                val l = num.toLong()
                                when (key) {
                                    "general.file_type" -> fileType = l.toInt()
                                    "general.parameter_count" -> paramCount = l
                                    "general.context_length" -> contextLength = l.toInt()
                                    else -> {
                                        val a = arch
                                        if (a != null) {
                                            when (key) {
                                                "$a.context_length" -> contextLength = l.toInt()
                                                "$a.block_count" -> blockCount = l.toInt()
                                                "$a.embedding_length" -> embeddingLength = l.toInt()
                                                "$a.attention.head_count" -> headCount = l.toInt()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                val q = fileType?.let { FILE_TYPE_NAMES[it] }
                    ?: QUANT_NAME_RE.find(f.name)?.value?.uppercase()
                GgufModelMeta(
                    arch = arch,
                    displayName = name,
                    quant = q,
                    paramCount = paramCount,
                    contextLength = contextLength,
                    blockCount = blockCount,
                    embeddingLength = embeddingLength,
                    headCount = headCount,
                    sizeBytes = f.length()
                )
            }
        }.getOrNull()
    }

    private fun readU32(raf: RandomAccessFile): Long {
        val b = ByteArray(4)
        raf.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }

    private fun readU64(raf: RandomAccessFile): Long {
        val b = ByteArray(8)
        raf.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun readStr(raf: RandomAccessFile): String {
        val len = readU64(raf).coerceIn(0L, 1_048_576L).toInt()
        val b = ByteArray(len)
        raf.readFully(b)
        return String(b, StandardCharsets.UTF_8)
    }

    private fun readNumeric(raf: RandomAccessFile, type: Int): Number? {
        return when (type) {
            0 -> (raf.readUnsignedByte().toLong())
            1 -> (raf.readByte().toLong())
            2 -> { val b = ByteArray(2); raf.readFully(b); (ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).short.toLong() and 0xFFFFL) }
            3 -> { val b = ByteArray(2); raf.readFully(b); ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).short.toLong() }
            4 -> readU32(raf)
            5 -> { val b = ByteArray(4); raf.readFully(b); ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int.toLong() }
            6 -> { val b = ByteArray(4); raf.readFully(b); ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).float.toDouble() }
            7 -> (if (raf.readByte().toInt() != 0) 1L else 0L)
            10, 11 -> readU64(raf)
            12 -> { val b = ByteArray(8); raf.readFully(b); ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).double }
            else -> null
        }
    }

    private fun skipValue(raf: RandomAccessFile, type: Int) {
        when (type) {
            0, 1, 7 -> raf.skipBytes(1)
            2, 3 -> raf.skipBytes(2)
            4, 5, 6 -> raf.skipBytes(4)
            10, 11, 12 -> raf.skipBytes(8)
            8 -> { val len = readU64(raf).coerceIn(0L, 16_777_216L).toInt(); raf.skipBytes(len) }
            else -> Unit
        }
    }

    fun formatParamCount(count: Long?): String? {
        if (count == null || count <= 0L) return null
        val b = count / 1_000_000_000.0
        return if (b >= 1.0) String.format(java.util.Locale.US, "%.2fB", b).replace(Regex("0+B$"), "B") else "${count / 1_000_000}M"
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return "—"
        val gb = bytes / (1024.0 * 1024 * 1024)
        return if (gb >= 1.0) String.format(java.util.Locale.US, "%.2f GB", gb)
        else String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    }
}
