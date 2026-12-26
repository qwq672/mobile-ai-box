package com.aibox.infra.plugin

import com.aibox.domain.tool.ParamSpec
import com.aibox.domain.tool.ParamType
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolCategory
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolParameterSchema
import com.aibox.domain.tool.ToolRegistry
import com.aibox.domain.tool.ToolResult
import com.aibox.domain.tool.ToolSettingsRepository
import com.aibox.plugin.IModuleToolProvider
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 跨模块 Agent 工具桥（v3 通用协议）。
 *
 * 任何插件在 IPluginInterface.getToolProviderBinder() 返回 [IModuleToolProvider]，
 * 宿主在插件启用时读取它声明的工具 JSON，包装成 [Tool] 注册进 [ToolRegistry]；
 * 模型 function calling → ToolRegistry.execute → [RemoteModuleTool.execute] → 跨进程 invokeTool。
 * 插件禁用时注销对应工具。
 *
 * 通用性：不针对某个插件写死，工具 id 自动加 `mod_<模块短名>_` 前缀避免冲突，
 * 默认在模块启用时把工具加入启用集合（用户可在工具设置页关掉）。
 */
class ModuleToolBridge(
    private val registry: ToolRegistry,
    private val settings: ToolSettingsRepository,
    private val scope: CoroutineScope
) {
    /** 每个模块注册进来的宿主工具 id 列表（模块包名 → ids）。 */
    private val registered = ConcurrentHashMap<String, List<String>>()

    fun onPluginEnabled(packageName: String, handle: PluginHandle) {
        // 先清理旧绑定（重复启用/重绑时避免残留）
        onPluginDisabled(packageName)
        val provider = handle.toolProvider ?: return
        runCatching { registerProvider(packageName, provider) }
            .onFailure { LogSystem.warn(TAG, "register module tools failed ($packageName): ${it.message}", it) }
    }

    private fun registerProvider(packageName: String, provider: IModuleToolProvider) {
        val arr = JSONArray(provider.toolsJson ?: "[]")
        val ids = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val spec = arr.optJSONObject(i) ?: continue
            val moduleToolId = spec.optString("id").takeIf { it.isNotBlank() } ?: continue
            val hostToolId = hostToolId(packageName, moduleToolId)
            registry.register(RemoteModuleTool(hostToolId, packageName, moduleToolId, spec, provider))
            ids += hostToolId
        }
        if (ids.isEmpty()) return
        registered[packageName] = ids
        // 模块是用户显式启用的 → 它声明的工具默认可用（可在工具设置里单独关）
        scope.launch(Dispatchers.IO) {
            runCatching {
                val cur = settings.getEnabledToolIds()
                settings.setToolsEnabled(cur + ids)
            }.onFailure { LogSystem.warn(TAG, "enable module tools failed: ${it.message}", it) }
        }
        LogSystem.info(TAG, "module tools registered: $packageName -> $ids")
    }

    fun onPluginDisabled(packageName: String) {
        val ids = registered.remove(packageName) ?: return
        ids.forEach { runCatching { registry.unregister(it) } }
        scope.launch(Dispatchers.IO) {
            runCatching {
                val cur = settings.getEnabledToolIds()
                settings.setToolsEnabled(cur - ids.toSet())
            }
        }
        LogSystem.info(TAG, "module tools unregistered: $packageName -> $ids")
    }

    /** 宿主侧工具 id：mod_<pkgLastSegment>_<moduleToolId>，只保留 [A-Za-z0-9_]，≤60。 */
    fun hostToolId(pkg: String, moduleToolId: String): String {
        val shortPkg = pkg.substringAfterLast('.').replace(Regex("[^A-Za-z0-9]"), "_")
        val raw = "mod_${shortPkg}_${moduleToolId}"
        return raw.filter { it.isLetterOrDigit() || it == '_' }.take(60)
    }

    private class RemoteModuleTool(
        override val id: String,
        private val packageName: String,
        private val moduleToolId: String,
        spec: JSONObject,
        private val provider: IModuleToolProvider
    ) : Tool {
        override val displayName: String = spec.optString("name").ifBlank { moduleToolId }
        override val description: String = spec.optString("description")
        override val category: ToolCategory =
            if (spec.optString("category").equals("advanced", ignoreCase = true)) ToolCategory.ADVANCED
            else ToolCategory.BASIC
        override val icon: String = spec.optString("icon").ifBlank { "🧩" }
        override val author: String = "模块 $packageName"
        private val schema: ToolParameterSchema = parseSchema(spec.optJSONArray("params"))

        override fun getParameterSchema(): ToolParameterSchema = schema

        override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> {
            val started = System.currentTimeMillis()
            return try {
                val json = JSONObject()
                params.forEach { (k, v) -> json.put(k, v) }
                val resp = withContext(Dispatchers.IO) { provider.invokeTool(moduleToolId, json.toString()) }
                val obj = JSONObject(resp.ifBlank { "{}" })
                val ok = obj.optBoolean("success", false)
                val output = obj.optString("output", "")
                val error = obj.optString("error", "").takeIf { it.isNotBlank() }
                Outcome.Success(
                    ToolResult(
                        success = ok,
                        output = output,
                        error = if (ok) null else (error ?: "模块工具返回失败"),
                        executionTimeMs = System.currentTimeMillis() - started
                    )
                )
            } catch (t: Throwable) {
                Outcome.Failure("模块工具调用失败：${t.message ?: t::class.java.simpleName}", t)
            }
        }

        private fun parseSchema(arr: JSONArray?): ToolParameterSchema {
            if (arr == null) return ToolParameterSchema()
            val required = mutableListOf<ParamSpec>()
            val optional = mutableListOf<ParamSpec>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").takeIf { it.isNotBlank() } ?: continue
                val type = when (o.optString("type").lowercase()) {
                    "number" -> ParamType.NUMBER
                    "integer" -> ParamType.INTEGER
                    "boolean" -> ParamType.BOOLEAN
                    "array" -> ParamType.ARRAY
                    "object" -> ParamType.OBJECT
                    else -> ParamType.STRING
                }
                val enumList = o.optJSONArray("enum")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }
                }?.takeIf { it.isNotEmpty() }
                val ps = ParamSpec(name, type, o.optString("description", ""), enumList, null)
                if (o.optBoolean("required", true)) required += ps else optional += ps
            }
            return ToolParameterSchema(required, optional)
        }
    }

    companion object {
        private const val TAG = "aibox.plugin.tools"
    }
}
