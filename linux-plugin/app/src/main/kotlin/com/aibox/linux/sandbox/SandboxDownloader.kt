package com.aibox.linux.sandbox

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 带断点续传 + sha256 校验的下载器。
 * 对齐宿主 DownloadManager 范式（OkHttp + Range: bytes=N- + RandomAccessFile + 限流进度），
 * 补上宿主缺失的 sha256 下载校验（防镜像投毒 / 传输损坏）。
 */
class SandboxDownloader(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
) {
    data class Progress(val assetId: String, val downloaded: Long, val total: Long, val percent: Int)

    fun download(asset: SandboxConfig.Asset, dest: File, onProgress: (Progress) -> Unit) {
        dest.parentFile?.mkdirs()
        val expected = asset.size
        if (dest.exists() && dest.length() == expected && sha256(dest) == asset.sha256) {
            onProgress(Progress(asset.id, expected, expected, 100))
            return
        }

        // 续传只能靠最终整包 sha256 兜底；若镜像文件更新而 size 相同，校验失败后需手动删除重下。
        val offset = if (dest.exists() && dest.length() in 1 until expected) dest.length() else 0L

        val request = Request.Builder()
            .url(asset.url)
            .apply { if (offset > 0) header("Range", "bytes=$offset-") }
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("下载 ${asset.id} 失败: HTTP ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("下载 ${asset.id}: 空响应体")

            // 服务器不支持 Range 时可能回 200 + 全量体：必须 truncate 并从 0 写，否则数据错位
            val partial = response.code == 206
            val startOffset = if (partial) offset else 0L
            if (!partial && dest.exists()) dest.delete()

            val total = if (partial) offset + body.contentLength() else body.contentLength()
            if (total != expected) {
                throw IllegalStateException("下载 ${asset.id} 大小不符: 期望 $expected, 实际 $total")
            }

            RandomAccessFile(dest, "rws").use { raf ->
                raf.seek(startOffset)
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    var done = startOffset
                    var lastReport = 0L
                    while (input.read(buf).also { read = it } != -1) {
                        raf.write(buf, 0, read)
                        done += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 200 || done == total) {
                            lastReport = now
                            onProgress(
                                Progress(asset.id, done, total, (done * 100 / total).toInt().coerceIn(0, 100))
                            )
                        }
                    }
                }
            }
        }

        val actual = sha256(dest)
        if (actual != asset.sha256) {
            dest.delete()
            throw IllegalStateException("下载 ${asset.id} sha256 校验失败: $actual != ${asset.sha256}")
        }
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var read: Int
            while (input.read(buf).also { read = it } != -1) md.update(buf, 0, read)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
