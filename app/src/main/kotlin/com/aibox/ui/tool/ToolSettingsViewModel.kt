package com.aibox.ui.tool

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolRegistry
import com.aibox.domain.tool.ToolScope
import com.aibox.domain.tool.ToolScopeState
import com.aibox.domain.tool.ToolSettingsRepository
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 工具设置面板 ViewModel（分域版：共用 / 云端 / 本地）。
 *
 * - [scope] 当前页面正在查看/编辑的作用域，默认 [ToolScope.SHARED]（共用）。
 * - [scopeState] 三域原始状态；override 为 null 表示该域跟随共用集。
 * - 在 CLOUD / LOCAL 页签直接拨动开关，会先从共用集复制起点再应用修改（自动转为独立定制）。
 */
class ToolSettingsViewModel(
    private val toolRegistry: ToolRegistry,
    private val toolSettingsRepository: ToolSettingsRepository
) : ViewModel() {

    private val _tools = MutableStateFlow<List<Tool>>(emptyList())
    val tools: StateFlow<List<Tool>> = _tools

    private val _scope = MutableStateFlow(ToolScope.SHARED)
    val scope: StateFlow<ToolScope> = _scope

    val scopeState: StateFlow<ToolScopeState> = toolSettingsRepository.scopeStateFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = ToolScopeState()
        )

    /** 当前自动确认白名单。 */
    val autoConfirmIds: StateFlow<Set<String>> = toolSettingsRepository.autoConfirmToolsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptySet()
        )

    /** 保留兼容旧引用；新 UI 用 [scopeState] 计算当前页签有效集合。 */
    val enabledToolIds: StateFlow<Set<String>> = toolSettingsRepository.enabledToolsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    init {
        refresh()
    }

    fun refresh() {
        val snapshot = toolRegistry.listAllTools().sortedBy { it.id }
        _tools.value = snapshot
        LogSystem.info(TAG, "refresh: ${snapshot.size} tools loaded")
    }

    fun setScope(s: ToolScope) {
        _scope.value = s
    }

    fun toggleTool(toolId: String, enabled: Boolean, scope: ToolScope = _scope.value) {
        LogSystem.info(TAG, "toggleTool: $toolId -> $enabled (scope=$scope)")
        viewModelScope.launch {
            runCatching { toolSettingsRepository.setToolEnabled(toolId, enabled, scope) }
                .onFailure { LogSystem.error(TAG, "setToolEnabled failed for $toolId", it) }
        }
    }

    fun customizeScope(scope: ToolScope = _scope.value) {
        viewModelScope.launch {
            runCatching { toolSettingsRepository.customizeScope(scope) }
                .onFailure { LogSystem.error(TAG, "customizeScope failed", it) }
        }
    }

    /** 把当前共用集完整同步到已激活的云端/本地独立列表（解决共用开关改动不生效的困惑）。 */
    fun syncSharedToOverrides() {
        viewModelScope.launch {
            runCatching {
                val st = toolSettingsRepository.scopeStateFlow.first()
                if (st.cloudOverride != null) toolSettingsRepository.setToolsEnabled(st.shared, ToolScope.CLOUD)
                if (st.localOverride != null) toolSettingsRepository.setToolsEnabled(st.shared, ToolScope.LOCAL)
            }.onFailure { LogSystem.error(TAG, "syncSharedToOverrides failed", it) }
        }
    }

    /** 一键清除云端与本地独立覆写，全部恢复跟随共用。 */
    fun resetAllOverrides() {
        viewModelScope.launch {
            runCatching {
                toolSettingsRepository.resetOverride(ToolScope.CLOUD)
                toolSettingsRepository.resetOverride(ToolScope.LOCAL)
            }.onFailure { LogSystem.error(TAG, "resetAllOverrides failed", it) }
        }
    }

    fun resetOverride(scope: ToolScope = _scope.value) {
        viewModelScope.launch {
            runCatching { toolSettingsRepository.resetOverride(scope) }
                .onFailure { LogSystem.error(TAG, "resetOverride failed", it) }
        }
    }

    fun toggleAutoConfirm(toolId: String, autoConfirm: Boolean) {
        viewModelScope.launch {
            runCatching { toolSettingsRepository.setAutoConfirm(toolId, autoConfirm) }
                .onFailure { LogSystem.error(TAG, "setAutoConfirm failed for $toolId", it) }
        }
    }

    fun optionsOf(toolId: String): Flow<Map<String, String>> =
        toolSettingsRepository.optionsFlow(toolId)

    fun setOption(toolId: String, key: String, value: String) {
        viewModelScope.launch {
            runCatching { toolSettingsRepository.setOption(toolId, key, value) }
                .onFailure { LogSystem.error(TAG, "setOption failed for $toolId.$key", it) }
        }
    }

    companion object {
        private const val TAG = "aibox.ui.tool.settings"
    }
}
