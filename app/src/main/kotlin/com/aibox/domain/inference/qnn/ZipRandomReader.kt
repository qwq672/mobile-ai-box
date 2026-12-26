package com.aibox.domain.inference.qnn

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * 支持随机访问的 ZIP 读取器（HTTP Range / 本地文件通道共用）。
 *
 * 只读取 EOCD + Central Directory + 指定条目的 local header / 压缩数据，
 * 因此可以从 3GB 的 QAIRT 官方 zip 里只抽 7 个 .so（约 31MB 网络传输），
 * 也可以流式抽取数 GB 的模型 `.bin` 而不把整个条目读进内存。
 */
internal class ZipRandomReader(private val source: ByteSource) {

    interface ByteSource {
        val size: Long
        fun readAt(pos: Long, len: Int): ByteArray
        fun close()
    }

    data class Entry(
        val name: String,
        val method: Int,
        val crc: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long
    ) {
        val simpleName: String get() = name.substringAfterLast('/')
    }

    val entries: List<Entry> by lazy { parseCentralDirectory() }

    fun close() = runCatching { source.close() }

    /** 优先精确相等，其次最短路径的 /suffix 后缀匹配。 */
    fun findEntry(suffix: String, exclude: (String) -> Boolean = { false }): Entry? {
        entries.firstOrNull { it.name == suffix && !exclude(it.name) }?.let { return it }
        return entries
            .filter { it.name.endsWith("/$suffix") && !exclude(it.name) }
            .minByOrNull { it.name.length }
    }

    private fun parseCentralDirectory(): List<Entry> {
        val total = source.size
        require(total >= 22) { "文件太小，不是有效的 ZIP" }
        val tailLen = minOf(total, 1024L * 1024).toInt()
        val tailPos = total - tailLen
        val tail = source.readAt(tailPos, tailLen)
        val buf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

        var eocdIdx = -1
        for (i in tailLen - 22 downTo 0) {
            if (buf.getInt(i) == 0x06054b50.toInt()) {
                // 校验 comment 长度与结尾吻合（或就在尾部内）
                val commentLen = buf.getShort(i + 20).toInt() and 0xFFFF
                if (i + 22 + commentLen <= tailLen) {
                    eocdIdx = i
                    break
                }
            }
        }
        if (eocdIdx < 0) throw IOException("未找到 ZIP End of Central Directory（文件可能未下载完整或不是 ZIP）")

        var entriesCount = buf.getShort(eocdIdx + 10).toLong() and 0xFFFFL
        var cdSize = buf.getInt(eocdIdx + 12).toLong() and 0xFFFFFFFFL
        var cdOffset = buf.getInt(eocdIdx + 16).toLong() and 0xFFFFFFFFL

        if (entriesCount == 0xFFFFL || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
            val locatorPos = tailPos + eocdIdx - 20
            if (locatorPos >= 0) {
                val loc = source.readAt(locatorPos, 20)
                val lb = ByteBuffer.wrap(loc).order(ByteOrder.LITTLE_ENDIAN)
                if (lb.getInt(0) == 0x07064b50) {
                    val z64Pos = lb.getLong(8)
                    val z64 = ByteBuffer.wrap(source.readAt(z64Pos, 56)).order(ByteOrder.LITTLE_ENDIAN)
                    if (z64.getInt(0) == 0x06064b50) {
                        entriesCount = z64.getLong(32)
                        cdSize = z64.getLong(40)
                        cdOffset = z64.getLong(48)
                    }
                }
            }
        }
        if (cdSize <= 0L || cdSize > 128L * 1024 * 1024) {
            throw IOException("中央目录大小异常: $cdSize")
        }
        val cdBytes = source.readAt(cdOffset, cdSize.toInt())
        val cb = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = ArrayList<Entry>(entriesCount.coerceAtMost(100000L).toInt())
        var p = 0
        val end = cdBytes.size
        while (p + 46 <= end) {
            if (cb.getInt(p) != 0x02014b50) break
            val flags = cb.getShort(p + 8).toInt() and 0xFFFF
            val method = cb.getShort(p + 10).toInt() and 0xFFFF
            val crc = cb.getInt(p + 16).toLong() and 0xFFFFFFFFL
            var compSize = cb.getInt(p + 20).toLong() and 0xFFFFFFFFL
            var uncompSize = cb.getInt(p + 24).toLong() and 0xFFFFFFFFL
            val fnLen = cb.getShort(p + 28).toInt() and 0xFFFF
            val exLen = cb.getShort(p + 30).toInt() and 0xFFFF
            val cmLen = cb.getShort(p + 32).toInt() and 0xFFFF
            var lho = cb.getInt(p + 42).toLong() and 0xFFFFFFFFL
            if (p + 46 + fnLen + exLen + cmLen > end) break
            val nameBytes = cdBytes.copyOfRange(p + 46, p + 46 + fnLen)
            val name = String(nameBytes, if (flags and 0x800 != 0) Charsets.UTF_8 else Charsets.UTF_8)

            if (uncompSize == 0xFFFFFFFFL || compSize == 0xFFFFFFFFL || lho == 0xFFFFFFFFL) {
                var ep = p + 46 + fnLen
                val eend = ep + exLen
                while (ep + 4 <= eend) {
                    val tag = cb.getShort(ep).toInt() and 0xFFFF
                    val sz = cb.getShort(ep + 2).toInt() and 0xFFFF
                    if (tag == 0x0001) {
                        var vp = ep + 4
                        val vend = ep + 4 + sz
                        if (uncompSize == 0xFFFFFFFFL && vp + 8 <= vend) { uncompSize = cb.getLong(vp); vp += 8 }
                        if (compSize == 0xFFFFFFFFL && vp + 8 <= vend) { compSize = cb.getLong(vp); vp += 8 }
                        if (lho == 0xFFFFFFFFL && vp + 8 <= vend) { lho = cb.getLong(vp) }
                        break
                    }
                    ep += 4 + sz
                }
            }
            out.add(Entry(name, method, crc, compSize, uncompSize, lho))
            p += 46 + fnLen + exLen + cmLen
        }
        return out
    }

    private fun dataStartOf(entry: Entry): Long {
        val lh = source.readAt(entry.localHeaderOffset, 30)
        val b = ByteBuffer.wrap(lh).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != 0x04034b50) throw IOException("Local header 签名错误: ${entry.name}")
        val fnLen = b.getShort(26).toInt() and 0xFFFF
        val exLen = b.getShort(28).toInt() and 0xFFFF
        return entry.localHeaderOffset + 30L + fnLen + exLen
    }

    fun extractBytes(entry: Entry, maxBytes: Long = 64L * 1024 * 1024): ByteArray {
        require(entry.uncompressedSize <= maxBytes) { "条目过大，拒绝一次性读入内存: ${entry.name}" }
        val tmp = File.createTempFile("aibox_zr_", ".tmp")
        try {
            extractToFile(entry, tmp, verifySha256 = null)
            return tmp.readBytes()
        } finally {
            runCatching { tmp.delete() }
        }
    }

    fun extractToFile(
        entry: Entry,
        dest: File,
        verifySha256: String? = null,
        onBytes: ((Long) -> Unit)? = null
    ) {
        if (entry.method != 0 && entry.method != 8) {
            throw IOException("不支持的 ZIP 压缩方式 ${entry.method}: ${entry.name}")
        }
        if (entry.compressedSize <= 0L || entry.compressedSize > 16L * 1024 * 1024 * 1024) {
            throw IOException("条目压缩大小异常: ${entry.name} (${entry.compressedSize})")
        }
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        if (tmp.exists()) tmp.delete()

        val inflater = if (entry.method == 8) Inflater(true) else null
        val crc = CRC32()
        val digest = if (!verifySha256.isNullOrBlank()) MessageDigest.getInstance("SHA-256") else null
        var compRead = 0L
        var outWritten = 0L
        val buf = ByteArray(512 * 1024)

        try {
            val dataStart = dataStartOf(entry)
            FileOutputStream(tmp).buffered(256 * 1024).use { fos ->
                while (compRead < entry.compressedSize) {
                    val want = minOf(buf.size.toLong(), entry.compressedSize - compRead).toInt()
                    val chunk = source.readAt(dataStart + compRead, want)
                    compRead += chunk.size
                    if (entry.method == 0) {
                        fos.write(chunk)
                        crc.update(chunk, 0, chunk.size)
                        digest?.update(chunk)
                        outWritten += chunk.size
                        onBytes?.invoke(chunk.size.toLong())
                    } else {
                        inflater!!.setInput(chunk)
                        while (true) {
                            val n = try { inflater.inflate(buf) } catch (e: Exception) {
                                throw IOException("deflate 解压失败 (${entry.name}): ${e.message}")
                            }
                            if (n > 0) {
                                fos.write(buf, 0, n)
                                crc.update(buf, 0, n)
                                digest?.update(buf, 0, n)
                                outWritten += n
                                onBytes?.invoke(n.toLong())
                            } else {
                                if (inflater.needsDictionary()) throw IOException("ZIP deflate 需要字典: ${entry.name}")
                                break
                            }
                        }
                    }
                    if (outWritten > entry.uncompressedSize + 1024) {
                        throw IOException("解压字节数超出预期: ${entry.name}")
                    }
                }
                // 排空尾部残留
                if (inflater != null) {
                    while (!inflater.finished()) {
                        val n = try { inflater.inflate(buf) } catch (_: Exception) { 0 }
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        crc.update(buf, 0, n)
                        digest?.update(buf, 0, n)
                        outWritten += n
                    }
                }
            }
        } finally {
            inflater?.end()
        }

        if (outWritten != entry.uncompressedSize) {
            tmp.delete()
            throw IOException("解压后大小不匹配: ${entry.name} 期望 ${entry.uncompressedSize} 实得 $outWritten")
        }
        if (entry.crc != 0L && crc.value != entry.crc) {
            tmp.delete()
            throw IOException("CRC32 校验失败: ${entry.name}")
        }
        if (digest != null) {
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            if (!hex.equals(verifySha256, ignoreCase = true)) {
                tmp.delete()
                throw IOException("SHA-256 校验失败: ${entry.name}\n期望 $verifySha256\n实得 $hex")
            }
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }
}

/** HTTP Range 随机访问源（强制要求服务器返回 206，防止误下整个大文件）。 */
internal class HttpRangeByteSource(
    private val client: OkHttpClient,
    private val url: String,
    override val size: Long
) : ZipRandomReader.ByteSource {

    override fun close() {
        // OkHttp 短连接随响应自动释放，无需持久 close
    }

    override fun readAt(pos: Long, len: Int): ByteArray {
        require(len >= 0) { "负长度" }
        if (len == 0) return ByteArray(0)
        val endInclusive = pos + len - 1
        var lastErr: Exception? = null
        repeat(4) { attempt ->
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=$pos-$endInclusive")
                    .header("Accept-Encoding", "identity")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 200) {
                        throw IOException("服务器忽略了 Range 请求（返回 200 全量），已中止以避免误下整个压缩包")
                    }
                    if (resp.code != 206) throw IOException("Range 请求返回 HTTP ${resp.code}（bytes=$pos-$endInclusive）")
                    val body = resp.body ?: throw IOException("空响应体")
                    val bytes = body.byteStream().use { ins ->
                        val out = ByteArrayOutputStream(len)
                        val tmp = ByteArray(minOf(256 * 1024, len))
                        var remaining = len
                        while (remaining > 0) {
                            val n = ins.read(tmp, 0, minOf(tmp.size, remaining))
                            if (n <= 0) break
                            out.write(tmp, 0, n)
                            remaining -= n
                        }
                        out.toByteArray()
                    }
                    if (bytes.size != len) {
                        throw IOException("Range 返回长度不足: 期望 $len 实得 ${bytes.size} (offset=$pos)")
                    }
                    return bytes
                }
            } catch (e: Exception) {
                lastErr = e
                if (e.message?.contains("返回 200 全量") == true) throw e
                if (attempt < 3) Thread.sleep(600L * (attempt + 1))
            }
        }
        throw lastErr ?: IOException("Range 请求失败")
    }
}

/** SAF ParcelFileDescriptor + FileChannel 随机访问源。 */
internal class ChannelByteSource(
    private val pfd: android.os.ParcelFileDescriptor,
    private val channel: java.nio.channels.FileChannel,
    override val size: Long
) : ZipRandomReader.ByteSource {

    override fun readAt(pos: Long, len: Int): ByteArray {
        if (len == 0) return ByteArray(0)
        val buf = ByteArray(len)
        val bb = ByteBuffer.wrap(buf)
        var p = pos
        var guard = 0
        while (bb.hasRemaining() && guard < 10000) {
            val n = channel.read(bb, p)
            if (n < 0) throw IOException("读取文件意外结束 (pos=$p)")
            if (n > 0) { p += n; guard = 0 } else guard++
        }
        return buf
    }

    override fun close() {
        runCatching { channel.close() }
        runCatching { pfd.close() }
    }
}
