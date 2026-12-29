package com.aibox.ui.chat

import com.aibox.R

/**
 * 圆润笔触的过程图标资源（VectorDrawable XML，strokeLineCap=round、strokeLineJoin=round，1.85 线宽）。
 */
internal fun processToolIconRes(toolId: String): Int = when (toolId) {
    "web_search" -> R.drawable.ic_proc_search
    "url_reader", "native_web_search" -> R.drawable.ic_proc_globe
    "linux_exec", "shell" -> R.drawable.ic_proc_terminal
    "file_read", "file_write" -> R.drawable.ic_proc_file
    "generate_image", "edit_image" -> R.drawable.ic_proc_image
    "calculator" -> R.drawable.ic_proc_calc
    "gps", "location" -> R.drawable.ic_proc_compass
    "datetime" -> R.drawable.ic_proc_clock
    else -> R.drawable.ic_proc_cube
}

internal fun processToolVerb(toolId: String): String = when (toolId) {
    "web_search" -> "搜索网页"
    "url_reader", "native_web_search" -> "读取网页"
    "linux_exec", "shell" -> "运行命令"
    "file_read" -> "读取文件"
    "file_write" -> "修改文件"
    "generate_image" -> "生成图片"
    "edit_image" -> "编辑图片"
    "datetime" -> "获取时间"
    "calculator" -> "计算"
    "gps", "location" -> "获取位置"
    else -> "调用工具"
}
