package com.aibox.ui.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/**
 * 主页背景图（程序化抽象壁纸，主题自适应）。
 *
 * 为什么程序化绘制而不是塞一张位图：
 * - 深浅主题自动适配，不需要两套资源；
 * - 零包体增量、零解码内存，静态绘制一次，滚动时不会重新计算；
 * - 与 AIBox 黑白极简 + 晚霞橙签名色同色系，不会出现"套了张网图"的割裂。
 *
 * 层次：底色纵向渐变 → 右上暖光斑 → 左下冷光斑 → 两道抽象弧带（看得见的"图"）→ 底部渐隐。
 * 浅色用暖米灰底 + 晚霞橙柔光 + 赤陶细弧（alpha 0.09~0.14），与纯白卡片拉开明度差；
 * 问候文字直接落在背景上依然保持高对比。未来换真实图片只需替换本函数。
 */
fun Modifier.homeBackdrop(): Modifier = composed {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    drawWithContent {
        val w = size.width
        val h = size.height
        val baseTop: Color
        val baseMid: Color
        val baseBottom: Color
        val warm: Color
        val warmFade: Color
        val cool: Color
        val ridge: Color
        val ridgeLine: Color
        if (isDark) {
            // 深色纸感应是安静的中性暖炭，而非粉棕晚霞：
            // 大幅降低暖光与粉色余温，弧线只留极淡纹理
            baseTop = Color(0xFF0B0A09)
            baseMid = Color(0xFF090908)
            baseBottom = Color(0xFF070706)
            warm = Color(0xFFFF8A5C).copy(alpha = 0.04f)
            warmFade = Color(0xFFC94F6D).copy(alpha = 0f)
            cool = Color(0xFF6E829E).copy(alpha = 0.03f)
            ridge = Color(0xFFFFB094).copy(alpha = 0.012f)
            ridgeLine = Color(0xFFFFB094).copy(alpha = 0.045f)
        } else {
            baseTop = Color(0xFFFDFBF8)
            baseMid = Color(0xFFFAF7F3)
            baseBottom = Color(0xFFF6F2EC)
            warm = Color(0xFFFF8A5C).copy(alpha = 0.15f)
            warmFade = Color(0xFFC94F6D).copy(alpha = 0.06f)
            cool = Color(0xFF7A8BA8).copy(alpha = 0.06f)
            ridge = Color(0xFFF08A63).copy(alpha = 0.085f)
            ridgeLine = Color(0xFFD96B43).copy(alpha = 0.20f)
        }

        // 1. 底色渐变
        drawRect(
            brush = Brush.verticalGradient(listOf(baseTop, baseMid, baseBottom)),
            size = size
        )

        // 2. 右上暖光 + 左下冷光（晚霞橙是 AIBox 唯一色彩签名）
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(warm, warmFade, Color.Transparent),
                center = Offset(w * 0.86f, h * 0.08f),
                radius = maxOf(w, h) * 0.85f
            ),
            center = Offset(w * 0.86f, h * 0.08f),
            radius = maxOf(w, h) * 0.85f
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(cool, Color.Transparent),
                center = Offset(w * 0.08f, h * 0.48f),
                radius = maxOf(w, h) * 0.62f
            ),
            center = Offset(w * 0.08f, h * 0.48f),
            radius = maxOf(w, h) * 0.62f
        )

        // 3. 两道抽象弧带：一条柔和填充 + 一条细高光弧线，让背景成为"图"而非纯渐变
        val ridgePath = Path().apply {
            moveTo(-w * 0.15f, h * 0.36f)
            cubicTo(
                w * 0.22f, h * 0.20f,
                w * 0.58f, h * 0.46f,
                w * 1.15f, h * 0.24f
            )
            lineTo(w * 1.15f, h)
            lineTo(-w * 0.15f, h)
            close()
        }
        drawPath(
            path = ridgePath,
            brush = Brush.verticalGradient(
                colors = listOf(ridge, Color.Transparent),
                startY = h * 0.20f,
                endY = h * 0.78f
            )
        )
        val arcPath = Path().apply {
            moveTo(-w * 0.15f, h * 0.36f)
            cubicTo(
                w * 0.22f, h * 0.20f,
                w * 0.58f, h * 0.46f,
                w * 1.15f, h * 0.24f
            )
        }
        drawPath(path = arcPath, color = ridgeLine, style = Stroke(width = 1.1.dp.toPx()))
        val arcPath2 = Path().apply {
            moveTo(-w * 0.15f, h * 0.44f)
            cubicTo(
                w * 0.26f, h * 0.30f,
                w * 0.62f, h * 0.55f,
                w * 1.15f, h * 0.34f
            )
        }
        drawPath(path = arcPath2, color = ridgeLine.copy(alpha = ridgeLine.alpha * 0.45f), style = Stroke(width = 1.dp.toPx()))

        // 4. 底部渐隐回底色，让下方内容区保持干净（保留一点弧带余温，不一刀切回灰白）
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, baseBottom.copy(alpha = 0.85f)),
                startY = h * 0.68f,
                endY = h
            ),
            topLeft = Offset(0f, h * 0.68f),
            size = androidx.compose.ui.geometry.Size(w, h * 0.32f)
        )

        drawContent()
    }
}

/** 用户自定义主页背景图层：叠在程序化纸感壁纸上，带纸色柔纱保证前景卡片与文字清晰可读。 */
@Composable
fun CustomHomeWallpaper(imagePath: String, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val paper = MaterialTheme.colorScheme.background
    val bmp by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null, key1 = imagePath
    ) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val f = java.io.File(imagePath)
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(f.absolutePath, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 2160) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                android.graphics.BitmapFactory.decodeFile(f.absolutePath, opts)?.let {
                    it.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    val image = bmp ?: return
    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .drawWithContent {
                // 裁满屏幕（ContentScale.Crop 等价计算）
                val scale = maxOf(size.width / image.width, size.height / image.height)
                val dw = image.width * scale
                val dh = image.height * scale
                drawImage(
                    image = image,
                    srcOffset = androidx.compose.ui.unit.IntOffset.Zero,
                    srcSize = androidx.compose.ui.unit.IntSize(image.width, image.height),
                    dstOffset = androidx.compose.ui.unit.IntOffset(((size.width - dw) / 2f).toInt(), ((size.height - dh) / 2f).toInt()),
                    dstSize = androidx.compose.ui.unit.IntSize(dw.toInt(), dh.toInt()),
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.High
                )
                // 纸色柔纱：上半部更通透展示壁纸，底部渐浓与纸卡融为一体
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            paper.copy(alpha = if (isDark) 0.72f else 0.58f),
                            paper.copy(alpha = if (isDark) 0.78f else 0.66f),
                            paper.copy(alpha = 0.94f)
                        )
                    ),
                    size = size
                )
            }
    )
}
