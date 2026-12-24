package com.aibox.ui.components.unified

import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 卡片内 ListItem 通用配色：背景透明。
 *
 * 根因：Material3 `ListItem` 默认 containerColor = `surface`（本主题深色 #121212，
 * 与页面背景同色），其内部 Surface 不透明，会把外层 `Card` 的
 * `surfaceContainerLow`（#1A1A1A）底色盖掉；当外层 Column 带 vertical padding 时，
 * 未被 ListItem 覆盖的上下区域各露出一条 8dp 的卡片底色带（肉眼见为卡片上下的异色横梁），
 * 而卡片主体与页面背景融为一体。
 *
 * 所有放在 Card / Surface 等有色容器内的 ListItem 应使用此配色，让行透出容器底色。
 */
@Composable
fun cardListItemColors() = ListItemDefaults.colors(containerColor = Color.Transparent)
