package com.aibox.linux.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.aibox.linux.sandbox.CapabilityManager
import com.aibox.linux.sandbox.DesktopSession
import com.aibox.linux.sandbox.SandboxConfig
import com.aibox.linux.sandbox.SandboxForegroundService
import com.aibox.linux.sandbox.SandboxHolder
import com.aibox.linux.sandbox.SandboxRuntime
import com.aibox.linux.sandbox.SessionArbiter
import com.aibox.linux.shell.ExecResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 完整沙盒 UI —— 100% 在插件侧，宿主零预留。
 *
 * 覆盖：
 *  - 底座安装（95MB 断点续传 + sha256 + 解包）与卸载/清缓存
 *  - 工具分层安装（P0/P1、桌面栈、P2 按需）
 *  - 终端域（显式授权 + 审计 + 历史命令）
 *  - 桌面域（Xvfb/Chromium/VNC 启停、CDP 截图、DOM 快照、关键节点风险检测）
 *  - 会话仲裁（「我来接手」/「交还 AI」）
 *
 * 注意：所有回调都可能来自 IO 线程，统一走 [append] 的线程安全分支。
 */
class SandboxActivity : Activity() {

    private lateinit var runtime: SandboxRuntime
    private lateinit var desktop: DesktopSession
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private lateinit var statusText: TextView
    private lateinit var output: TextView
    private lateinit var input: EditText
    private lateinit var preview: ImageView
    private lateinit var installBtn: Button
    private lateinit var bootBtn: Button
    private lateinit var desktopPkgBtn: Button
    private lateinit var p2Btn: Button
    private lateinit var uninstallBtn: Button
    private lateinit var clearDlBtn: Button
    private lateinit var desktopBtn: Button
    private lateinit var screenshotBtn: Button
    private lateinit var domBtn: Button
    private lateinit var takeoverBtn: Button
    private lateinit var vncBtn: Button
    private lateinit var runBtn: Button
    private val history = mutableListOf<String>()
    private var historyIndex = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "AIBox Linux 沙盒 ${SandboxConfig.VERSION}"
        runtime = SandboxHolder.runtime(applicationContext)
        desktop = SandboxHolder.desktop(applicationContext)

        requestNotificationPermissionIfNeeded()

        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val root = ScrollView(this).apply { setBackgroundColor(0xFF14161A.toInt()) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(24))
        }
        root.addView(col)

        statusText = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFF9AA0A6.toInt())
            setPadding(0, 0, 0, dp(8))
        }
        col.addView(statusText)

        fun row(vararg buttons: Button) {
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                buttons.forEach { addView(it, lp(dp(8), dp(4))) }
            })
        }

        installBtn = btn("安装底座")
        bootBtn = btn("装 P0/P1")
        desktopPkgBtn = btn("装桌面栈(大)")
        p2Btn = btn("装 P2")
        uninstallBtn = btn("卸载底座")
        clearDlBtn = btn("清缓存")
        desktopBtn = btn("启动桌面")
        screenshotBtn = btn("截图检查")
        domBtn = btn("DOM 快照")
        takeoverBtn = btn("我来接手")
        val handBackBtn = btn("交还 AI")
        vncBtn = btn("复制 VNC 地址")
        val importBtn = btn("导入文件到 inbox")
        val openOutboxBtn = btn("outbox 产物")
        runBtn = btn("执行")

        row(installBtn, bootBtn, desktopPkgBtn)
        row(p2Btn, uninstallBtn, clearDlBtn)
        row(desktopBtn, screenshotBtn, domBtn)
        row(takeoverBtn, handBackBtn, vncBtn)
        row(importBtn, openOutboxBtn)

        preview = ImageView(this).apply {
            adjustViewBounds = true
            maxHeight = dp(220)
            scaleType = ImageView.ScaleType.FIT_START
            visibility = ImageView.GONE
        }
        col.addView(preview)

        output = TextView(this).apply {
            text = "aibox-sandbox$ 就绪\n"
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFE8EAED.toInt())
            setBackgroundColor(0xFF202124.toInt())
            setPadding(dp(10), dp(10), dp(10), dp(10))
            movementMethod = ScrollingMovementMethod()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(240)
            ).apply { setMargins(0, dp(10), 0, dp(8)) }
        }
        col.addView(output)

        val inputRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        input = EditText(this).apply {
            hint = "Linux 命令（如：uname -a、jq --version、rg --version）"
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        inputRow.addView(input)
        inputRow.addView(runBtn, lp(dp(8), 0))
        col.addView(inputRow)

        installBtn.setOnClickListener { onInstall() }
        bootBtn.setOnClickListener { onBootstrap() }
        desktopPkgBtn.setOnClickListener { onInstallDesktopStack() }
        p2Btn.setOnClickListener { onInstallP2() }
        uninstallBtn.setOnClickListener { onUninstall() }
        clearDlBtn.setOnClickListener { onClearDownloads() }
        desktopBtn.setOnClickListener { onToggleDesktop() }
        screenshotBtn.setOnClickListener { onScreenshot() }
        domBtn.setOnClickListener { onDomSnapshot() }
        takeoverBtn.setOnClickListener {
            desktop.arbiter.takeOver()
            append("已切到人工接管，AI 的 CDP 输入暂停\n")
            refreshStatus()
        }
        handBackBtn.setOnClickListener {
            desktop.arbiter.handBackToAi()
            append("已交还 AI 独占（AI 将重新取 DOM 快照）\n")
            refreshStatus()
        }
        vncBtn.setOnClickListener {
            val text = "127.0.0.1:${SandboxConfig.VNC_PORT}（仅本机回环）"
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("aibox-vnc", text))
            Toast.makeText(this, "已复制 VNC 地址：$text", Toast.LENGTH_SHORT).show()
            append("VNC 地址：$text（用外部 VNC 客户端连接本机回环）\n")
        }
        importBtn.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            runCatching { startActivityForResult(intent, REQ_IMPORT_FILE) }
                .onFailure { toast("无法打开文件选择器：${it.message}") }
        }
        openOutboxBtn.setOnClickListener {
            val outbox = SandboxConfig.layout(filesDir).outbox.apply { mkdirs() }
            val files = outbox.listFiles().orEmpty().sortedBy { it.name }
            if (files.isEmpty()) {
                append("outbox 暂无产物。提示：可在命令里写文件到 outbox/（如 echo hi > outbox/a.txt）\n")
            } else {
                append("outbox 产物列表（${files.size}）：\n" + files.joinToString("\n") { "  ${it.name}  (${it.length()} B)" } + "\n")
            }
        }
        runBtn.setOnClickListener { onRunCommand() }
        input.setOnEditorActionListener { _, _, _ -> onRunCommand(); true }
        input.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (history.isNotEmpty() && historyIndex > 0) {
                        historyIndex--
                        input.setText(history[historyIndex])
                        input.setSelection(input.text.length)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (historyIndex < history.size - 1) {
                        historyIndex++
                        input.setText(history[historyIndex])
                        input.setSelection(input.text.length)
                    } else {
                        historyIndex = history.size
                        input.setText("")
                    }
                    true
                }
                else -> false
            }
        }

        setContentView(root)
        refreshStatus()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001) }
        }
    }

    private fun btn(label: String) = Button(this).apply { text = label }

    private fun lp(left: Int, top: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(left, top, 0, 0) }

    private fun refreshStatus() {
        statusText.text = buildString {
            append("底座：").append(runtime.state.name)
            append("  |  桌面：").append(if (desktop.running) "运行中" else "未启动")
            append("  |  输入归属：").append(
                if (desktop.arbiter.currentOwner == SessionArbiter.Owner.HUMAN_OWNED) "人" else "AI"
            )
            append("\n目录：").append(runtime.layout.root.absolutePath)
            append("  |  VNC 回环 127.0.0.1:").append(SandboxConfig.VNC_PORT)
            append("\nCDP 127.0.0.1:").append(SandboxConfig.CDP_PORT)
            runtime.lastError?.let { append("\n上次错误：").append(it) }
        }
        val ready = runtime.state == SandboxRuntime.State.READY
        val idle = runtime.state != SandboxRuntime.State.INSTALLING &&
            runtime.state != SandboxRuntime.State.BOOTSTRAPPING
        installBtn.isEnabled = idle && runtime.state != SandboxRuntime.State.READY
        bootBtn.isEnabled = ready
        desktopPkgBtn.isEnabled = ready
        p2Btn.isEnabled = ready
        uninstallBtn.isEnabled = idle && runtime.state != SandboxRuntime.State.NOT_INSTALLED
        clearDlBtn.isEnabled = idle
        desktopBtn.isEnabled = idle && (runtime.state == SandboxRuntime.State.READY || desktop.running)
        desktopBtn.text = if (desktop.running) "停止桌面" else "启动桌面"
        screenshotBtn.isEnabled = desktop.running
        domBtn.isEnabled = desktop.running
        takeoverBtn.text = if (desktop.arbiter.currentOwner == SessionArbiter.Owner.HUMAN_OWNED)
            "人工接管中" else "我来接手"
    }

    private fun onInstall() = scope.launch {
        installBtn.isEnabled = false
        append("开始安装底座（约 95MB，支持断点续传与 sha256 校验）\n")
        try {
            runtime.install { progress, stage -> append("$stage ${progress.percent}%\n") }
            append("底座安装完成：Debian bookworm arm64 + Termux proot\n")
            toast("底座就绪")
        } catch (t: Throwable) {
            append("安装失败：${t.message}\n")
            toast("安装失败: ${t.message}")
        }
        refreshStatus()
    }

    private fun onBootstrap() = scope.launch {
        bootBtn.isEnabled = false
        append("安装 P0/P1 工具与 Python3（首次需要几分钟）\n")
        val result = withContext(Dispatchers.IO) {
            runtime.bootstrap(includeDesktop = false) { append(it + "\n") }
        }
        append("boot 结束 exit=${result.exitCode}\n")
        refreshStatus()
    }

    private fun onInstallDesktopStack() = scope.launch {
        desktopPkgBtn.isEnabled = false
        append("安装桌面栈（Chromium/Xvfb/Openbox/tint2/x11vnc，200–400MB，耗时较长）\n")
        val result = withContext(Dispatchers.IO) {
            runtime.installDesktopStack { append(it + "\n") }
        }
        append("桌面栈安装结束 exit=${result.exitCode}\n")
        refreshStatus()
    }

    private fun onInstallP2() = scope.launch {
        p2Btn.isEnabled = false
        append("安装 P2 按需工具（yt-dlp/aria2/httpie/bat/rsync）\n")
        val result = withContext(Dispatchers.IO) {
            runtime.installOptional { append(it + "\n") }
        }
        append("P2 安装结束 exit=${result.exitCode}\n")
        refreshStatus()
    }

    private fun onUninstall() = scope.launch {
        if (desktop.running) {
            desktop.stop()
            stopService(Intent(this@SandboxActivity, SandboxForegroundService::class.java))
        }
        withContext(Dispatchers.IO) { runtime.uninstallWorkspaceOnly() }
        append("底座已卸载（workspace 数据保留）\n")
        refreshStatus()
    }

    private fun onClearDownloads() = scope.launch {
        val bytes = withContext(Dispatchers.IO) { runtime.clearDownloads() }
        append("已清理下载缓存：${bytes / 1024 / 1024} MB\n")
        refreshStatus()
    }

    private fun onToggleDesktop() {
        if (desktop.running) {
            scope.launch {
                withContext(Dispatchers.IO) { desktop.stop() }
                stopService(Intent(this@SandboxActivity, SandboxForegroundService::class.java))
                append("桌面会话已停止\n")
                refreshStatus()
            }
        } else {
            scope.launch {
                desktopBtn.isEnabled = false
                append("启动 Xvfb + Openbox/tint2 + Chromium + x11vnc（仅回环）\n")
                val res = withContext(Dispatchers.IO) { desktop.start() }
                append(res.stdout + res.stderr + "\n")
                if (res.ok) {
                    val ok = withContext(Dispatchers.IO) { desktop.waitForCdp() }
                    append(
                        if (ok) "CDP 已就绪（127.0.0.1:${SandboxConfig.CDP_PORT}）\n"
                        else "CDP 未就绪：请确认已安装桌面栈（Chromium/Xvfb）\n"
                    )
                    if (ok) startForegroundService(Intent(this@SandboxActivity, SandboxForegroundService::class.java))
                }
                refreshStatus()
            }
        }
        refreshStatus()
    }

    private fun onScreenshot() = scope.launch {
        screenshotBtn.isEnabled = false
        val (image, risk) = withContext(Dispatchers.IO) { desktop.captureForHuman() }
        if (image != null) {
            val bytes = android.util.Base64.decode(image, android.util.Base64.DEFAULT)
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            preview.setImageBitmap(bmp)
            preview.visibility = ImageView.VISIBLE
            withContext(Dispatchers.IO) {
                desktop.saveArtifact("screenshot-${System.currentTimeMillis()}.png", image)
            }
            append("已截图并留档到 workspace/artifacts/\n")
            if (risk) {
                desktop.arbiter.takeOver("截图检测到风险信号（验证码/登录/支付）")
                append("检测到需要人辅助的画面（验证码/登录/支付），已切到人工接管\n")
            }
        } else {
            append("截图失败：CDP 未连接或页面未就绪\n")
        }
        refreshStatus()
    }

    private fun onDomSnapshot() = scope.launch {
        val dom = withContext(Dispatchers.IO) { desktop.domSnapshot(4000) }
        if (dom.isNullOrEmpty()) {
            append("DOM 快照失败：CDP 未连接\n")
        } else {
            append("---- DOM 快照（前 4000 字符）----\n$dom\n----\n")
            if (desktop.arbiter.shouldRequestTakeover(dom)) {
                append("DOM 命中风险词（验证码/登录/支付），建议点「我来接手」\n")
            }
        }
        refreshStatus()
    }

    private fun onRunCommand() {
        val cmd = input.text.toString().trim()
        if (cmd.isEmpty()) return
        input.text.clear()
        history.add(cmd)
        historyIndex = history.size
        append("aibox-sandbox$ $cmd\n")
        scope.launch {
            val result: ExecResult = withContext(Dispatchers.IO) {
                runtime.executor.execAs(cmd, CapabilityManager.Actor.HUMAN)
            }
            val body = buildString {
                if (result.stdout.isNotEmpty()) append(result.stdout)
                if (result.stderr.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append("[stderr] ").append(result.stderr)
                }
                append("\n[exit=${result.exitCode}, ${result.elapsedMs}ms]\n")
            }
            append(body)
            if (!result.ok) toast("exit=${result.exitCode}")
        }
    }

    private fun append(text: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) appendOnUi(text)
        else runOnUiThread { appendOnUi(text) }
    }

    private fun appendOnUi(text: String) {
        output.append(text)
        // 输出上限保护，避免长任务把 TextView 撑爆
        if (output.text.length > MAX_OUTPUT_CHARS) {
            output.text = output.text.toString().takeLast(MAX_OUTPUT_CHARS)
        }
        val scroll = output.lineCount * output.lineHeight - output.height
        if (scroll > 0) output.scrollTo(0, scroll)
    }

    private fun toast(message: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        } else {
            runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT_FILE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        scope.launch(Dispatchers.IO) {
            try {
                val resolver = applicationContext.contentResolver
                var name = "import_${System.currentTimeMillis()}"
                resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0)
                }
                val safeName = name.substringAfterLast('/').replace("..", "_").ifBlank { "import.bin" }
                val inbox = SandboxConfig.layout(filesDir).inbox.apply { mkdirs() }
                val dest = File(inbox, safeName)
                var total = 0L
                resolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > 64L * 1024 * 1024) throw IllegalStateException("文件超过 64MB 上限")
                            out.write(buf, 0, n)
                        }
                    }
                } ?: throw IllegalStateException("无法读取所选文件")
                appendOnUi("已导入到工作区 inbox/$safeName（$total 字节），容器内路径 /workspace/inbox/$safeName\n")
            } catch (t: Throwable) {
                appendOnUi("导入失败：${t.message}\n")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    companion object {
        private const val REQ_IMPORT_FILE = 7301
        private const val MAX_OUTPUT_CHARS = 60_000
    }
}
