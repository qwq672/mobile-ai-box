package com.aibox.domain.mcp

import android.content.Context
import android.util.Base64
import com.aibox.AIBoxApp
import com.aibox.domain.linux.LinuxRuntimeProvider
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolCategory
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolParameterSchema
import com.aibox.domain.tool.ToolRegistry
import com.aibox.domain.tool.ToolResult
import com.aibox.domain.tool.ToolSettingsRepository
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import com.aibox.util.security.CloudKeyCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val transport: String = "auto", // auto / http / sse
    val encryptedHeaders: String = "",
    val enabled: Boolean = true,
    val timeoutSec: Int = 60
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("url", url); put("transport", transport)
        put("encryptedHeaders", encryptedHeaders); put("enabled", enabled); put("timeoutSec", timeoutSec)
    }

    companion object {
        fun fromJson(o: JSONObject): McpServerConfig = McpServerConfig(
            id = o.getString("id"),
            name = o.optString("name", o.getString("id")),
            url = o.optString("url", ""),
            transport = o.optString("transport", "auto"),
            encryptedHeaders = o.optString("encryptedHeaders", ""),
            enabled = o.optBoolean("enabled", true),
            timeoutSec = o.optInt("timeoutSec", 60).coerceIn(5, 600)
        )
    }
}

data class McpServerStatus(
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val toolCount: Int = 0,
    val error: String? = null
)

/**
 * 远程 MCP 客户端管理器：服务器增删改、Header 用 Android Keystore 加密、工具 schema 本地缓存、
 * 连接会话复用、把每个远端工具注册为宿主 [Tool]（复用既有云端/本地作用域开关与 ADVANCED 确认弹窗）。
 */
class McpManager(private val appContext: Context) {
    companion object {
        /** 单次回复里累计的工具调用次数上限：默认 200，最大 100000，0 = 不限制。 */
        const val TOOL_CALL_LIMIT_DEFAULT = 200
        const val TOOL_CALL_LIMIT_MAX = 100000
    }

    private val prefs by lazy { appContext.getSharedPreferences("mcp_servers_store", Context.MODE_PRIVATE) }
    private val roundPrefs by lazy { appContext.getSharedPreferences("mcp_prefs", Context.MODE_PRIVATE) }
    private val cipher by lazy { CloudKeyCipher(appContext) }
    private val ioMutex = Mutex()
    private val sessionMutex = Mutex()
    private val connectLocks = ConcurrentHashMap<String, Mutex>()

    private val clients = ConcurrentHashMap<String, McpClient>()
    private val knownToolIdsByServer = ConcurrentHashMap<String, MutableSet<String>>()

    private val _servers = MutableStateFlow(loadServersFromDisk())
    val servers: StateFlow<List<McpServerConfig>> = _servers.asStateFlow()

    private val _status = MutableStateFlow<Map<String, McpServerStatus>>(emptyMap())
    val status: StateFlow<Map<String, McpServerStatus>> = _status.asStateFlow()

    private val registry: ToolRegistry by lazy { AIBoxApp.instance.container.toolRegistry }
    private val toolSettings: ToolSettingsRepository by lazy { AIBoxApp.instance.container.toolSettingsRepository }

    private fun updateStatus(id: String, transform: (McpServerStatus) -> McpServerStatus) {
        val cur = _status.value[id] ?: McpServerStatus()
        _status.value = _status.value + (id to transform(cur))
    }

    fun getServer(id: String): McpServerConfig? = _servers.value.firstOrNull { it.id == id }

    fun getToolRoundLimit(): Int = roundPrefs.getInt("tool_round_limit", TOOL_CALL_LIMIT_DEFAULT)
        .coerceIn(0, TOOL_CALL_LIMIT_MAX)

    fun setToolRoundLimit(n: Int) {
        roundPrefs.edit().putInt("tool_round_limit", n.coerceIn(0, TOOL_CALL_LIMIT_MAX)).apply()
    }

    private fun loadServersFromDisk(): List<McpServerConfig> = runCatching {
        val arr = JSONArray(prefs.getString("servers_json", "[]") ?: "[]")
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> runCatching { McpServerConfig.fromJson(o) }.getOrNull() } }
    }.getOrDefault(emptyList())

    private fun persistServers(list: List<McpServerConfig>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("servers_json", arr.toString()).apply()
        _servers.value = list
    }

    fun decryptHeadersText(cfg: McpServerConfig): String = runCatching {
        if (cfg.encryptedHeaders.isBlank()) "" else cipher.decrypt(cfg.encryptedHeaders)
    }.getOrDefault("")

    private fun headersMap(cfg: McpServerConfig): Map<String, String> = runCatching {
        val raw = decryptHeadersText(cfg)
        if (raw.isBlank()) return@runCatching emptyMap()
        val o = JSONObject(raw)
        val map = linkedMapOf<String, String>()
        o.keys().forEach { k -> map[k] = o.optString(k) }
        map
    }.getOrDefault(emptyMap())

    /** 保存服务器（返回 toolId 列表或失败原因）。headersPlain 为空串表示不携带自定义头。 */
    suspend fun saveServer(
        existingId: String?,
        name: String,
        url: String,
        transport: String,
        headersPlain: String,
        enabled: Boolean,
        timeoutSec: Int
    ): Result<String> = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanUrl = url.trim()
                require(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) { "URL 必须以 http:// 或 https:// 开头" }
                headersPlain.lineSequence().forEach { line ->
                    if (line.isNotBlank()) require(line.contains(":")) { "请求头每行格式应为 Key: Value，有问题行：$line" }
                }
                val headerJson = headersLinesToJson(headersPlain)
                val enc = if (headerJson.isBlank()) "" else cipher.encrypt(headerJson)
                if (headerJson.isNotBlank() && enc.isBlank()) error("Keystore 加密请求头失败，请重试")

                val current = _servers.value.toMutableList()
                val id = existingId ?: uniqueServerId(name.ifBlank { "mcp" })
                val oldIdx = current.indexOfFirst { it.id == id }
                val cfg = McpServerConfig(
                    id = id, name = name.trim().ifBlank { "MCP 服务器" }, url = cleanUrl,
                    transport = transport, encryptedHeaders = enc, enabled = enabled,
                    timeoutSec = timeoutSec.coerceIn(5, 600)
                )
                if (oldIdx >= 0) current[oldIdx] = cfg else current.add(cfg)
                persistServers(current)
                // URL/Header/协议变化后旧会话失效
                clients.remove(id)?.let { c -> runCatching { c.close() } }

                if (cfg.enabled) {
                    // 先用本地缓存立即注册工具（保证重启后模型看得到工具）；联网拉新交给调用方异步触发
                    registerToolsForServer(cfg, loadCachedTools(cfg.id))
                } else {
                    unregisterServerTools(id)
                }
                id
            }
        }
    }

    private fun headersLinesToJson(text: String): String {
        val o = JSONObject()
        text.lines().forEach { line ->
            if (line.isBlank()) return@forEach
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty()) o.put(k, v)
            }
        }
        return o.toString()
    }

    suspend fun setServerEnabled(id: String, enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val cur = _servers.value.toMutableList()
        val idx = cur.indexOfFirst { it.id == id }
        if (idx < 0) return@withContext Result.failure(IllegalArgumentException("服务器不存在"))
        val next = cur[idx].copy(enabled = enabled)
        cur[idx] = next
        persistServers(cur)
        if (!enabled) {
            clients.remove(id)?.let { runCatching { it.close() } }
            unregisterServerTools(id)
            updateStatus(id) { McpServerStatus(connected = false, toolCount = 0) }
            Result.success(Unit)
        } else {
            registerToolsForServer(next, loadCachedTools(id))
            refreshServer(id).map { Unit }
        }
    }

    suspend fun deleteServer(id: String): Unit = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val toRemove = _servers.value.firstOrNull { it.id == id }
            persistServers(_servers.value.filterNot { it.id == id })
            clients.remove(id)?.let { runCatching { it.close() } }
            unregisterServerTools(id)
            prefs.edit().remove("known_tools_$id").apply()
            cacheFile(id).delete()
            val st = _status.value.toMutableMap().apply { remove(id) }
            _status.value = st
            if (toRemove != null) LogSystem.info("aibox.mcp", "deleted MCP server $id")
        }
    }

    /** 测试连接（不影响已保存配置，返回工具数与名称摘要）。 */
    suspend fun testConnection(url: String, transport: String, headersPlain: String, timeoutSec: Int): Result<Pair<Int, String>> =
        withContext(Dispatchers.IO) {
            var client: McpClient? = null
            try {
                val headerMap = mutableMapOf<String, String>()
                headersPlain.lines().forEach { l ->
                    val i = l.indexOf(':')
                    if (i > 0) headerMap[l.substring(0, i).trim()] = l.substring(i + 1).trim()
                }
                val c = McpClient(url.trim(), transport, headerMap, timeoutSec)
                client = c
                val tools = c.initializeAndListTools()
                val preview = tools.take(6).joinToString("、") { it.name }
                Result.success(tools.size to preview)
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                runCatching { client?.close() }
            }
        }

    /** 连接并拉取工具列表、写缓存并同步注册进 ToolRegistry。 */
    suspend fun refreshServer(id: String): Result<List<McpToolDef>> = withContext(Dispatchers.IO) {
        val cfg = getServer(id) ?: return@withContext Result.failure(IllegalArgumentException("MCP 服务器不存在：$id"))
        updateStatus(id) { it.copy(connecting = true, error = null) }
        try {
            val tools = connectAndListFresh(cfg)
            saveCachedTools(id, tools)
            registerToolsForServer(cfg, tools)
            updateStatus(id) { McpServerStatus(connecting = false, connected = true, toolCount = tools.size, error = null) }
            Result.success(tools)
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            LogSystem.warn("aibox.mcp", "refreshServer $id failed: $msg")
            val cached = loadCachedTools(id)
            registerToolsForServer(cfg, cached) // 刷新失败仍保留缓存工具可手动重试
            updateStatus(id) { it.copy(connecting = false, connected = false, toolCount = cached.size, error = msg) }
            Result.failure(t)
        }
    }

    /** 读取全部缓存的工具（供 UI 渲染每个服务器下的工具勾选）。 */
    fun getCachedTools(id: String): List<McpToolDef> = loadCachedTools(id)

    fun toolIdFor(serverId: String, toolName: String): String = buildToolId(serverId, toolName)

    suspend fun setMcpToolEnabled(toolId: String, enabled: Boolean) {
        toolSettings.setToolEnabled(toolId, enabled)
    }

    suspend fun setAllServerToolsEnabled(serverId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        val defs = loadCachedTools(serverId)
        for (def in defs) {
            toolSettings.setToolEnabled(buildToolId(serverId, def.name), enabled)
        }
    }

    suspend fun isToolEnabledSnapshot(toolId: String): Boolean = toolSettings.isToolEnabled(toolId)

    // ---------------- 会话与调用 ----------------

    private fun lockFor(id: String): Mutex = connectLocks.getOrPut(id) { Mutex() }

    private suspend fun getOrConnect(cfg: McpServerConfig): McpClient {
        clients[cfg.id]?.let { return it }
        val lock = lockFor(cfg.id)
        return lock.withLock {
            clients[cfg.id]?.let { return@withLock it }
            val headers = headersMap(cfg)
            val c = McpClient(cfg.url, cfg.transport, headers, cfg.timeoutSec)
            try {
                val tools = c.initializeAndListTools()
                saveCachedTools(cfg.id, tools)
                registerToolsForServer(cfg, tools)
                updateStatus(cfg.id) { McpServerStatus(connecting = false, connected = true, toolCount = tools.size, error = null) }
                clients[cfg.id] = c
                c
            } catch (t: Throwable) {
                runCatching { c.close() }
                updateStatus(cfg.id) { it.copy(connected = false, connecting = false, error = t.message) }
                throw t
            }
        }
    }

    private suspend fun connectAndListFresh(cfg: McpServerConfig): List<McpToolDef> {
        val lock = lockFor(cfg.id)
        return lock.withLock {
            clients.remove(cfg.id)?.let { runCatching { it.close() } }
            val c = McpClient(cfg.url, cfg.transport, headersMap(cfg), cfg.timeoutSec)
            try {
                val tools = c.initializeAndListTools()
                clients[cfg.id] = c
                tools
            } catch (t: Throwable) {
                runCatching { c.close() }
                throw t
            }
        }
    }

    suspend fun callRemoteTool(serverId: String, toolName: String, params: Map<String, Any>): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val cfg = getServer(serverId)
                ?: return@withContext false to "MCP 服务器配置已不存在：$serverId"
            if (!cfg.enabled) {
                return@withContext false to "MCP 服务器「${cfg.name}」当前已停用，请在 MCP 服务器页面开启"
            }
            val args = mapToJson(params)
            var lastErr: String? = null
            repeat(2) { attempt ->
                try {
                    val client = getOrConnect(cfg)
                    val (ok, text, images) = client.callTool(toolName, args)
                    val savedImages = saveMcpImages(images)
                    var output = buildString {
                        if (text.isNotBlank()) append(text)
                        if (savedImages.isNotEmpty()) {
                            if (isNotEmpty()) append('\n')
                            append("MCP 返回的图片已保存到工作区：\n").append(savedImages.joinToString("\n"))
                        }
                    }.ifBlank { "（MCP 工具返回空内容）" }
                    if (output.length > 20_000) {
                        val rel = saveLargeResult(serverId, output)
                        output = output.take(18_000) +
                            "\n\n……[完整结果共 ${output.length} 字符，已写入工作区 $rel，可用 file_read 或 linux_exec 继续分段读取]"
                    }
                    return@withContext ok to output
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    lastErr = t.message ?: t.javaClass.simpleName
                    LogSystem.warn("aibox.mcp", "callTool $toolName attempt $attempt failed: $lastErr")
                    clients.remove(cfg.id)?.let { runCatching { it.close() } }
                    updateStatus(cfg.id) { it.copy(connected = false, error = lastErr) }
                }
            }
            false to "调用 MCP 工具「$toolName」失败：${lastErr ?: "网络或会话异常"}"
        }

    private fun mapToJson(params: Map<String, Any>): JSONObject {
        val o = JSONObject()
        params.forEach { (k, v) -> o.put(k, toJsonValue(v)) }
        return o
    }

    private fun toJsonValue(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Map<*, *> -> {
            val o = JSONObject()
            v.forEach { (k, valInner) -> if (k != null) o.put(k.toString(), toJsonValue(valInner)) }
            o
        }
        is List<*> -> {
            val a = JSONArray()
            v.forEach { a.put(toJsonValue(it)) }
            a
        }
        is Array<*> -> {
            val a = JSONArray()
            v.forEach { a.put(toJsonValue(it)) }
            a
        }
        is String, is Number, is Boolean -> v
        else -> v.toString()
    }

    private fun saveMcpImages(images: List<Pair<String, String>>): List<String> {
        if (images.isEmpty()) return emptyList()
        val ws = LinuxRuntimeProvider.workspace(appContext)
        ws.ensureLayout()
        val dir = File(ws.outputsDir, "mcp-images").apply { mkdirs() }
        return images.mapIndexedNotNull { idx, (mime, data) ->
            runCatching {
                val ext = when {
                    "jpeg" in mime || "jpg" in mime -> "jpg"
                    "webp" in mime -> "webp"
                    else -> "png"
                }
                val f = File(dir, "mcp-${System.currentTimeMillis()}-$idx.$ext")
                f.writeBytes(Base64.decode(data, Base64.DEFAULT))
                ws.relativePathOf(f)
            }.getOrNull()
        }
    }

    private fun saveLargeResult(serverId: String, text: String): String {
        val ws = LinuxRuntimeProvider.workspace(appContext)
        ws.ensureLayout()
        val dir = File(ws.outputsDir, "mcp-results").apply { mkdirs() }
        val f = File(dir, "${sanitizePart(serverId)}-${System.currentTimeMillis()}.txt")
        f.writeText(text, Charsets.UTF_8)
        return ws.relativePathOf(f)
    }

    // ---------------- 注册进 ToolRegistry ----------------

    private fun buildToolId(serverId: String, toolName: String): String {
        val s = sanitizePart(serverId).take(24)
        val t = sanitizePart(toolName)
        val base = "mcp_${s}__$t"
        // 极端长名字加稳定散列后缀，避免 OpenAI 64 字符函数名限制
        return if (base.length <= 64) base else {
            val hash = (toolName.hashCode().toLong().and(0xffffffffL)).toString(36).take(6)
            base.take(56) + "_" + hash
        }
    }

    private fun sanitizePart(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').ifBlank { "srv" }

    private fun serverPrefix(serverId: String): String = "mcp_${sanitizePart(serverId).take(24)}__"

    private fun unregisterServerTools(serverId: String) {
        val prefix = serverPrefix(serverId)
        registry.listAllTools().filter { it.id.startsWith(prefix) }.forEach { registry.unregister(it.id) }
        knownToolIdsByServer.remove(serverId)
    }

    private suspend fun registerToolsForServer(cfg: McpServerConfig, defs: List<McpToolDef>) {
        val prefix = serverPrefix(cfg.id)
        registry.listAllTools().filter { it.id.startsWith(prefix) }.forEach { registry.unregister(it.id) }

        val newIds = mutableSetOf<String>()
        val allIds = mutableSetOf<String>()
        for (def in defs) {
            val id = buildToolId(cfg.id, def.name)
            allIds.add(id)
            registry.register(
                McpRemoteTool(
                    id = id,
                    serverId = cfg.id,
                    remoteToolName = def.name,
                    serverName = cfg.name,
                    remoteDescription = def.description,
                    inputSchema = sanitizeMcpSchema(def.inputSchemaJson),
                    manager = this
                )
            )
        }
        val knownKey = "known_tools_${cfg.id}"
        val known = prefs.getStringSet(knownKey, null)
        if (known == null) {
            // 首次见到该服务器的工具：默认加入共用启用集，用户之后手动关不会重开
            for (id in allIds) toolSettings.setToolEnabled(id, true)
            newIds.addAll(allIds)
        } else {
            for (id in allIds) if (id !in known) {
                toolSettings.setToolEnabled(id, true)
                newIds.add(id)
            }
        }
        prefs.edit().putStringSet(knownKey, HashSet(allIds)).apply()
        knownToolIdsByServer[cfg.id] = allIds.toMutableSet()
        if (newIds.isNotEmpty()) LogSystem.info("aibox.mcp", "MCP server ${cfg.name}: ${defs.size} tools registered (${newIds.size} new enabled)")
    }

    private fun sanitizeMcpSchema(schemaJson: String): String = runCatching {
        val root = JSONObject(schemaJson)
        cleanSchemaNode(root)
        if (!root.has("type")) root.put("type", "object")
        root.toString()
    }.getOrDefault("{\"type\":\"object\",\"properties\":{}}")

    private fun cleanSchemaNode(obj: JSONObject) {
        listOf("\$schema", "\$id", "additionalProperties", "strict", "\$comment").forEach { obj.remove(it) }
        if (obj.has("properties") && !obj.has("type")) obj.put("type", "object")
        obj.optJSONObject("properties")?.let { props ->
            props.keys().forEach { key -> props.optJSONObject(key)?.let { cleanSchemaNode(it) } }
        }
        obj.optJSONObject("items")?.let { cleanSchemaNode(it) }
        listOf("anyOf", "oneOf", "allOf").forEach { field ->
            obj.optJSONArray(field)?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { cleanSchemaNode(it) }
            }
        }
    }

    // ---------------- 工具缓存文件 ----------------

    private fun cacheDir(): File = File(appContext.filesDir, "mcp-cache").apply { mkdirs() }
    private fun cacheFile(id: String): File = File(cacheDir(), "${sanitizePart(id)}.json")

    private fun saveCachedTools(id: String, defs: List<McpToolDef>) = runCatching {
        val arr = JSONArray()
        defs.forEach { d ->
            arr.put(JSONObject().put("name", d.name).put("description", d.description).put("inputSchema", d.inputSchemaJson))
        }
        cacheFile(id).writeText(JSONObject().put("tools", arr).toString(), Charsets.UTF_8)
    }

    private fun loadCachedTools(id: String): List<McpToolDef> = runCatching {
        val f = cacheFile(id)
        if (!f.isFile) return@runCatching emptyList()
        val arr = JSONObject(f.readText(Charsets.UTF_8)).optJSONArray("tools") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                val name = o.optString("name")
                if (name.isBlank()) null else McpToolDef(
                    name, o.optString("description"), o.optString("inputSchema", "{\"type\":\"object\",\"properties\":{}}")
                )
            }
        }
    }.getOrDefault(emptyList())

    /** App 启动时调用：从缓存恢复已启用服务器的工具注册，再后台联网刷新。 */
    fun bootstrapAsync(scope: kotlinx.coroutines.CoroutineScope) {
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val list = _servers.value
            for (cfg in list) {
                if (cfg.enabled) runCatching { registerToolsForServer(cfg, loadCachedTools(cfg.id)) }
            }
            for (cfg in list) {
                if (cfg.enabled) runCatching { refreshServer(cfg.id) }
            }
        }
    }

    private fun uniqueServerId(base: String): String {
        val clean = base.lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').take(20).ifBlank { "srv" }
        var candidate = "${clean}_${(System.currentTimeMillis() % 100000).toString()}"
        var i = 1
        while (_servers.value.any { it.id == candidate }) {
            candidate = "${clean}_$i"
            i++
        }
        return candidate
    }
}

/** 单个远端 MCP 工具的宿主 Tool 适配（默认 ADVANCED 确认，用户可在工具管理页加自动确认白名单）。 */
class McpRemoteTool(
    override val id: String,
    private val serverId: String,
    private val remoteToolName: String,
    private val serverName: String,
    private val remoteDescription: String,
    private val inputSchema: String,
    private val manager: McpManager
) : Tool {
    override val displayName: String = "$serverName · $remoteToolName"
    override val description: String =
        "[MCP·$serverName] " + (remoteDescription.ifBlank { "调用 $remoteToolName 工具" }).take(400)
    override val category: ToolCategory = ToolCategory.ADVANCED
    override val icon: String = "◎"
    override val rawJsonSchema: String = inputSchema

    override fun getParameterSchema(): ToolParameterSchema = ToolParameterSchema(
        required = emptyList(), optional = emptyList()
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> {
        val start = System.currentTimeMillis()
        return try {
            val (ok, text) = manager.callRemoteTool(serverId, remoteToolName, params)
            Outcome.Success(
                ToolResult(
                    success = ok,
                    output = if (ok) text else "",
                    error = if (ok) null else text,
                    executionTimeMs = System.currentTimeMillis() - start
                )
            )
        } catch (t: Throwable) {
            Outcome.Success(
                ToolResult(
                    success = false, output = "",
                    error = "MCP 工具异常：${t.message ?: t.javaClass.simpleName}",
                    executionTimeMs = System.currentTimeMillis() - start
                )
            )
        }
    }
}

object McpProvider {
    @Volatile private var instance: McpManager? = null

    fun manager(context: Context): McpManager =
        instance ?: synchronized(this) {
            instance ?: McpManager(context.applicationContext).also { instance = it }
        }
}
