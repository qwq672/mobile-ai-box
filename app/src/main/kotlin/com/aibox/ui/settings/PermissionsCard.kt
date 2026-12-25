package com.aibox.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aibox.ui.components.unified.cardListItemColors

private class PermissionRowData(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val title: String,
    val purpose: String,
    val granted: Boolean,
    val onClick: () -> Unit
)

/**
 * 权限行列表（**不含外层 Card**），供「数据与权限」分组卡片内嵌使用。
 *
 * - 行样式与 QuickEntryRow 一致（ListItem + 24dp primary 图标 + titleSmall + bodySmall），
 *   圆角 / hairline / 底色统一由外层 Card 提供，不再两张风格不同的卡拼在一起；
 * - 副标题只说明权限用途，授权状态统一在右侧用「已授权 / 去开启」表达，不重复啰嗦；
 * - 从系统设置页或系统授权弹窗返回（ON_RESUME）自动刷新状态，文件管理授权不再停留在旧值；
 * - 已授权的行点击跳系统应用详情页方便撤回；未授权的行点击发起系统授权。
 */
@Composable
fun PermissionsRows(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var locationGranted by remember { mutableStateOf(hasLocation(context)) }
    var fileGranted by remember { mutableStateOf(hasFileAccess(context)) }
    var micGranted by remember { mutableStateOf(hasRuntimePermission(context, Manifest.permission.RECORD_AUDIO)) }
    var notificationGranted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 33 || hasRuntimePermission(context, Manifest.permission.POST_NOTIFICATIONS))
    }

    fun refreshAll() {
        locationGranted = hasLocation(context)
        fileGranted = hasFileAccess(context)
        micGranted = hasRuntimePermission(context, Manifest.permission.RECORD_AUDIO)
        notificationGranted = Build.VERSION.SDK_INT < 33 ||
            hasRuntimePermission(context, Manifest.permission.POST_NOTIFICATIONS)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshAll()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val runtimeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshAll() }

    val openAppSettings = {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            )
        }
        Unit
    }

    val rows = buildList {
        add(
            PermissionRowData(
                icon = Icons.Outlined.LocationOn,
                title = "位置权限",
                purpose = "GPS 定位工具调用时读取位置",
                granted = locationGranted
            ) {
                if (locationGranted) {
                    openAppSettings()
                } else {
                    runtimeLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }
            }
        )
        add(
            PermissionRowData(
                icon = Icons.Outlined.Folder,
                title = "文件管理权限",
                purpose = "导入 / 导出模型与用户选择的文件",
                granted = fileGranted
            ) {
                if (fileGranted) {
                    openAppSettings()
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }.onFailure {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        }
                    }
                } else {
                    runtimeLauncher.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE))
                }
            }
        )
        add(
            PermissionRowData(
                icon = Icons.Outlined.Mic,
                title = "麦克风权限",
                purpose = "语音输入与语音对话",
                granted = micGranted
            ) {
                if (micGranted) openAppSettings()
                else runtimeLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            }
        )
        if (Build.VERSION.SDK_INT >= 33) {
            add(
                PermissionRowData(
                    icon = Icons.Outlined.Notifications,
                    title = "通知权限",
                    purpose = "下载完成与长任务提醒",
                    granted = notificationGranted
                ) {
                    if (notificationGranted) openAppSettings()
                    else runtimeLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                }
            )
        }
    }

    androidx.compose.foundation.layout.Column(modifier) {
    rows.forEachIndexed { index, item ->
        if (index > 0) {
            // 48dp = 左内边距 16 + 图标 20 + 间距 12，分割线精确对齐文字左缘
            HorizontalDivider(
                modifier = Modifier.padding(start = 48.dp, end = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(onClick = item.onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                item.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.88f),
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                item.title,
                fontFamily = FontFamily.SansSerif,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                if (item.granted) "已授权" else "去开启",
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                color = if (item.granted) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.primary,
                maxLines = 1
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Outlined.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)
            )
        }
    }
    }
}

private fun hasRuntimePermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun hasLocation(context: Context): Boolean =
    hasRuntimePermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
        hasRuntimePermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)

private fun hasFileAccess(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        hasRuntimePermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)
    }
