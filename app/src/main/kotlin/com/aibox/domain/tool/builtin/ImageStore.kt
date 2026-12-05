package com.aibox.domain.tool.builtin

import android.content.Context
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 图片落盘通道（v261206-2）。
 *
 * 工具在推理阶段就把搜到/抓到的图片下载到 [dir]（filesDir/images/），返回**本地路径**，
 * 这样 UI 的 MdImage 读本地文件即可，绕开"国内图源二次加载连不上"的问题；
 * 云端 vision 注入也从本地文件转 data URL，稳定可靠。
 *
 * - URL hash 命名去重（同一张图不重复下载）
 * - 单张上限 [MAX_BYTES]，超限跳过
 * - 目录总量上限 [MAX_TOTAL_BYTES]，超出按最旧文件 LRU 清理
 * - 下载失败跳过该张、不抛异常、不阻塞整轮
 */
class ImageStore(private val context: Context) {
    val dir: File by lazy { File(context.filesDir, "images").apply { mkdirs() } }

    /**
     * 下载一张图片到落盘目录，返回本地文件路径；失败返回 null。
     * 调用方已处于 Dispatchers.IO（工具 execute 用 withContext(IO) 包裹）。
     */
    suspend fun save(url: String): String? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@withContext null
        val base = url.hashCode().toUInt().toString(16)
        // 已缓存（任意扩展）直接返回，避免重复下载
        File(dir, "$base.jpg").takeIf { it.exists() && it.length() > 0 }?.let { return@withContext it.absolutePath }
        File(dir, "$base.png").takeIf { it.exists() && it.length() > 0 }?.let { return@withContext it.absolutePath }
        File(dir, "$base.webp").takeIf { it.exists() && it.length() > 0 }?.let { return@withContext it.absolutePath }
        File(dir, "$base.gif").takeIf { it.exists() && it.length() > 0 }?.let { return@withContext it.absolutePath }

        runCatching {
            val request = Request.Builder().url(url).header("User-Agent", BROWSER_UA).build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body ?: return@withContext null
                if (body.contentLength() > MAX_BYTES) return@withContext null
                val bytes = body.bytes()
                if (bytes.isEmpty() || bytes.size > MAX_BYTES) return@withContext null
                // 按 magic bytes 决定扩展名，云端 toDataUrl 据此声明正确 MIME
                val ext = when {
                    bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "png"
                    bytes.size >= 4 && bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() -> "webp"
                    bytes.size >= 3 && bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() -> "gif"
                    else -> "jpg"
                }
                val file = File(dir, "$base.$ext")
                if (file.exists() && file.length() > 0) return@withContext file.absolutePath
                file.writeBytes(bytes)
                trimIfNeeded()
                file.absolutePath
            }
        }.getOrElse {
            LogSystem.warn(TAG, "save failed: ${it.message}")
            null
        }
    }

    /** 下载多张，返回成功落盘的路径列表（跳过失败的）。 */
    suspend fun saveAll(urls: List<String>, limit: Int): List<String> {
        val out = mutableListOf<String>()
        for (url in urls) {
            if (out.size >= limit) break
            save(url)?.let { out += it }
        }
        return out
    }

    /** 目录超过 [MAX_TOTAL_BYTES] 时，按修改时间从旧到新删除，直到降到 80% 以下。 */
    private fun trimIfNeeded() {
        runCatching {
            val files = dir.listFiles()?.toList().orEmpty()
            var total = files.sumOf { it.length() }
            if (total <= MAX_TOTAL_BYTES) return
            val target = (MAX_TOTAL_BYTES * 0.8).toLong()
            files.sortedBy { it.lastModified() }.forEach { f ->
                if (total <= target) return@forEach
                total -= f.length()
                f.delete()
            }
        }
    }

    companion object {
        private const val TAG = "aibox.tool.image_store"
        private const val MAX_BYTES = 8 * 1024 * 1024          // 单张 8MB 上限
        private const val MAX_TOTAL_BYTES = 80 * 1024 * 1024   // 目录总量 80MB 上限
        private const val TIMEOUT_MS = 12_000
        private const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36"
        private val client = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .build()
    }
}
