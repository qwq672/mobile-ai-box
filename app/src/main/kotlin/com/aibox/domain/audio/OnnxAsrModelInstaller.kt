package com.aibox.domain.audio

import android.content.Context
import android.net.Uri
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipEntry
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 离线 sherpa-onnx 流式 Transducer 模型安装器：
 * 支持一键下载官方中文流式模型，或导入用户自选的 .tar.bz2 / .zip 模型包。
 * 自动把包里原始的 encoder-epoch...onnx 等文件名规整为 encoder.onnx / decoder.onnx / joiner.onnx / tokens.txt。
 */
object OnnxAsrModelInstaller {
    // 官方 14M 中文流式 transducer（mobile 版）；与 OnlineRecognizer 的四件套契约一致
    const val DEFAULT_MODEL_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23-mobile.tar.bz2"

    data class ModelFiles(val encoder: File, val decoder: File, val joiner: File, val tokens: File)

    fun modelDir(context: Context): File = File(context.applicationContext.filesDir, "sherpa-asr")

    fun resolveFiles(dir: File): ModelFiles? {
        if (!dir.isDirectory) return null
        val encoder = pickFile(dir, "encoder", ".onnx") ?: return null
        val decoder = pickFile(dir, "decoder", ".onnx") ?: return null
        val joiner = pickFile(dir, "joiner", ".onnx") ?: return null
        val tokens = pickFile(dir, "tokens", ".txt") ?: return null
        return ModelFiles(encoder, decoder, joiner, tokens)
    }

    private fun pickFile(dir: File, prefix: String, ext: String): File? {
        val exact = File(dir, prefix + if (prefix == "tokens") ".txt" else ".onnx")
        if (exact.isFile) return exact
        val candidates = dir.listFiles { f ->
            f.isFile && f.name.lowercase().startsWith(prefix) && f.name.lowercase().endsWith(ext) && !f.name.startsWith(".tmp")
        } ?: return null
        // 优先选 int8 量化版本（体积小、手机 CPU 流式推理快）
        return candidates.filter { it.name.contains("int8", ignoreCase = true) }.maxByOrNull { it.length() }
            ?: candidates.maxByOrNull { it.length() }
    }

    fun isReady(dir: File): Boolean = resolveFiles(dir) != null

    fun downloadDefault(context: Context, onProgress: (Int) -> Unit): Result<String> = runCatching {
        val dest = modelDir(context)
        val tmp = File(context.cacheDir, "sherpa_asr_model_download.tar.bz2")
        if (tmp.exists()) tmp.delete()
        val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
        client.newCall(Request.Builder().url(DEFAULT_MODEL_URL).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("下载失败 HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("下载响应为空")
            val total = body.contentLength().let { if (it > 0) it else 54344380L }
            body.byteStream().use { ins ->
                tmp.outputStream().use { outs ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    var sum = 0L
                    var lastPct = -1
                    while (ins.read(buf).also { read = it } != -1) {
                        outs.write(buf, 0, read)
                        sum += read
                        val pct = ((sum * 100) / total).toInt().coerceIn(0, 99)
                        if (pct != lastPct) { onProgress(pct); lastPct = pct }
                    }
                }
            }
        }
        onProgress(100)
        FileInputStream(tmp).use { ins -> installFromStream(ins, "model.tar.bz2", dest) }
        tmp.delete()
        "模型安装完成：${dest.absolutePath}"
    }

    fun importFromUri(context: Context, uri: Uri, displayName: String?): Result<String> = runCatching {
        val dest = modelDir(context)
        val name = displayName ?: (uri.lastPathSegment ?: "model")
        val resolver = context.contentResolver
        resolver.openInputStream(uri)?.use { ins ->
            installFromStream(ins, name, dest)
        } ?: throw IllegalStateException("无法读取所选文件")
        "模型已导入：${dest.absolutePath}"
    }

    private fun installFromStream(input: InputStream, name: String, destDir: File): String {
        destDir.mkdirs()
        val lower = name.lowercase()
        val tmpMap = mutableMapOf<String, File>() // key: encoder/decoder/joiner/tokens -> tmp file
        val tmpBestInt8 = mutableMapOf<String, Boolean>()

        fun accept(kind: String, entryName: String, openStream: () -> InputStream) {
            val eLower = entryName.lowercase()
            val isInt8 = eLower.contains("int8")
            val already = tmpMap[kind]
            val alreadyInt8 = tmpBestInt8[kind] == true
            if (already != null && alreadyInt8 && !isInt8) return // 已有 int8 版本则不换成非 int8
            val tmp = File(destDir, ".tmp_${kind}_${System.currentTimeMillis()}.bin")
            val stream = openStream()
            stream.use { s ->
                tmp.outputStream().use { o -> s.copyTo(o) }
            }
            // 删除被替换的旧临时文件
            already?.takeIf { it != tmp && it.exists() }?.delete()
            tmpMap[kind] = tmp
            tmpBestInt8[kind] = isInt8
        }

        if (lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2")) {
            val tar = TarArchiveInputStream(BZip2CompressorInputStream(input, true))
            tar.use { t ->
                while (true) {
                    val entry = t.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val ename = entry.name.substringAfterLast('/')
                    classify(ename)?.let { kind -> accept(kind, ename) { t } }
                }
            }
        } else if (lower.endsWith(".zip")) {
            val zip = ZipInputStream(input)
            zip.use { z ->
                while (true) {
                    val entry: ZipEntry = z.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val ename = entry.name.substringAfterLast('/')
                    classify(ename)?.let { kind -> accept(kind, ename) { z } }
                }
            }
        } else {
            throw IllegalStateException("仅支持 .tar.bz2 / .zip 模型压缩包")
        }

        val missing = listOf("encoder", "decoder", "joiner", "tokens").filter { tmpMap[it] == null }
        if (missing.isNotEmpty()) {
            tmpMap.values.forEach { it.delete() }
            throw IllegalStateException(
                "压缩包内缺少流式 Transducer 必需文件：${missing.joinToString()}。" +
                    "请使用 sherpa-onnx 流式 Zipformer transducer 模型（包含 encoder/decoder/joiner/tokens.txt）。"
            )
        }
        tmpMap.forEach { (kind, tmp) ->
            val targetName = if (kind == "tokens") "tokens.txt" else "$kind.onnx"
            val target = File(destDir, targetName)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
        return destDir.absolutePath
    }

    private fun classify(fileName: String): String? {
        val n = fileName.lowercase()
        if (n == "tokens.txt" || (n.startsWith("tokens") && n.endsWith(".txt"))) return "tokens"
        if (!n.endsWith(".onnx")) return null
        return when {
            n.startsWith("encoder") -> "encoder"
            n.startsWith("decoder") -> "decoder"
            n.startsWith("joiner") -> "joiner"
            else -> null
        }
    }
}
