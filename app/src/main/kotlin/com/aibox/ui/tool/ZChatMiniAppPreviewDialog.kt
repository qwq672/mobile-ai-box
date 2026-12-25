package com.aibox.ui.tool

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aibox.domain.tool.builtin.zchat.ZChatMiniAppWorkspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

private data class PreviewLog(val level: String, val message: String, val time: String)

private class PreviewConsoleBridge(
    private val postLog: (String, String) -> Unit
) {
    @JavascriptInterface
    fun log(level: String, message: String) {
        postLog(level, message)
    }
}

/**
 * ZChat 小程序本地 WebView 多文件预览（工具详情页入口）。
 *
 * 复用从 ZChat 公开运行页 `miniapp.php` 提取的官方 `window.zchat` 桥（assets/zchat_preview_bridge.js），
 * 外层本地容器页负责响应官方 postMessage 协议：
 * - `shared_get` / `shared_patch` / `shared_set` / `shared_remove`：按官方配额（300 键、键 128B、值 65535B、总 256KB）校验，存 localStorage 模拟云端持久化；
 * - `getUserInfo`：按官方文档返回 `{allowed:true, username:"本地预览用户", avatar:""}`（不触网、不读真实账号）；
 * - 静态资源（js/css/json/图片等相对路径）经 `shouldInterceptRequest` 映射到本地工程目录，防路径穿越。
 */
@Composable
fun ZChatMiniAppPreviewDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val workspace = remember { ZChatMiniAppWorkspace(context.applicationContext) }
    val bridgeAsset = remember {
        runCatching {
            context.assets.open("zchat_preview_bridge.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }

    var projects by remember { mutableStateOf<List<ZChatMiniAppWorkspace.ProjectMeta>>(emptyList()) }
    var selectedProject by remember { mutableStateOf<String?>(null) }
    var projectMenuOpen by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var showLogs by remember { mutableStateOf(false) }
    val logs = remember { mutableStateListOf<PreviewLog>() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    fun pushLog(level: String, msg: String) {
        mainHandler.post {
            val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
            logs.add(0, PreviewLog(level, msg, stamp))
            while (logs.size > 250) logs.removeAt(logs.size - 1)
        }
    }

    LaunchedEffect(Unit) {
        val list = withContext(Dispatchers.IO) { workspace.listProjects() }
        projects = list
        selectedProject = list.firstOrNull()?.project
        if (list.isEmpty()) pushLog("warn", "还没有本地小程序工程。请先让模型调用 zchat_miniapp(action=write, project=..., path=index.html, content=...)。")
    }

    val webViewHolder = remember { arrayOfNulls<WebView>(1) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewHolder[0]?.stopLoading()
                webViewHolder[0]?.loadUrl("about:blank")
                webViewHolder[0]?.destroy()
            }
            webViewHolder[0] = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "关闭预览")
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "小程序本地预览",
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            selectedProject?.let { "工程：$it · 本地沙盒模拟 window.zchat" } ?: "无本地工程",
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Box {
                        TextButton(
                            onClick = { projectMenuOpen = true },
                            enabled = projects.isNotEmpty()
                        ) {
                            Text(
                                "选择工程",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 13.sp,
                                maxLines = 1
                            )
                        }
                        DropdownMenu(
                            expanded = projectMenuOpen,
                            onDismissRequest = { projectMenuOpen = false }
                        ) {
                            projects.forEach { p ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "${p.project}（${workspace.listFiles(p.project).size} 文件）",
                                            fontFamily = FontFamily.SansSerif,
                                            fontSize = 13.sp
                                        )
                                    },
                                    onClick = {
                                        projectMenuOpen = false
                                        selectedProject = p.project
                                        reloadNonce++
                                    }
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = { reloadNonce++ },
                        enabled = selectedProject != null
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "刷新预览")
                    }
                }
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                webViewHolder[0] = this
                                setupWebView(
                                    webView = this,
                                    bridgeAsset = bridgeAsset,
                                    getProject = { selectedProject },
                                    pushLog = ::pushLog
                                )
                            }
                        },
                        update = { webView ->
                            val proj = selectedProject
                            webView.tag = proj
                            if (proj != null) {
                                val encoded = java.net.URLEncoder.encode(proj, "UTF-8").replace("+", "%20")
                                val target = "https://local.zchat.preview/mini/$encoded/__shell.html?r=$reloadNonce"
                                if (webView.getTag(TAG_URL_KEY) != target) {
                                    webView.setTag(TAG_URL_KEY, target)
                                    webView.loadUrl(target)
                                }
                            } else {
                                webView.loadUrl("about:blank")
                            }
                        }
                    )
                    if (selectedProject == null) {
                        Column(
                            Modifier.fillMaxSize().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                "暂无可预览的工程",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "让模型使用「ZChat 多文件小程序」工具写入 index.html 后，再点右上角刷新或选择工程。",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Console 日志（${logs.size}）",
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { logs.clear() }) {
                        Text("清空", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                    }
                    TextButton(onClick = { showLogs = !showLogs }) {
                        Text(if (showLogs) "收起" else "展开", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                    }
                }
                if (showLogs) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 10.dp)
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            items(logs) { item ->
                                Text(
                                    text = "${item.time} [${item.level}] ${item.message}",
                                    fontFamily = FontFamily.SansSerif,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = when (item.level) {
                                        "error" -> MaterialTheme.colorScheme.error
                                        "warn" -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val TAG_URL_KEY = 0x7F0A0001

@SuppressLint("SetJavaScriptEnabled")
private fun setupWebView(
    webView: WebView,
    bridgeAsset: String,
    getProject: () -> String?,
    pushLog: (String, String) -> Unit
) {
    webView.settings.javaScriptEnabled = true
    webView.settings.domStorageEnabled = true
    webView.settings.allowFileAccess = false
    webView.settings.allowContentAccess = false
    webView.settings.mediaPlaybackRequiresUserGesture = false
    webView.settings.loadWithOverviewMode = true
    webView.settings.useWideViewPort = true
    webView.settings.builtInZoomControls = true
    webView.settings.displayZoomControls = false

    webView.addJavascriptInterface(PreviewConsoleBridge(pushLog), "AIBoxPreviewConsole")
    webView.webChromeClient = object : WebChromeClient() {
        override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
            consoleMessage?.let { pushLog(it.messageLevel().name.lowercase(), it.message()) }
            return true
        }
    }
    webView.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val u = request?.url?.toString().orEmpty()
            if (u.startsWith("https://local.zchat.preview/") || u == "about:blank" || u.startsWith("data:")) return false
            pushLog("warn", "已拦截外部页面跳转：$u")
            return true
        }

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            val uri = request?.url ?: return null
            val host = uri.host.orEmpty()
            if (host != "local.zchat.preview") return null
            val proj = getProject() ?: return textResponse("text/plain", "未选择工程", 404)
            val segments = uri.pathSegments
            if (segments.size < 2 || segments[0] != "mini") return textResponse("text/plain", "Bad Request", 400)
            // URL 段解码（WebView 的 pathSegments 已做 percent decode）
            val rel = segments.drop(2).joinToString("/").ifBlank { "index.html" }
            if (rel == "__shell.html") {
                return textResponse("text/html", buildShellHtml(proj), 200)
            }
            return try {
                val ws = ZChatMiniAppWorkspace(view!!.context.applicationContext)
                val clean = ws.sanitizeRelPath(rel)
                val rootDir = ws.projectDir(proj).canonicalFile
                val f = File(rootDir, clean).canonicalFile
                if (!f.path.startsWith(rootDir.path + File.separator) || !f.exists() || !f.isFile) {
                    pushLog("warn", "本地缺少文件：$clean（404）")
                    return textResponse("text/plain", "404 Not Found: $clean", 404)
                }
                serveProjectFile(proj, f, clean, bridgeAsset, pushLog)
            } catch (t: Throwable) {
                pushLog("warn", "资源拦截失败 $rel：${t.message}")
                textResponse("text/plain", "403 Forbidden", 403)
            }
        }
    }
}

private fun mimeFor(rel: String): Pair<String, String?> {
    val ext = rel.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "html", "htm" -> "text/html" to "utf-8"
        "js", "mjs" -> "application/javascript" to "utf-8"
        "css" -> "text/css" to "utf-8"
        "json" -> "application/json" to "utf-8"
        "txt", "md" -> "text/plain" to "utf-8"
        "svg" -> "image/svg+xml" to "utf-8"
        "png" -> "image/png" to null
        "jpg", "jpeg" -> "image/jpeg" to null
        "gif" -> "image/gif" to null
        "webp" -> "image/webp" to null
        "ico" -> "image/x-icon" to null
        "woff" -> "font/woff" to null
        "woff2" -> "font/woff2" to null
        "ttf" -> "font/ttf" to null
        "otf" -> "font/otf" to null
        "mp3" -> "audio/mpeg" to null
        "wav" -> "audio/wav" to null
        else -> (MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream") to null
    }
}

private fun textResponse(mime: String, text: String, status: Int): WebResourceResponse {
    val (code, reason) = when (status) {
        200 -> 200 to "OK"
        404 -> 404 to "Not Found"
        else -> 400 to "Bad Request"
    }
    return WebResourceResponse(
        mime, "utf-8", code, reason,
        mapOf("Cache-Control" to "no-store", "Access-Control-Allow-Origin" to "*"),
        ByteArrayInputStream(text.toByteArray(StandardCharsets.UTF_8))
    )
}

private fun serveProjectFile(
    project: String,
    file: File,
    clean: String,
    bridgeAsset: String,
    pushLog: (String, String) -> Unit
): WebResourceResponse {
    val (mime, charset) = mimeFor(clean)
    if (charset != null) {
        var text = file.readText(Charsets.UTF_8)
        if (clean == "index.html" || clean.endsWith(".html", true) || clean.endsWith(".htm", true)) {
            val bridge = bridgeAsset
                .replace(Regex("var RID = \"[^\"]*\";"), "var RID = ${org.json.JSONObject.quote(project)};")
                .replace("var init = {} || {};", "var init = {} || {};")
            val inject = buildString {
                append("<base href=\"/mini/").append(project).append("/\">")
                append("<script>").append(CONSOLE_HOOK_JS).append("</script>")
                if (bridge.isNotBlank()) append("<script>").append(bridge).append("</script>")
            }
            val headRegex = Regex("<head[^>]*>", RegexOption.IGNORE_CASE)
            text = if (headRegex.containsMatchIn(text)) {
                headRegex.find(text)?.let { m -> text.substring(0, m.range.first) + m.value + inject + text.substring(m.range.last + 1) } ?: ("<head>$inject</head>" + text)
            } else {
                "<head>$inject</head>" + text
            }
        }
        return textResponse(mime, text, 200)
    }
    return WebResourceResponse(
        mime, null, 200, "OK",
        mapOf("Cache-Control" to "no-store", "Access-Control-Allow-Origin" to "*"),
        FileInputStream(file)
    )
}

private const val CONSOLE_HOOK_JS = """
(function(){
  if (window.__aiboxHooked) return;
  window.__aiboxHooked = true;
  function fmt(a){ try { return (typeof a === 'string') ? a : JSON.stringify(a); } catch(e){ return String(a); } }
  ['log','info','warn','error','debug'].forEach(function(lv){
    var orig = console[lv] ? console[lv].bind(console) : function(){};
    console[lv] = function(){
      try {
        var parts = [];
        for (var i=0;i<arguments.length;i++) parts.push(fmt(arguments[i]));
        if (window.AIBoxPreviewConsole) window.AIBoxPreviewConsole.log(lv, parts.join(' '));
      } catch(e){}
      orig.apply(null, arguments);
    };
  });
  window.addEventListener('error', function(e){
    try { if (window.AIBoxPreviewConsole) window.AIBoxPreviewConsole.log('error', (e.message||'JS Error') + ' @' + (e.filename||'') + ':' + (e.lineno||0)); } catch(err){}
  });
  window.addEventListener('unhandledrejection', function(e){
    try { if (window.AIBoxPreviewConsole) window.AIBoxPreviewConsole.log('error', 'Unhandled rejection: ' + fmt(e.reason)); } catch(err){}
  });
})();
"""

private fun buildShellHtml(project: String): String {
    val projJson = org.json.JSONObject.quote(project)
    val encProj = java.net.URLEncoder.encode(project, "UTF-8").replace("+", "%20")
    return """
<!DOCTYPE html>
<html lang="zh-CN">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;padding:0;width:100%;height:100%;overflow:hidden;background:#fff}iframe{border:0;width:100%;height:100%;display:block}</style>
</head>
<body>
<iframe id="appFrame" src="/mini/$encProj/index.html"></iframe>
<script>
(function(){
  var PROJECT = $projJson;
  var LS_KEY = 'zchat_preview_store_' + PROJECT;
  var frame = document.getElementById('appFrame');
  var store = {};
  try { var raw = localStorage.getItem(LS_KEY); if (raw) store = JSON.parse(raw) || {}; } catch(e) {}
  function byteLen(s){ try { return new TextEncoder().encode(String(s)).length; } catch(e){ return String(s).length * 2; } }
  function logErr(msg){ try { if (window.AIBoxPreviewConsole) window.AIBoxPreviewConsole.log('warn', msg); } catch(e){} }
  function persist(){
    try { localStorage.setItem(LS_KEY, JSON.stringify(store)); } catch(e){ logErr('预览存储持久化失败（可能超出 WebView localStorage 配额）：' + e.message); }
  }
  function checkKV(k, v, isDel){
    var nKeys = 0; for (var key in store) { if (Object.prototype.hasOwnProperty.call(store, key)) nKeys++; }
    if (!isDel && !(k in store) && nKeys >= 300) return '共享存储最多 300 个键';
    if (byteLen(k) > 128) return '键名不能超过 128 字节';
    if (!isDel && byteLen(v) > 65535) return '单个值不能超过 65535 字节';
    var total = byteLen(JSON.stringify(store));
    if (!isDel) total += byteLen(v);
    if (total > 256 * 1024) return '共享数据总大小不能超过 256KB';
    return '';
  }
  function reply(reqId, result){
    try {
      if (reqId && frame.contentWindow) {
        frame.contentWindow.postMessage(JSON.stringify({__zchat_miniapp_res: 1, reqId: reqId, result: result}), '*');
      }
    } catch(e){}
  }
  window.addEventListener('message', function(ev){
    var m = null;
    try { m = (typeof ev.data === 'string') ? JSON.parse(ev.data) : ev.data; } catch(e){ return; }
    if (!m || m.__zchat_miniapp !== 1) return;
    var type = m.type, reqId = m.reqId || '', k, val, err = '';
    if (type === 'shared_get') {
      reply(reqId, {success: true, data: store});
    } else if (type === 'shared_patch') {
      if (m.set && typeof m.set === 'object') {
        for (k in m.set) { if (Object.prototype.hasOwnProperty.call(m.set, k)) { err = checkKV(k, m.set[k], false); if (!err) store[k] = String(m.set[k]); else logErr(err); } }
      }
      if (m.del && typeof m.del === 'object') {
        for (k in m.del) { if (Object.prototype.hasOwnProperty.call(m.del, k) && m.del[k]) delete store[k]; }
      }
      persist();
    } else if (type === 'shared_set') {
      val = (m.value === null || m.value === undefined) ? '' : String(m.value);
      err = checkKV(String(m.key), val, false);
      if (err) { reply(reqId, {success: false, msg: err}); }
      else { store[String(m.key)] = val; persist(); reply(reqId, {success: true, data: store}); }
    } else if (type === 'shared_remove') {
      delete store[String(m.key)];
      persist();
      reply(reqId, {success: true, data: store});
    } else if (type === 'getUserInfo') {
      reply(reqId, {allowed: true, username: '本地预览用户', avatar: ''});
    }
  });
})();
</script>
</body></html>
""".trimIndent()
}
