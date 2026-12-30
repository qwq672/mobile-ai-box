package com.aibox.ui.roleplay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.net.HttpURLConnection

/** 本地 file/content 或 http(s) 图片解码（按目标尺寸采样，避免高分辨率立绘全尺寸解码 OOM）。 */
fun decodeRoleplayBitmap(context: android.content.Context, uri: String, maxDim: Int = 1000): ImageBitmap? {
    if (uri.isBlank()) return null
    val bytes: ByteArray = try {
        when {
            uri.startsWith("file://") -> File(Uri.parse(uri).path ?: return null).readBytes()
            uri.startsWith("/") -> File(uri).readBytes()
            uri.startsWith("content://") -> context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() } ?: return null
            uri.startsWith("http://") || uri.startsWith("https://") -> {
                val conn = URL(uri).openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 12000
                    conn.readTimeout = 20000
                    conn.setRequestProperty("User-Agent", "SillyTavern")
                    if (conn.responseCode !in 200..299) return null
                    conn.inputStream.use { it.readBytes().takeIf { b -> b.size < 20 * 1024 * 1024 } } ?: return null
                } finally {
                    runCatching { conn.disconnect() }
                }
            }
            else -> return null
        }
    } catch (_: Throwable) {
        return null
    }
    return decodeSampledBytes(bytes, maxDim)?.asImageBitmap()
}

fun decodeSampledBytes(bytes: ByteArray, maxDim: Int): Bitmap? {
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxDim || bounds.outHeight / (sample * 2) >= maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()
}

@Composable
fun rememberRoleplayBitmap(uri: String, maxDim: Int = 900): ImageBitmap? {
    val context = LocalContext.current
    val bmp by produceState<ImageBitmap?>(initialValue = null, key1 = uri, key2 = maxDim) {
        if (uri.isBlank()) {
            value = null
        } else {
            value = withContext(Dispatchers.IO) { decodeRoleplayBitmap(context, uri, maxDim) }
        }
    }
    return bmp
}

/** 角色与用户统一使用的圆形头像组件（无图时用名字首字，不用 emoji）。 */
@Composable
fun RoleplayCircleAvatar(
    uri: String,
    name: String,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier
) {
    val bmp = rememberRoleplayBitmap(uri, maxDim = 240)
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(bitmap = bmp, contentDescription = name, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(CircleShape))
        } else {
            Text(
                text = name.trim().take(1).ifBlank { "·" },
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
