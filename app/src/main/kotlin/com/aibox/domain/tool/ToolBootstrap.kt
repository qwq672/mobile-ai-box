package com.aibox.domain.tool

import android.content.Context
import com.aibox.data.repo.SettingsRepository
import com.aibox.domain.tool.builtin.CalculatorTool
import com.aibox.domain.tool.builtin.DateTimeTool
import com.aibox.domain.tool.builtin.DeviceInfoAdvancedTool
import com.aibox.domain.tool.builtin.DeviceInfoBasicTool
import com.aibox.domain.tool.builtin.EmailTool
import com.aibox.domain.tool.builtin.github.GitHubRestTransport
import com.aibox.domain.tool.builtin.github.GitHubTool
import com.aibox.domain.tool.builtin.github.GitHubWriteTool
import com.aibox.domain.tool.builtin.github.ShellTool
import com.aibox.domain.tool.builtin.github.WorkspaceManager
import com.aibox.domain.tool.builtin.LinuxExecTool
import com.aibox.domain.tool.builtin.WorkspaceListTool
import com.aibox.domain.tool.builtin.FileReadTool
import com.aibox.domain.tool.builtin.FileWriteTool
import com.aibox.domain.tool.builtin.GpsLocationTool
import com.aibox.domain.tool.builtin.ImageSearchTool
import com.aibox.domain.tool.builtin.ImageStore
import com.aibox.domain.tool.builtin.MapSearchTool
import com.aibox.domain.tool.builtin.SessionSandbox
import com.aibox.domain.tool.builtin.PhoneControlTool
import com.aibox.domain.tool.builtin.UrlReaderTool
import com.aibox.domain.tool.builtin.UserChoiceTool
import com.aibox.domain.tool.builtin.WebSearchTool
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.launch

/**
 * 工具注册引导（B1 工具调用抽象层）。
 *
 * App 启动时由 [com.aibox.AIBoxApp.onCreate] 调一次 [registerBuiltinTools]，
 * 把所有内置工具一次性注册到 [ToolRegistry]。
 *
 * 当前状态：B2-B5 基础工具 + C1-C5 高级工具均已落地并注册。
 * - **B2**: [DateTimeTool] / [CalculatorTool]（基础，自动执行）
 * - **B3**: [WebSearchTool]（基础，自动执行；依赖 [SettingsRepository] 读 Tavily/Exa API key）
 * - **B4**: [UrlReaderTool]（基础，自动执行）
 * - **B5**: [DeviceInfoBasicTool]（基础，自动执行；依赖 [Context] 读 ActivityManager / BatteryManager）
 * - **C1**: [FileReadTool] / [FileWriteTool]（高级，需确认）
 * - **C2**: [EmailTool]（高级，需确认；通过 Intent 启动系统邮件 App）
 * - **C3**: [DeviceInfoAdvancedTool]（高级，需确认；依赖 [ToolSettingsRepository] 检查基础设备信息开关）
 * - **C4**: [PhoneControlTool]（高级，需确认；通过 Intent 启动系统拨号 / 短信 / 浏览器）
 *
 * 注：[ToolSettingsRepository.defaultEnabledTools] 中默认开启的 5 个工具 id 必须与
 * 这里 register 的工具 [Tool.id] 严格一致，否则开关不生效。
 *
 * @param registry 工具注册中心
 * @param settingsRepository 用于 [WebSearchTool] 读 Tavily / Exa API key（DuckDuckGo 默认引擎不需要）
 * @param appContext 用于 [DeviceInfoBasicTool] / [EmailTool] / [DeviceInfoAdvancedTool] / [PhoneControlTool]
 *   读系统服务（ActivityManager / BatteryManager / SensorManager / PackageManager / ClipboardManager）
 *   及启动 Activity Intent
 * @param toolSettingsRepository 用于 [DeviceInfoAdvancedTool] 检查基础设备信息工具是否启用
 */
class ToolBootstrap(
    private val registry: ToolRegistry,
    private val settingsRepository: SettingsRepository,
    private val appContext: Context,
    private val toolSettingsRepository: ToolSettingsRepository
) {
    /**
     * 注册所有内置工具。
     *
     * 失败不阻塞：单个工具注册抛异常时记录 error，继续注册下一个（与 [com.aibox.AIBoxApp]
     * "每个 Phase 失败不阻塞"约定一致）。最后打 info 日志统计成功数。
     */
    fun registerBuiltinTools() {
        var okCount = 0
        var failCount = 0

        // 图片落盘通道：图源 / URL 阅读共用，抓到的图下载到 filesDir/images/
        val imageStore = runCatching { ImageStore(appContext) }.getOrNull()
        // 逻辑会话沙盒：文件工具路径白名单（Agent 愿景 §4 第一步）
        val sandbox = runCatching { SessionSandbox(appContext) }.getOrNull()

        // ===================================================
        // 基础工具（自动执行，默认开启）
        // B2-B5 已实现并注册
        // ===================================================
        okCount += safeRegister("DateTimeTool") { registry.register(DateTimeTool()) }
        okCount += safeRegister("CalculatorTool") { registry.register(CalculatorTool()) }
        val cloudModelRepo = com.aibox.data.repo.CloudModelRepository(appContext)
        okCount += safeRegister("WebSearchTool") {
            registry.register(WebSearchTool(settingsRepository, toolSettingsRepository, cloudModelRepo))
        }
        okCount += safeRegister("UrlReaderTool") {
            registry.register(UrlReaderTool(toolSettingsRepository, imageStore, cloudModelRepo))
        }
        okCount += safeRegister("ImageSearchTool") {
            registry.register(ImageSearchTool(toolSettingsRepository, imageStore))
        }
        // 免 key 地图查询（OSM Nominatim）：基础工具、自动执行、低频，符合 1 req/s 政策
        okCount += safeRegister("MapSearchTool") { registry.register(MapSearchTool()) }
        okCount += safeRegister("DeviceInfoBasicTool") {
            registry.register(DeviceInfoBasicTool(appContext))
        }
        // JS 运行（基础）：B 系列后续 task 落地后取消注释
        // okCount += safeRegister("JsRunTool") { registry.register(JsRunTool()) }

        // ===================================================
        // 高级工具（需用户确认，默认关闭）
        // C1-C4 已实现并注册；用户需在工具设置面板手动启用
        // ===================================================
        // Linux 沙盒与工作区：真 shell 执行 + 工作区只读列表
        okCount += safeRegister("LinuxExecTool") {
            registry.register(LinuxExecTool(com.aibox.domain.linux.LinuxRuntimeProvider.runtime(appContext)))
        }
        okCount += safeRegister("WorkspaceListTool") {
            registry.register(WorkspaceListTool(com.aibox.domain.linux.LinuxRuntimeProvider.workspace(appContext)))
        }
        // AI 操控 Linux 沙盒桌面：观察（只读截图+窗口列表）+ 动作（每步确认）
        okCount += safeRegister("DesktopObserveTool") {
            registry.register(com.aibox.domain.tool.builtin.DesktopObserveTool(appContext))
        }
        okCount += safeRegister("DesktopActTool") {
            registry.register(com.aibox.domain.tool.builtin.DesktopActTool(appContext))
        }
        okCount += safeRegister("SkillLoadTool") {
            registry.register(com.aibox.domain.tool.builtin.SkillLoadTool(com.aibox.domain.skill.SkillProvider.manager(appContext)))
        }
        okCount += safeRegister("FileReadTool") { registry.register(FileReadTool(sandbox)) }
        okCount += safeRegister("FileWriteTool") { registry.register(FileWriteTool(sandbox)) }
        okCount += safeRegister("EmailTool") { registry.register(EmailTool(appContext)) }
        okCount += safeRegister("DeviceInfoAdvancedTool") {
            registry.register(DeviceInfoAdvancedTool(appContext, toolSettingsRepository))
        }
        okCount += safeRegister("PhoneControlTool") {
            registry.register(PhoneControlTool(appContext))
        }
        // Agent 交互：让用户选择 / 补充回答
        okCount += safeRegister("UserChoiceTool") { registry.register(UserChoiceTool()) }
        okCount += safeRegister("MemoryWriteTool") { registry.register(com.aibox.domain.tool.builtin.MemoryWriteTool()) }
        // 定位（高级工具，单次定位）
        okCount += safeRegister("GpsLocationTool") {
            registry.register(GpsLocationTool(appContext, toolSettingsRepository))
        }

        // ===================================================
        // GitHub 工作区（P1）：只读 / 写 / shell 三件套
        // - transport 抽象便于将来切 MCP/Codespaces
        // - 全部默认不在 defaultEnabledTools 中（需用户配 token 后手动启用）
        // ===================================================
        val githubTransport = GitHubRestTransport()
        // 只读：BASIC 自动执行
        okCount += safeRegister("GitHubTool") {
            registry.register(GitHubTool(githubTransport, toolSettingsRepository))
        }
        // 写 + 迷你 shell：ADVANCED 需确认，依赖 sandbox/workspace 就绪
        val sb = sandbox
        if (sb != null) {
            val ws = runCatching { WorkspaceManager(sb) }.getOrNull()
            if (ws != null) {
                okCount += safeRegister("GitHubWriteTool") {
                    registry.register(GitHubWriteTool(githubTransport, ws, sb, toolSettingsRepository))
                }
                okCount += safeRegister("ShellTool") {
                    registry.register(ShellTool(ws))
                }
            }
        }

        // 高德 Web 服务只读三件套（默认关闭，需在工具选项填 Web 服务 Key 后手动开启）
        okCount += safeRegister("AmapWeatherTool") {
            registry.register(com.aibox.domain.tool.builtin.amap.AmapWeatherTool(toolSettingsRepository))
        }
        okCount += safeRegister("AmapSearchPoiTool") {
            registry.register(com.aibox.domain.tool.builtin.amap.AmapSearchPoiTool(toolSettingsRepository))
        }
        okCount += safeRegister("AmapGeocodeTool") {
            registry.register(com.aibox.domain.tool.builtin.amap.AmapGeocodeTool(toolSettingsRepository))
        }

        // 云端生图 / 改图（ADVANCED 需确认；读取与生图页共享的默认生图配置）
        val cloudImageSettings = com.aibox.domain.cloud.image.CloudImageSettings(
            appContext,
            com.aibox.data.repo.CloudModelRepository(appContext)
        )
        val cloudImageClient = com.aibox.domain.cloud.image.CloudImageClient(appContext)
        okCount += safeRegister("GenerateImageTool") {
            registry.register(com.aibox.domain.tool.builtin.imagegen.GenerateImageTool(appContext, cloudImageSettings, toolSettingsRepository, cloudImageClient))
        }
        okCount += safeRegister("EditImageTool") {
            registry.register(com.aibox.domain.tool.builtin.imagegen.EditImageTool(appContext, cloudImageSettings, toolSettingsRepository, cloudImageClient))
        }

        // ZChat（巨信）：只读查询 + 发消息/发巨博（确认）+ 多文件小程序工程（默认全部关闭，需账号密码）
        okCount += safeRegister("ZChatQueryTool") {
            registry.register(com.aibox.domain.tool.builtin.zchat.ZChatQueryTool(appContext, toolSettingsRepository))
        }
        okCount += safeRegister("ZChatSendMessageTool") {
            registry.register(com.aibox.domain.tool.builtin.zchat.ZChatSendMessageTool(appContext, toolSettingsRepository))
        }
        okCount += safeRegister("ZChatJuboPublishTool") {
            registry.register(com.aibox.domain.tool.builtin.zchat.ZChatJuboPublishTool(appContext, toolSettingsRepository))
        }
        okCount += safeRegister("ZChatMiniAppTool") {
            registry.register(com.aibox.domain.tool.builtin.zchat.ZChatMiniAppTool(appContext, toolSettingsRepository))
        }

        // v30 一次性默认开启 skill_load 并预热技能库（用户之后手动关闭不强制重开）
        runCatching {
            val prefs = appContext.getSharedPreferences("builtin_tool_seed", Context.MODE_PRIVATE)
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching { com.aibox.domain.skill.SkillProvider.manager(appContext).refresh() }
                runCatching {
                    val mcpScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
                    com.aibox.domain.mcp.McpProvider.manager(appContext).bootstrapAsync(mcpScope)
                }
                if (!prefs.getBoolean("v30_skill_tool_seeded", false)) {
                    runCatching {
                        toolSettingsRepository.setToolEnabled("skill_load", true)
                        prefs.edit().putBoolean("v30_skill_tool_seeded", true).apply()
                    }
                }
            }
        }

        // 一次性把 Linux 工作区基础工具加入启用集合（用户之后可手动关闭，不会反复强制打开）
        runCatching {
            val prefs = appContext.getSharedPreferences("builtin_tool_seed", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("v29_linux_tools_seeded", false)) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                    runCatching {
                        toolSettingsRepository.setToolEnabled("linux_exec", true)
                        toolSettingsRepository.setToolEnabled("workspace_list", true)
                        prefs.edit().putBoolean("v29_linux_tools_seeded", true).apply()
                    }
                }
            }
        }

        failCount = EXPECTED_BUILTIN_TOOLS - okCount
        if (failCount == 0) {
            LogSystem.info(TAG, "ToolBootstrap: $okCount builtin tools registered")
        } else {
            LogSystem.warn(TAG, "ToolBootstrap: $okCount registered, $failCount failed (expected $EXPECTED_BUILTIN_TOOLS)")
        }
    }

    /**
     * 安全注册：单个工具注册失败不阻塞后续。
     *
     * @return 1 表示成功，0 表示失败（用于统计）
     */
    private inline fun safeRegister(name: String, block: () -> Unit): Int {
        return try {
            block()
            1
        } catch (e: Throwable) {
            LogSystem.error(TAG, "Failed to register $name: ${e.message}", e)
            0
        }
    }

    companion object {
        private const val TAG = "aibox.tool.bootstrap"

        /** 当前已实现内置工具数（不含 MCP 动态注册工具）：v29 29 + desktop_observe/desktop_act = 31。 */
        private const val EXPECTED_BUILTIN_TOOLS = 31
    }
}

