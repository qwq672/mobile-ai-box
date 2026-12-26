package com.aibox.data.attach

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.aibox.data.model.ChatAttachment
import com.aibox.domain.linux.LinuxRuntimeProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 附件导入：把用户从相册 / 文件选择器选中的内容落到应用私有目录，
 * 避免 content:// 授权在重启后失效，同时给云端多模态请求一个稳定来源。
 */
object AttachmentStore {

    private const val MAX_IMAGE_BYTES = 16L * 1024 * 1024
    private const val MAX_FILE_BYTES = 64L * 1024 * 1024
    private const val MAX_TEXT_CHARS = 24000

    sealed interface Result {
        data class Ok(val attachment: ChatAttachment) : Result
        data class Error(val message: String) : Result
    }

    private fun attachmentsDir(context: Context): File =
        File(context.filesDir, "attachments").apply { if (!exists()) mkdirs() }

    /** 导入图片（相册 / 相机）：存应用附件库的同时复制一份到 Linux 工作区 uploads/。 */
    suspend fun importImage(context: Context, uri: Uri): Result = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val mime = resolver.getType(uri) ?: "image/jpeg"
            val ext = when {
                mime.contains("png") -> "png"
                mime.contains("webp") -> "webp"
                mime.contains("gif") -> "gif"
                else -> "jpg"
            }
            val dest = File(attachmentsDir(context), "${UUID.randomUUID()}.$ext")
            copyUriLimited(context, uri, dest, MAX_IMAGE_BYTES) ?: return@runCatching Result.Error("图片超过 16MB，请压缩后再发送")
            if (dest.length() == 0L) {
                dest.delete()
                return@runCatching Result.Error("图片为空")
            }
            val displayName = displayName(context, uri) ?: dest.name
            val wsRel = LinuxRuntimeProvider.workspace(context).copyFileToUploads(dest, displayName)
            Result.Ok(
                ChatAttachment(
                    kind = "image",
                    uri = dest.absolutePath,
                    name = displayName,
                    mime = mime,
                    sizeBytes = dest.length(),
                    workspacePath = wsRel.orEmpty()
                )
            )
        }.getOrElse { e -> Result.Error(e.message ?: "导入图片失败") }
    }

    /**
     * 导入文件：所有类型（PDF/zip/文档/二进制均可）原文件复制进工作区 uploads/；
     * 文本类额外抽取最多 24000 字符直接进模型上下文，非文本类通过工作区路径由工具读取处理。
     */
    suspend fun importFile(context: Context, uri: Uri): Result = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val name = displayName(context, uri) ?: "attachment"
            val mime = resolver.getType(uri) ?: guessMime(name)
            val isText = isTextLike(name, mime)
            val dest = File(attachmentsDir(context), "${UUID.randomUUID()}-${name.takeLast(64)}")
            val copied = try {
                copyUriLimited(context, uri, dest, MAX_FILE_BYTES)
            } catch (t: Throwable) {
                return@runCatching Result.Error("读取文件失败：${t.message ?: "无法打开文件"}")
            }
            if (copied == null) {
                return@runCatching Result.Error("文件超过 64MB，请拆小后再上传")
            }

            val wsRel = LinuxRuntimeProvider.workspace(context).copyFileToUploads(dest, name)
            val text = if (isText) readTextPrefix(dest, MAX_TEXT_CHARS) else ""
            if (copied == 0L && !isText && wsRel == null) {
                dest.delete()
                return@runCatching Result.Error("文件内容为空")
            }
            Result.Ok(
                ChatAttachment(
                    kind = if (isText) "text" else "file",
                    uri = dest.absolutePath,
                    name = name,
                    mime = mime,
                    text = text,
                    sizeBytes = copied,
                    workspacePath = wsRel.orEmpty()
                )
            )
        }.getOrElse { e -> Result.Error(e.message ?: "导入文件失败") }
    }

    /** 流式复制并限大小；超限清理目标文件并返回 null，正常返回字节数。 */
    private fun copyUriLimited(context: Context, uri: Uri, dest: File, maxBytes: Long): Long? {
        val ins = context.contentResolver.openInputStream(uri) ?: error("无法读取所选内容")
        var total = 0L
        ins.use { input ->
            dest.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) {
                        out.flush()
                        dest.delete()
                        return null
                    }
                    out.write(buf, 0, n)
                }
            }
        }
        return total
    }

    private fun readTextPrefix(file: File, maxChars: Int): String = runCatching {
        file.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
            val sb = StringBuilder(minOf(maxChars, 8192))
            val buf = CharArray(4096)
            while (sb.length < maxChars) {
                val n = reader.read(buf, 0, minOf(buf.size, maxChars - sb.length))
                if (n < 0) break
                sb.append(buf, 0, n)
            }
            sb.toString()
        }
    }.getOrDefault("")

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "txt" -> "text/plain"
        "md" -> "text/markdown"
        "json" -> "application/json"
        "csv" -> "text/csv"
        "kt", "java", "py", "js", "ts", "c", "cpp", "h" -> "text/plain"
        "html" -> "text/html"
        "xml" -> "application/xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }

    private fun isTextLike(name: String, mime: String): Boolean {
        if (mime.startsWith("text/")) return true
        if (mime.contains("json") || mime.contains("xml")) return true
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf(
            "txt", "md", "markdown", "json", "csv", "tsv", "log", "yaml", "yml",
            "kt", "java", "py", "js", "ts", "tsx", "jsx", "c", "cpp", "h", "hpp",
            "html", "css", "xml", "sh", "rs", "go", "swift"
        )
    }
}
