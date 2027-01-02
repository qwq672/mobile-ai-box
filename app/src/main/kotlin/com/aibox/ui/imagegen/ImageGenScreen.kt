package com.aibox.ui.imagegen

import com.aibox.ui.ds.DsTopBar

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aibox.domain.cloud.image.CloudImageSupport
import com.aibox.domain.image.ImageGalleryActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 图像生成页：顶部「云端模型 | 本地模型」分段。
 * - 云端：真实生图工作台（来源供应商 Key 复用 + 独立生图模型、比例/档位、参考图白名单、可取消进度、持久化历史画廊）；
 * - 本地：保留模块检测，未接真推理前如实说明，绝不提供生成假按钮。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageGenScreen(
    onBack: () -> Unit,
    vm: ImageGenViewModel = viewModel(),
    embedded: Boolean = false
) {
    val cloud by vm.cloud.collectAsStateWithLifecycle()
    val local by vm.localUi.collectAsStateWithLifecycle()
    var tabCloud by remember { mutableStateOf(true) }
    var previewPath by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    val pickImageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { vm.addReference(it) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (!embedded) {
                DsTopBar(
                    title = { Text("图像生成", fontFamily = FontFamily.SansSerif, fontSize = 19.sp, fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    )
                )
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "segment") {
                PaperSegmented(selectedFirst = tabCloud, first = "云端模型", second = "本地模型", onSelect = { tabCloud = it })
            }

            if (tabCloud) {
                cloud.error?.let { err ->
                    item(key = "cloud_error") {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(err, fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurface)
                                TextButton(onClick = { vm.clearMessage() }, contentPadding = PaddingValues(0.dp)) { Text("收起提示") }
                            }
                        }
                    }
                }
                cloud.notice?.let { notice ->
                    item(key = "cloud_notice") {
                        Text(notice, fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }

                item(key = "source_card") {
                    PaperCard(title = "生图接口与模型") {
                        Text(
                            if (cloud.sources.isEmpty()) "尚未添加可用的云端供应商：可先在下方手填 OpenAI 兼容 Base URL，或去「模型」页添加 Agnes / OpenAI 后复用其 Key。"
                            else "复用已添加供应商的 Base URL 与 Key（聊天用什么模型不影响画图）：",
                            fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (cloud.sources.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                cloud.sources.forEach { p ->
                                    FilterChip(
                                        selected = cloud.selectedProfileId == p.id,
                                        onClick = { vm.selectSourceProfile(p.id) },
                                        label = { Text("${p.displayProviderName} · ${p.model.take(18)}", fontSize = 11.5.sp, fontFamily = FontFamily.SansSerif) }
                                    )
                                }
                                FilterChip(
                                    selected = cloud.selectedProfileId == 0L,
                                    onClick = { vm.setManualBaseUrl(cloud.baseUrl) },
                                    label = { Text("手动 Base URL", fontSize = 11.5.sp, fontFamily = FontFamily.SansSerif) }
                                )
                            }
                        }
                        if (cloud.selectedProfileId == 0L) {
                            OutlinedTextField(
                                value = cloud.baseUrl,
                                onValueChange = vm::setManualBaseUrl,
                                label = { Text("Base URL（OpenAI 兼容，如 https://apihub.agnes-ai.cn/v1）", fontSize = 12.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (cloud.baseUrl.isNotBlank()) {
                                Text(
                                    if (cloud.hasSavedKey) "API Key：已匹配到可用 Key（自动借用或已添加来源）" else "提示：当前未自动匹配到 Key；建议选上方已添加的供应商来源自动复用其 Key。",
                                    fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("生图模型", fontFamily = FontFamily.SansSerif, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text(
                                if (CloudImageSupport.supportsImg2Img(cloud.baseUrl, cloud.model)) "支持参考图 / img2img" else "仅文生图（或不在 img2img 白名单）",
                                fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CloudImageSupport.suggestedModels(cloud.baseUrl).forEach { m ->
                                FilterChip(selected = cloud.model == m, onClick = { vm.setModel(m) }, label = { Text(m, fontSize = 12.sp) })
                            }
                        }
                        OutlinedTextField(
                            value = cloud.model,
                            onValueChange = vm::setModel,
                            label = { Text("生图模型 ID（独立于聊天模型）", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(onClick = { vm.saveAsDefaultForTools() }) {
                            Text("同步为对话默认生图模型", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                        }
                    }
                }

                item(key = "prompt_card") {
                    PaperCard(title = "提示词与画面参数") {
                        OutlinedTextField(
                            value = cloud.prompt,
                            onValueChange = vm::setPrompt,
                            placeholder = { Text("描述想要生成的画面：主体、场景、风格、构图、光线…", fontFamily = FontFamily.SansSerif) },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("画面比例（云端按接口映射尺寸，不显示 SD 的 steps / CFG / 采样器）", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CloudImageSupport.RATIOS.forEach { r ->
                                FilterChip(selected = cloud.ratio == r, onClick = { vm.setRatio(r) }, label = { Text(r) })
                            }
                        }
                        if (CloudImageSupport.isAgnes(cloud.baseUrl, cloud.model)) {
                            Text("Agnes 分辨率档位（配合上方 ratio 指定比例）", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("1K", "2K", "3K", "4K").forEach { t ->
                                    FilterChip(selected = cloud.sizeTier == t, onClick = { vm.setSizeTier(t) }, label = { Text(t) })
                                }
                            }
                            Text("Agnes Image 2.5 Flash 当前官方限时免费（以官方定价页为准）；2.5 遇 5xx 自动降级一次 2.1-flash。", fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        if (CloudImageSupport.supportsImg2Img(cloud.baseUrl, cloud.model)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("参考图（可选，img2img / 多图参考）", fontFamily = FontFamily.SansSerif, fontSize = 13.sp)
                                    Text("不传参考图时走纯文生图；添加参考图后自动作为图生图输入。", fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                OutlinedButton(onClick = { pickImageLauncher.launch("image/*") }, enabled = !cloud.generating) {
                                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text("选图", fontSize = 12.sp)
                                }
                            }
                            if (cloud.references.isNotEmpty()) {
                                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    cloud.references.forEach { p ->
                                        Box {
                                            LocalBitmapImage(p, Modifier.size(84.dp).clip(RoundedCornerShape(10.dp)))
                                            IconButton(
                                                onClick = { vm.removeReference(p) },
                                                modifier = Modifier.size(26.dp).align(Alignment.TopEnd)
                                                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(13.dp))
                                            ) {
                                                Icon(Icons.Outlined.Close, contentDescription = "移除参考图", tint = Color.White, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.size(4.dp))
                        if (!cloud.generating) {
                            Button(onClick = { vm.generate() }, enabled = cloud.prompt.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)) {
                                Text(if (cloud.references.isNotEmpty()) "基于参考图生成" else "生成图片", fontFamily = FontFamily.SansSerif)
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(cloud.stage.ifBlank { "生成中…" }, fontFamily = FontFamily.SansSerif, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                    TextButton(onClick = { vm.cancelGeneration() }) { Text("取消") }
                                }
                            }
                        }
                    }
                }

                item(key = "history_header") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("历史画廊", fontFamily = FontFamily.SansSerif, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text("${cloud.history.size} 组（真实持久化）", fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (cloud.history.isEmpty()) {
                    item(key = "history_empty") {
                        Text("还没有生成记录。填写提示词点上方「生成图片」，结果会保存在这里。", fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    // key 带上下标：批量/同毫秒生成时 createdAt 可能重复，重复 key 会直接抛异常闪退
                    itemsIndexed(cloud.history, key = { idx, entry -> "img_${entry.createdAt}_$idx" }) { _, entry ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(entry.model, fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                                    Text(entry.ratio, fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(entry.prompt, fontFamily = FontFamily.SansSerif, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    entry.paths.forEach { p ->
                                        LocalBitmapImage(p, Modifier.size(168.dp).clip(RoundedCornerShape(10.dp)).clickable { previewPath = p })
                                    }
                                }
                                if (entry.note.isNotBlank()) Text(entry.note, fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            } else {
                item(key = "local_status") {
                    PaperCard(title = "本地生图引擎状态") {
                        Text("sd.cpp 版本：${vm.sdCppVersion}（可用=${vm.sdCppAvailable}）", fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp)
                        val mod = local.module
                        Text(
                            if (mod != null) "已检测到图像模块：${mod.displayName}（${mod.packageName}）"
                            else "未检测到已安装的 IMAGE_GEN_MODULE 图像生成模块。",
                            fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp
                        )
                        Text("MNN 推理框架模块：${if (local.mnnModule != null) local.mnnModule!!.displayName else "未安装"}", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = { vm.rescan() }, enabled = !local.scanning) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (local.scanning) "扫描中…" else "重新扫描模块")
                        }
                    }
                }
                item(key = "local_honest") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    ) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                            Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "本地端侧生图尚未接通真实推理管线（模型权重、NPU/MNN 执行图与采样调度仍在模块层建设中）。" +
                                    "为避免假出图误导用户，本地模式当前不提供「生成」按钮。需要立即使用请切回上方「云端模型」。",
                                fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item(key = "bottom_space") { Spacer(Modifier.size(24.dp)) }
        }
    }

    previewPath?.let { path ->
        ImageDetailDialog(
            path = path,
            canImg2Img = CloudImageSupport.supportsImg2Img(cloud.baseUrl, cloud.model),
            onDismiss = { previewPath = null },
            onUseForEdit = {
                vm.useForImg2Img(path)
                previewPath = null
                tabCloud = true
            }
        )
    }
}

@Composable
private fun LocalBitmapImage(path: String, modifier: Modifier = Modifier) {
    val bmp by produceState<android.graphics.Bitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(path) }.getOrNull() }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        if (bmp != null) Image(bitmap = bmp!!.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Outlined.Image, contentDescription = "图片加载失败", tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ImageDetailDialog(path: String, canImg2Img: Boolean, onDismiss: () -> Unit, onUseForEdit: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 16.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("生成图片预览", fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = "关闭") }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val full by produceState<android.graphics.Bitmap?>(null, path) {
                    value = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(path) }.getOrNull() }
                }
                if (full != null) Image(bitmap = full!!.asImageBitmap(), contentDescription = "大图", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                else Text("图片文件已不存在", color = MaterialTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        val r = ImageGalleryActions.saveToAlbum(context, path)
                        Toast.makeText(context, r.getOrNull() ?: r.reasonOrNull() ?: "保存失败", Toast.LENGTH_LONG).show()
                    }
                }) { Text("保存相册") }
                Button(onClick = {
                    val r = ImageGalleryActions.shareImage(context, path)
                    r.reasonOrNull()?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                }) { Text("分享") }
                if (canImg2Img) OutlinedButton(onClick = onUseForEdit) { Text("用此图继续生成") }
            }
        }
    }
}

@Composable
private fun PaperSegmented(selectedFirst: Boolean, first: String, second: String, onSelect: (Boolean) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(3.dp)) {
            listOf(true to first, false to second).forEach { (isFirst, label) ->
                val active = selectedFirst == isFirst
                Box(
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(19.dp))
                        .background(if (active) MaterialTheme.colorScheme.background else Color.Transparent)
                        .clickable { onSelect(isFirst) }.padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label, fontFamily = FontFamily.SansSerif, fontSize = 13.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun PaperCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontFamily = FontFamily.SansSerif, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}
