package com.aibox.domain.tool

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aibox.util.log.LogSystem
import com.aibox.util.security.CloudKeyCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 工具设置独立 DataStore（B1 工具调用抽象层）。
 *
 * 与 [com.aibox.data.repo.SettingsRepository] / [com.aibox.domain.optimization.OptimizationSettingsRepository]
 * 用不同的 DataStore 文件名空间（`tool_settings` vs `settings` / `optimization`），
 * 避免与现有 key 共享同一文件造成 namespace 污染，也便于以后单独导出 / 清空工具设置。
 *
 * 存储内容：
 * - 每个工具的启用状态（[enabledToolsFlow]：`Set<String>` of tool ids）
 * - 高级工具的自动确认白名单（[autoConfirmToolsFlow]：`Set<String>` of tool ids）
 *
 * 默认值策略：
 * - 启用列表缺省 = [defaultEnabledTools]（5 个基础工具，详见注释）
 * - 自动确认列表缺省 = emptySet（高级工具默认不自动确认，需用户每次确认）
 *
 * 并发安全：
 * - DataStore 内部串行化 edit；多个 setToolEnabled / setAutoConfirm 并发不会丢失更新
 * - getEnabledToolIds / isToolEnabled / isAutoConfirmed 用 [Flow.first] 一次性快照
 *   （与 [com.aibox.domain.optimization.OptimizationSettingsRepository.current] 同模式）
 */

private val Context.toolSettingsDataStore by preferencesDataStore("tool_settings")

/** 工具开关作用域：共用默认集 / 云端独立覆写 / 本地独立覆写。 */
enum class ToolScope { SHARED, CLOUD, LOCAL }

/** 三个作用域的原始状态；override 为 null 表示跟随共用集。 */
data class ToolScopeState(
    val shared: Set<String> = emptySet(),
    val cloudOverride: Set<String>? = null,
    val localOverride: Set<String>? = null
) {
    fun effective(scope: ToolScope): Set<String> = when (scope) {
        ToolScope.SHARED -> shared
        ToolScope.CLOUD -> cloudOverride ?: shared
        ToolScope.LOCAL -> localOverride ?: shared
    }
}

class ToolSettingsRepository(private val context: Context) {

    /**
     * 前缀常量（保留备用）。
     *
     * 当前 schema 用 stringSet 一次性存所有 id；若未来需要 per-tool 单独 boolean key
     * （便于按工具单独 export / migrate），可改用这两个前缀构造的 booleanPreferencesKey。
     */
    @Suppress("unused")
    private val TOOL_ENABLED_PREFIX = "tool_enabled_"

    @Suppress("unused")
    private val TOOL_AUTOCONFIRM_PREFIX = "tool_autoconfirm_"

    private val enabledToolsKey = stringSetPreferencesKey("enabled_tool_ids")
    private val migratedV25ToolsKey = booleanPreferencesKey("tool_defaults_migrated_v25")
    private val migratedMemoryToolKey = booleanPreferencesKey("tool_defaults_migrated_memory_v1")
    private val migratedDesktopToolsKey = booleanPreferencesKey("tool_defaults_migrated_desktop_v1")
    private val autoConfirmToolsKey = stringSetPreferencesKey("autoconfirm_tool_ids")
    // 显式 active 布尔位区分「未覆写（跟随共用）」与「覆写为空集合（一个工具都不启用）」
    private val cloudOverrideActiveKey = booleanPreferencesKey("cloud_tool_ids_override_active")
    private val cloudOverrideKey = stringSetPreferencesKey("cloud_tool_ids_override")
    private val localOverrideActiveKey = booleanPreferencesKey("local_tool_ids_override_active")
    private val localOverrideKey = stringSetPreferencesKey("local_tool_ids_override")

    /** Observable 流：共用集（保留旧字段名兼容调用方；语义为「共用默认启用集」）。 */
    val enabledToolsFlow: Flow<Set<String>> = context.toolSettingsDataStore.data.map { prefs ->
        prefs[enabledToolsKey] ?: defaultEnabledTools()
    }

    /** 三作用域原始状态流。 */
    val scopeStateFlow: Flow<ToolScopeState> = context.toolSettingsDataStore.data.map { prefs ->
        val shared = prefs[enabledToolsKey] ?: defaultEnabledTools()
        val cloudActive = prefs[cloudOverrideActiveKey] ?: false
        val localActive = prefs[localOverrideActiveKey] ?: false
        ToolScopeState(
            shared = shared,
            cloudOverride = if (cloudActive) (prefs[cloudOverrideKey] ?: shared) else null,
            localOverride = if (localActive) (prefs[localOverrideKey] ?: shared) else null
        )
    }

    fun effectiveEnabledToolsFlow(forCloud: Boolean): Flow<Set<String>> = scopeStateFlow.map {
        it.effective(if (forCloud) ToolScope.CLOUD else ToolScope.LOCAL)
    }

    /** 一次性快照：指定模型类型实际生效的启用工具 id 集合。 */
    suspend fun getEffectiveToolIds(forCloud: Boolean): Set<String> =
        effectiveEnabledToolsFlow(forCloud).first()

    /** 检查工具在给定作用域是否启用。 */
    suspend fun isToolEnabled(toolId: String, forCloud: Boolean): Boolean =
        toolId in getEffectiveToolIds(forCloud)

    /** Observable 流：当前自动确认白名单。 */
    val autoConfirmToolsFlow: Flow<Set<String>> = context.toolSettingsDataStore.data.map { prefs ->
        prefs[autoConfirmToolsKey] ?: emptySet()
    }

    /** 一次性快照：当前启用的工具 id 集合。 */
    suspend fun getEnabledToolIds(): Set<String> = enabledToolsFlow.first()

    /** 检查单个工具是否启用。 */
    suspend fun isToolEnabled(toolId: String): Boolean = toolId in getEnabledToolIds()

    /**
     * v25 一次性迁移：把 v24 新增的 9 个工具（生图2 + 高德3 + ZChat4）并入用户启用集，
     * 包括已激活的云端/本地独立覆写集——防止「共用集加默认而独立覆写里没有，模型收不到工具」。
     * 仅执行一次；之后用户手动关闭不会被重新打开。
     */
    suspend fun migrateNewToolsDefaultsV25() {
        context.toolSettingsDataStore.edit { prefs ->
            if (prefs[migratedV25ToolsKey] == true) return@edit
            val newIds = NEW_V24_TOOLS
            prefs[enabledToolsKey] = (prefs[enabledToolsKey] ?: defaultEnabledTools()) + newIds
            if (prefs[cloudOverrideActiveKey] == true) {
                val sharedNow = prefs[enabledToolsKey] ?: defaultEnabledTools()
                prefs[cloudOverrideKey] = (prefs[cloudOverrideKey] ?: sharedNow) + newIds
            }
            if (prefs[localOverrideActiveKey] == true) {
                val sharedNow = prefs[enabledToolsKey] ?: defaultEnabledTools()
                prefs[localOverrideKey] = (prefs[localOverrideKey] ?: sharedNow) + newIds
            }
            prefs[migratedV25ToolsKey] = true
        }
        LogSystem.info(TAG, "v25 tool defaults migration applied (9 new tools merged)")
    }

    /** 一次性迁移：把 Linux 桌面 AI 操控工具（desktop_observe / desktop_act）并入默认启用集（含独立覆写集）。 */
    suspend fun migrateDesktopToolsDefault() {
        context.toolSettingsDataStore.edit { prefs ->
            if (prefs[migratedDesktopToolsKey] == true) return@edit
            val newIds = DESKTOP_AI_TOOLS
            prefs[enabledToolsKey] = (prefs[enabledToolsKey] ?: defaultEnabledTools()) + newIds
            if (prefs[cloudOverrideActiveKey] == true) {
                val sharedNow = prefs[enabledToolsKey] ?: defaultEnabledTools()
                prefs[cloudOverrideKey] = (prefs[cloudOverrideKey] ?: sharedNow) + newIds
            }
            if (prefs[localOverrideActiveKey] == true) {
                val sharedNow = prefs[enabledToolsKey] ?: defaultEnabledTools()
                prefs[localOverrideKey] = (prefs[localOverrideKey] ?: sharedNow) + newIds
            }
            prefs[migratedDesktopToolsKey] = true
        }
        LogSystem.info(TAG, "desktop AI tools default migration applied")
    }

    /** 一次性迁移：把 memory_write 并入默认启用集（含独立覆写集），调用方再用角色/助手开关控制可见性。 */
    suspend fun migrateMemoryToolDefault() {
        context.toolSettingsDataStore.edit { prefs ->
            if (prefs[migratedMemoryToolKey] == true) return@edit
            val newIds = setOf("memory_write")
            prefs[enabledToolsKey] = (prefs[enabledToolsKey] ?: defaultEnabledTools()) + newIds
            if (prefs[cloudOverrideActiveKey] == true) {
                val sharedNow = prefs[enabledToolsKey] ?: defaultEnabledTools()
                prefs[cloudOverrideKey] = (prefs[cloudOverrideKey] ?: sharedNow) + newIds
            }
            if (prefs[localOverrideActiveKey] == true) {
                val sharedNow = prefs[enabledToolsKey] ?: defaultEnabledTools()
                prefs[localOverrideKey] = (prefs[localOverrideKey] ?: sharedNow) + newIds
            }
            prefs[migratedMemoryToolKey] = true
        }
        LogSystem.info(TAG, "memory_write tool default migration applied")
    }

    /** 设置工具启用 / 禁用。 */
    suspend fun setToolEnabled(toolId: String, enabled: Boolean) {
        context.toolSettingsDataStore.edit { prefs ->
            val current = prefs[enabledToolsKey] ?: defaultEnabledTools()
            val next = if (enabled) current + toolId else current - toolId
            prefs[enabledToolsKey] = next
        }
        LogSystem.info(TAG, "Tool $toolId enabled=$enabled")
    }

    /** 在共用集与所有已激活的独立覆写集中同时增删若干工具（桌面 AI 操控开关一键启停用）。 */
    suspend fun setToolsEnabledForAllScopes(ids: Collection<String>, enabled: Boolean) {
        if (ids.isEmpty()) return
        context.toolSettingsDataStore.edit { prefs ->
            val shared = prefs[enabledToolsKey] ?: defaultEnabledTools()
            val nextShared = if (enabled) shared + ids else shared - ids
            prefs[enabledToolsKey] = nextShared
            if (prefs[cloudOverrideActiveKey] == true) {
                val cur = prefs[cloudOverrideKey] ?: shared
                prefs[cloudOverrideKey] = if (enabled) cur + ids else cur - ids
            }
            if (prefs[localOverrideActiveKey] == true) {
                val cur = prefs[localOverrideKey] ?: shared
                prefs[localOverrideKey] = if (enabled) cur + ids else cur - ids
            }
        }
        LogSystem.info(TAG, "Tools ${ids.sorted()} enabled=$enabled (all scopes)")
    }

    /** 批量设置启用列表（默认写共用集，向后兼容旧调用）。 */
    suspend fun setToolsEnabled(ids: Set<String>) = setToolsEnabled(ids, ToolScope.SHARED)

    /**
     * 分域批量设置。
     * [onlyIfOverride] 为 true 时：若 CLOUD/LOCAL 尚未独立定制，则改写共用集（联网胶囊直接切换时保持直觉）；
     * 若已独立定制，只写对应独立集。
     */
    suspend fun setToolsEnabled(ids: Set<String>, scope: ToolScope, onlyIfOverride: Boolean = false) {
        context.toolSettingsDataStore.edit { prefs ->
            val targetOverride = when (scope) {
                ToolScope.SHARED -> false
                ToolScope.CLOUD -> if (onlyIfOverride) (prefs[cloudOverrideActiveKey] ?: false) else true
                ToolScope.LOCAL -> if (onlyIfOverride) (prefs[localOverrideActiveKey] ?: false) else true
            }
            when (targetOverride) {
                false -> prefs[enabledToolsKey] = ids
                true -> {
                    if (scope == ToolScope.CLOUD) {
                        prefs[cloudOverrideActiveKey] = true
                        prefs[cloudOverrideKey] = ids
                    } else {
                        prefs[localOverrideActiveKey] = true
                        prefs[localOverrideKey] = ids
                    }
                }
            }
        }
        LogSystem.info(TAG, "Tools enabled set scope=$scope override=$onlyIfOverride -> ${ids.sorted()}")
    }

    /** 在指定作用域切换单个工具开关（CLOUD/LOCAL 未覆写时先复制共用集再改）。 */
    suspend fun setToolEnabled(toolId: String, enabled: Boolean, scope: ToolScope) {
        if (scope == ToolScope.SHARED) {
            setToolEnabled(toolId, enabled)
            return
        }
        context.toolSettingsDataStore.edit { prefs ->
            val shared = prefs[enabledToolsKey] ?: defaultEnabledTools()
            if (scope == ToolScope.CLOUD) {
                val current = if (prefs[cloudOverrideActiveKey] == true) (prefs[cloudOverrideKey] ?: shared) else shared
                prefs[cloudOverrideKey] = if (enabled) current + toolId else current - toolId
                prefs[cloudOverrideActiveKey] = true
            } else {
                val current = if (prefs[localOverrideActiveKey] == true) (prefs[localOverrideKey] ?: shared) else shared
                prefs[localOverrideKey] = if (enabled) current + toolId else current - toolId
                prefs[localOverrideActiveKey] = true
            }
        }
        LogSystem.info(TAG, "Tool $toolId enabled=$enabled in scope=$scope")
    }

    /** 将当前共用集复制为某作用域的独立起点（主动点「单独定制」）。 */
    suspend fun customizeScope(scope: ToolScope) {
        if (scope == ToolScope.SHARED) return
        context.toolSettingsDataStore.edit { prefs ->
            val shared = prefs[enabledToolsKey] ?: defaultEnabledTools()
            if (scope == ToolScope.CLOUD) {
                prefs[cloudOverrideActiveKey] = true
                prefs[cloudOverrideKey] = prefs[cloudOverrideKey] ?: shared
            } else {
                prefs[localOverrideActiveKey] = true
                prefs[localOverrideKey] = prefs[localOverrideKey] ?: shared
            }
        }
    }

    /** 清除某作用域的独立覆写，恢复跟随共用集。 */
    suspend fun resetOverride(scope: ToolScope) {
        context.toolSettingsDataStore.edit { prefs ->
            when (scope) {
                ToolScope.CLOUD -> {
                    prefs.remove(cloudOverrideKey)
                    prefs.remove(cloudOverrideActiveKey)
                }
                ToolScope.LOCAL -> {
                    prefs.remove(localOverrideKey)
                    prefs.remove(localOverrideActiveKey)
                }
                ToolScope.SHARED -> Unit
            }
        }
        LogSystem.info(TAG, "Override cleared for scope=$scope")
    }

    // ===================================================
    // 工具独立选项（按需）
    // ===================================================

    private fun optionKey(toolId: String, key: String) =
        stringPreferencesKey("tool_option_${toolId}_$key")

    /**
     * 某工具的全部选项值（只包含用户改过的项；未设置时调用方应回落到 [com.aibox.domain.tool.ToolOptionSpec.defaultValue]）。
     */
    private val optionCipher by lazy { CloudKeyCipher(context.applicationContext) }

    fun optionsFlow(toolId: String): Flow<Map<String, String>> =
        context.toolSettingsDataStore.data.map { prefs ->
            withContext(Dispatchers.IO) {
                val prefix = "tool_option_${toolId}_"
                buildMap {
                    prefs.asMap().forEach { (k, v) ->
                        if (k.name.startsWith(prefix) && v is String) {
                            val optKey = k.name.removePrefix(prefix)
                            val plain = if (v.startsWith(ENC_VALUE_PREFIX)) {
                                optionCipher.decrypt(v.removePrefix(ENC_VALUE_PREFIX))
                            } else v
                            put(optKey, plain)
                        }
                    }
                }
            }
        }

    /** 一次性读取某工具的全部选项值。 */
    suspend fun getOptions(toolId: String): Map<String, String> = optionsFlow(toolId).first()

    /** 写单个选项；密码 / Key 类敏感选项加密落盘，日志绝不打印明文。 */
    suspend fun setOption(toolId: String, key: String, value: String) {
        val toStore = if (isSensitiveToolOptionKey(key) && value.isNotBlank() && !value.startsWith(ENC_VALUE_PREFIX)) {
            val enc = withContext(Dispatchers.IO) { optionCipher.encrypt(value) }
            if (enc.isNotBlank()) ENC_VALUE_PREFIX + enc else value
        } else value
        context.toolSettingsDataStore.edit { prefs ->
            prefs[optionKey(toolId, key)] = toStore
        }
        if (isSensitiveToolOptionKey(key)) {
            LogSystem.info(TAG, "Tool option $toolId.$key updated (secret, len=${value.length})")
        } else {
            LogSystem.info(TAG, "Tool option $toolId.$key = ${value.take(120)}")
        }
    }

    /** 清空所有工具选项（保留开关与自动确认）。 */
    suspend fun resetOptions() {
        context.toolSettingsDataStore.edit { prefs ->
            val keys = prefs.asMap().keys.filter { it.name.startsWith("tool_option_") }
            keys.forEach { prefs.remove(it) }
        }
    }

    /** 重置整个工具设置（开关恢复默认、自动确认清空、选项清空）。 */
    suspend fun resetAll() {
        context.toolSettingsDataStore.edit { it.clear() }
        LogSystem.info(TAG, "tool settings reset to defaults")
    }

    /** 一次性快照：检查工具是否在自动确认白名单。 */
    suspend fun isAutoConfirmed(toolId: String): Boolean = toolId in autoConfirmToolsFlow.first()

    /** 把高级工具加入 / 移出自动确认白名单。 */
    suspend fun setAutoConfirm(toolId: String, autoConfirm: Boolean) {
        context.toolSettingsDataStore.edit { prefs ->
            val current = prefs[autoConfirmToolsKey] ?: emptySet()
            val next = if (autoConfirm) current + toolId else current - toolId
            prefs[autoConfirmToolsKey] = next
        }
        LogSystem.info(TAG, "Tool $toolId autoConfirm=$autoConfirm")
    }

    /**
     * 默认启用的工具（基础工具默认开，高级工具默认关）。
     *
     * 基础工具对应 [ToolBootstrap.registerBuiltinTools] 中的默认开启项：
     * - `datetime`：日期时间（DateTimeTool，B2 范畴）
     * - `calculator`：计算器（CalculatorTool，B2 范畴）
     * - `web_search`：联网搜索（WebSearchTool，B3）
     * - `url_reader`：URL 阅读（UrlReaderTool，B4）
     * - `device_info_basic`：基础设备信息（DeviceInfoBasicTool，B5）
     *
     * 高级工具（`file_read` / `file_write` / `email` / `device_info_advanced` / `phone_control`）
     * 默认不在此列表中，需要用户在设置面板手动启用。
     *
     * 注：若用户首次启动 App 时这些工具还未实现（B2-B5 尚未落地），开关数据已写入 DataStore，
     * 等 B2-B5 实现并 register 后即可被 [ToolRegistry.getEnabledTools] 命中。
     */
    private fun defaultEnabledTools(): Set<String> = setOf(
        "datetime",
        "calculator",
        "web_search",
        "url_reader",
        "image_search",
        "map_search",
        "device_info_basic",
        "linux_exec",
        "workspace_list",
        "skill_load",
        "memory_write"
    ) + NEW_V24_TOOLS + DESKTOP_AI_TOOLS

    companion object {
        private const val TAG = "aibox.tool.settings"
        private const val ENC_VALUE_PREFIX = "enc:"

        /** Linux 桌面 AI 操控工具：只作用于沙盒 Xvfb 桌面；写操作走 ADVANCED 逐步确认。 */
        val DESKTOP_AI_TOOLS = setOf("desktop_observe", "desktop_act")

        /** v24 合并批新增工具：默认启用让模型「看得到」，凭据缺失时工具返回明确配置指引而非让模型说未实现。 */
        private val NEW_V24_TOOLS = setOf(
            "generate_image",
            "edit_image",
            "amap_weather",
            "amap_search_poi",
            "amap_geocode",
            "zchat_query",
            "zchat_send_message",
            "zchat_jubo_publish",
            "zchat_miniapp"
        )
    }
}

/** 选项 key 是否属于密码 / Key / Token 等敏感信息（用于加密落盘、日志与弹窗脱敏、密码框遮蔽）。 */
fun isSensitiveToolOptionKey(key: String): Boolean {
    val k = key.lowercase()
    return listOf("password", "api_key", "apikey", "token", "secret", "cookie").any { it in k }
}
