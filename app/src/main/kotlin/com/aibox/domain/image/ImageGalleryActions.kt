package com.aibox.domain.image

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 图片大图预览的「保存到相册」与「分享」动作（供生图工作台与工具图片卡复用）。 */
object ImageGalleryActions {

    /** 保存到系统相册（Android 10+ 走 MediaStore 免权限；低版本回落应用专属图片目录），返回结果说明。 */
    suspend fun saveToAlbum(context: Context, pathOrUri: String): Outcome<String> = withContext(Dispatchers.IO) {
        try {
            val name = "AIBox_${System.currentTimeMillis()}.${if (pathOrUri.endsWith(".png", true)) "png" else "jpg"}"
            val mime = if (name.endsWith(".png")) "image/png" else "image/jpeg"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/AIBox")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext Outcome.failure("系统相册插入记录失败")
                try {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        writeImageBytes(context, pathOrUri, out)
                    } ?: throw IllegalStateException("无法写入相册输出流")
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    context.contentResolver.update(uri, values, null, null)
                    Outcome.success("已保存到系统相册（Pictures/AIBox）")
                } catch (t: Throwable) {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                    throw t
                }
            } else {
                // API 26~28：写入应用专属外部图片目录，免存储权限，并由系统媒体库索引
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
                val file = File(dir, name)
                file.outputStream().use { writeImageBytes(context, pathOrUri, it) }
                android.media.MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime), null)
                Outcome.success("已保存到 ${file.absolutePath}")
            }
        } catch (t: Throwable) {
            Outcome.failure("保存图片失败：${t.message ?: t.javaClass.simpleName}", t)
        }
    }

    /** 调起系统分享面板分享本地图片。 */
    fun shareImage(context: Context, path: String): Outcome<Unit> = runCatching {
        val file = File(path)
        require(file.exists() && file.length() > 0) { "图片文件不存在或已过期" }
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = if (path.endsWith(".png", true)) "image/png" else if (path.endsWith(".webp", true)) "image/webp" else "image/jpeg"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享图片").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        Outcome.success(Unit)
    }.fold(onSuccess = { Outcome.success(Unit) }, onFailure = { Outcome.failure("分享失败：${it.message}") })

    private fun writeImageBytes(context: Context, pathOrUri: String, out: java.io.OutputStream) {
        val bytes = when {
            pathOrUri.startsWith("content://") -> context.contentResolver.openInputStream(Uri.parse(pathOrUri))?.use { it.readBytes() }
            else -> File(pathOrUri).takeIf { it.exists() }?.readBytes()
        } ?: throw IllegalStateException("源图片文件不可读")
        out.write(bytes)
        out.flush()
    }
}
