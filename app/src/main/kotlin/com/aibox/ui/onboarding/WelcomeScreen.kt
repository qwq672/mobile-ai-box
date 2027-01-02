package com.aibox.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.AIBoxApp
import com.aibox.ui.components.AIBoxIcons
import com.aibox.ui.nav.Dest
import com.aibox.ui.theme.LocalReduceMotion
import com.aibox.ui.theme.MotionSpec
import com.aibox.ui.theme.SquircleShape
import com.aibox.ui.theme.squircleExponentFor
import kotlinx.coroutines.launch

/**
 * 新手引导（4 步，可跳过；设置 → 关于 → 重新体验欢迎页可反复观看）：
 * 1. 欢迎
 * 2. 推荐本地模型（一键去模型页下载）
 * 3. 外观与圆角（当场可调，实时预览）
 * 4. 云端模型与工具 API（可选配置，一键跳转）
 */
@Composable
fun WelcomeScreen(onDone: (String?) -> Unit) {
    val reduceMotion = LocalReduceMotion.current
    val settings = remember { AIBoxApp.instance.container.settingsRepository }
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableStateOf(0) }
    val totalSteps = 4

    val darkMode by settings.darkTheme.collectAsState(initial = "system")
    val cornerScale by settings.cornerScale.collectAsState(initial = 1f)

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // 顶部：分段进度 + 跳过（老手一步直达）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 12.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    repeat(totalSteps) { i ->
                        val active = i <= step
                        val segColor by androidx.compose.animation.animateColorAsState(
                            targetValue = if (active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            animationSpec = tween(MotionSpec.shortMs, easing = MotionSpec.enterEasing),
                            label = "welcomeSeg$i"
                        )
                        Box(
                            Modifier
                                .weight(1f)
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(segColor)
                        )
                    }
                }
                if (step < totalSteps - 1) {
                    TextButton(onClick = { onDone(null) }) {
                        Text(
                            "跳过",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Spacer(Modifier.width(64.dp))
                }
            }

            AnimatedContent(
                targetState = step,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                transitionSpec = {
                    val forward = targetState > initialState
                    if (reduceMotion) {
                        fadeIn(tween(MotionSpec.shortMs, easing = MotionSpec.enterEasing)) togetherWith
                            fadeOut(tween(MotionSpec.shortMs, easing = MotionSpec.enterEasing))
                    } else {
                        (fadeIn(tween(MotionSpec.emphasisMs, easing = MotionSpec.enterEasing)) +
                            slideInHorizontally(tween(MotionSpec.emphasisMs, easing = MotionSpec.moveEasing)) { if (forward) it / 10 else -it / 10 }) togetherWith
                            (fadeOut(tween(MotionSpec.shortMs, easing = MotionSpec.enterEasing)) +
                                slideOutHorizontally(tween(MotionSpec.shortMs, easing = MotionSpec.enterEasing)) { if (forward) -it / 12 else it / 12 })
                    }
                },
                label = "welcomeStep"
            ) { page ->
                when (page) {
                    0 -> StepWelcome()
                    1 -> StepModel(onGoModels = { onDone(Dest.Models.route) })
                    2 -> StepAppearance(
                        darkMode = darkMode,
                        onDarkMode = { m -> scope.launch { settings.setDarkTheme(m) } },
                        cornerScale = cornerScale,
                        onCornerScale = { s -> scope.launch { settings.setCornerScale(s) } }
                    )
                    else -> StepCloudAndTools(
                        onGoCloud = { onDone(Dest.Models.route) },
                        onGoTools = { onDone(Dest.ToolSettings.route) }
                    )
                }
            }

            // 底部：上一步 + 主按钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (step > 0) {
                    TextButton(onClick = { step -= 1 }) {
                        Text("上一步", fontSize = 14.sp)
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = {
                        if (step < totalSteps - 1) step += 1 else onDone(null)
                    },
                    modifier = Modifier.height(48.dp),
                    shape = MaterialTheme.shapes.large
                ) {
                    Text(
                        if (step < totalSteps - 1) "下一步" else "开始使用",
                        style = MaterialTheme.typography.titleSmall
                    )
                }
            }
        }
    }
}

@Composable
private fun StepWelcome() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(28.dp))
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                AIBoxIcons.Sparkle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(30.dp)
            )
        }
        Text(
            "欢迎使用 AIBox",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            "模型跑在你的手机上。不联网也能聊，数据不出设备。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        WelcomePoint(AIBoxIcons.Chip, "本地离线推理", "下载一个量化模型即可断网聊天；有 NPU 的机型自动用 HTP 加速。")
        WelcomePoint(AIBoxIcons.Wrench, "需要时再开工具", "联网搜索、计算器、文件、邮件等工具按需启用，高级工具默认关闭。")
        WelcomePoint(AIBoxIcons.Cloud, "也能接云端", "不想下模型？填入云端模型与 API Key 同样可以使用全部对话功能。")
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun WelcomePoint(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onBackground)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StepModel(onGoModels: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(24.dp))
        Text(
            "先准备一个本地模型",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            "第一次建议选 1B–4B 的量化模型（Q4_K_M / Q4_0），加载快、占用内存小。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        InfoCard(
            icon = AIBoxIcons.Chip,
            title = "Qwen2.5-1.5B-Instruct",
            body = "轻量、响应快，适合老机型与日常聊天；工具调用已适配。"
        )
        InfoCard(
            icon = AIBoxIcons.Sparkle,
            title = "Qwen3.5-2B",
            body = "支持思考模式与视觉输入，NPU 预填充更快，综合体验更均衡。"
        )
        Text(
            "在「模型」页搜索或下载推荐模型，也可以从本地文件导入 GGUF。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        Button(
            onClick = onGoModels,
            modifier = Modifier.fillMaxWidth().height(46.dp),
            shape = MaterialTheme.shapes.large
        ) {
            Text("去模型页下载", style = MaterialTheme.typography.titleSmall)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun StepAppearance(
    darkMode: String,
    onDarkMode: (String) -> Unit,
    cornerScale: Float,
    onCornerScale: (Float) -> Unit
) {
    var localCorner by remember { mutableStateOf(cornerScale) }
    androidx.compose.runtime.LaunchedEffect(cornerScale) { localCorner = cornerScale }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(24.dp))
        Text(
            "调成你喜欢的样子",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            "先选深浅色与圆角大小，之后随时可以在 设置 → 外观 里再改。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        Text("深浅色", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onBackground)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色").forEach { (key, label) ->
                val selected = darkMode == key
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerLow
                        )
                        .border(
                            1.dp,
                            if (selected) Color.Transparent else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape
                        )
                        .clickable { onDarkMode(key) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        fontSize = 13.sp,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("圆角大小", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.weight(1f))
            Text(
                "%.2fx".format(java.util.Locale.US, localCorner),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = localCorner,
            onValueChange = { localCorner = it },
            onValueChangeFinished = { onCornerScale(localCorner) },
            valueRange = 0.5f..1.6f,
            steps = 10
        )
        // 实时圆角预览
        val previewR = (20f * localCorner).coerceIn(8f, 32f).dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .clip(SquircleShape(previewR, squircleExponentFor(20.dp, localCorner)))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    SquircleShape(previewR, squircleExponentFor(20.dp, localCorner))
                )
                .padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(SquircleShape((12f * localCorner).coerceIn(4f, 17f).dp, squircleExponentFor(10.dp, localCorner)))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("圆角预览", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    Text("这只是示意，整机界面会同步跟随", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun StepCloudAndTools(onGoCloud: () -> Unit, onGoTools: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(24.dp))
        Text(
            "可选：云端模型与工具 API",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            "完全本地也能用；想用云端模型或联网搜索、地图等工具时，再填对应的 API Key 即可。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        ClickableCard(
            icon = AIBoxIcons.Cloud,
            title = "配置云端模型",
            body = "DeepSeek、Kimi、OpenAI 等预置供应商，填 Key 即可使用。",
            onClick = onGoCloud
        )
        ClickableCard(
            icon = AIBoxIcons.Wrench,
            title = "配置工具与 API",
            body = "联网搜索、地图、邮件等工具按需开启；高级工具默认关闭更安全。",
            onClick = onGoTools
        )
        Text(
            "这些都可以以后在「设置」里随时补充，不影响现在开始使用。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun InfoCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), MaterialTheme.shapes.large)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ClickableCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(
            AIBoxIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}
