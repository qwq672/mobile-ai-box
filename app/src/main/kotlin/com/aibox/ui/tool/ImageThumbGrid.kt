package com.aibox.ui.tool

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.aibox.ui.theme.squircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aibox.ui.theme.Colors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 工具结果里的图片缩略图网格（v261206-2）。
 *
 * 图片是工具执行时已落盘的本地路径（filesDir/images/），这里直接 BitmapFactory 解码，
 * 不依赖网络。点缩略图弹全屏大图。
 */
@Composable
fun ImageThumbGrid(
    paths: List<String>,
    credits: List<String> = emptyList(),
    modifier: Modifier = Modifier,
    large: Boolean = false
) {
    val thumbSize = if (large) 188.dp else 88.dp
    if (paths.isEmpty()) return
    var previewPath by remember { mutableStateOf<String?>(null) }

    // 缩略图数量很少（通常 <=9），用普通 Row + horizontalScroll 即可，
    // 避免在 LazyColumn 消息项里嵌套 LazyRow（SubcomposeLayout）引发 intrinsic 测量崩溃。
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        paths.forEach { path ->
            val index = paths.indexOf(path)
            val credit = credits.getOrNull(index).orEmpty()
            Column(horizontalAlignment = Alignment.Start) {
                val bitmap by produceState<Bitmap?>(initialValue = null, path) {
                    value = withContext(Dispatchers.IO) {
                        runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
                    }
                }
                Box(
                    Modifier
                        .size(thumbSize)
                        .clip(squircleShape(if (large) 14.dp else 10.dp))
                        .clickable { previewPath = path },
                    contentAlignment = Alignment.Center
                ) {
                    if (bitmap != null) {
                        androidx.compose.foundation.Image(
                            bitmap = bitmap!!.asImageBitmap(),
                            contentDescription = "图片缩略图",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            Icons.Outlined.Image,
                            contentDescription = "图片加载失败",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                    }
                }
                // CC-BY 署名：弱化小字，贴合灰阶调性（Agent 愿景 §1）
                if (credit.isNotBlank()) {
                    Text(
                        credit,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = thumbSize).padding(top = 2.dp)
                    )
                }
            }
        }
    }

    previewPath?.let { path ->
        Dialog(
            onDismissRequest = { previewPath = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            Column(
                Modifier
                    .fillMaxSize()
                    .clickable { previewPath = null }
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val full by produceState<Bitmap?>(initialValue = null, path) {
                    value = withContext(Dispatchers.IO) {
                        runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
                    }
                }
                if (full != null) {
                    androidx.compose.foundation.Image(
                        bitmap = full!!.asImageBitmap(),
                        contentDescription = "图片大图（点击空白处关闭）",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(16.dp)
                    )
                } else {
                    Text("图片无法加载", color = Colors.error, textAlign = TextAlign.Center)
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    androidx.compose.material3.OutlinedButton(onClick = {
                        scope.launch {
                            val r = com.aibox.domain.image.ImageGalleryActions.saveToAlbum(ctx, path)
                            android.widget.Toast.makeText(ctx, r.getOrNull() ?: r.reasonOrNull() ?: "保存失败", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("保存相册") }
                    androidx.compose.material3.Button(onClick = {
                        com.aibox.domain.image.ImageGalleryActions.shareImage(ctx, path)
                    }) { Text("分享") }
                    androidx.compose.material3.TextButton(onClick = { previewPath = null }) { Text("关闭") }
                }
            }
        }
    }
}
