package com.aibox.ui.ds

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * 统一顶栏骨架与按钮（纸感仪器规范）。
 *
 * 为什么不用 Material3 TopAppBar 的槽位容器：
 * - M3 TopAppBar 内部对 navigationIcon / actions 有 4.dp 的固定槽位偏移，加上 IconButton 48dp
 *   触控框的内边距后，左右两侧图标的视觉留白不一致（用户实测反馈"按钮距离屏幕边缘有点歪"）。
 * - 本组件采用普通 Row 显式布局：外层左右各 10.dp，标题槽固定 horizontal 8.dp，左右两端零差异。
 * - 总高度保持 64.dp + statusBars inset，与 M3 TopAppBar 完全一致，替换后 Scaffold 的 contentPadding 不跳变。
 * - 毛玻璃/渐进模糊由调用方在 [modifier] 上挂 dsProgressiveGlass 提供（此时 colors.containerColor 应为
 *   Color.Transparent）；非透明纸面顶栏自动画一条 drawBehind 底部分隔细线（不占布局高度）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DsTopBar(
    modifier: Modifier = Modifier,
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    colors: TopAppBarColors = TopAppBarDefaults.topAppBarColors(),
    windowInsets: WindowInsets = WindowInsets.statusBars
) {
    val showHairline = colors.containerColor != Color.Transparent && colors.containerColor.alpha > 0.5f
    val hairlineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.containerColor)
            .windowInsetsPadding(windowInsets)
            .drawBehind {
                if (showHairline) {
                    drawLine(
                        color = hairlineColor,
                        start = Offset(0f, size.height),
                        end = Offset(size.width, size.height),
                        strokeWidth = 1f
                    )
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CompositionLocalProvider(
                    LocalContentColor provides colors.navigationIconContentColor,
                    content = navigationIcon
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                CompositionLocalProvider(
                    LocalContentColor provides colors.titleContentColor,
                    content = title
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                CompositionLocalProvider(LocalContentColor provides colors.actionIconContentColor) {
                    actions()
                }
            }
        }
    }
}

/**
 * 统一顶栏按钮：40dp 触控框 + 20dp 图标，无永久圆遮罩、无独立毛玻璃小圆片；
 * 只保留方角（8.dp）裁剪内的按压涟漪，透明底让整排按钮视觉完全一致。
 */
@Composable
fun DsTopBarButton(
    icon: ImageVector,
    desc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        )
    }
}
