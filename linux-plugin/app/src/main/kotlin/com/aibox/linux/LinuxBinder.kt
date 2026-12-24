package com.aibox.linux

import android.content.Context
import android.os.IBinder
import android.os.RemoteException
import com.aibox.linux.sandbox.DesktopSession
import com.aibox.linux.sandbox.SandboxConfig
import com.aibox.linux.sandbox.SandboxHolder
import com.aibox.linux.sandbox.SandboxRuntime
import com.aibox.plugin.IPluginInterface
import com.aibox.plugin.IPluginLogCallback
import com.aibox.plugin.IPluginRuntimeInfo
import com.aibox.plugin.InferRequest
import com.aibox.plugin.InferResult
import com.aibox.plugin.IStreamCallback
import com.aibox.plugin.LoadModelRequest
import com.aibox.plugin.LoadModelResult
import org.json.JSONArray
import org.json.JSONObject

/**
 * 插件运行时 Binder —— 实现宿主通用 [IPluginInterface]。
 *
 * 能力通过已有的通用扩展槽 [getRuntimeInfoBinder] 暴露：
 *  - 宿主 PluginManager 用 runCatching 取该 binder 并 asInterface 为 IPluginRuntimeInfo；
 *  - 我们返回 [SandboxRuntimeInfo]（IPluginRuntimeInfo.Stub），把沙盒能力 JSON
 *    塞进 getRuntimeInfoJson() —— 宿主不认识沙盒语义也没关系，只当作 runtime 信息缓存。
 *  - validateConfigJson / probeModel 遵循现有通用契约，不新增 AIDL。
 *
 * 推理方法全部返回 unsupported（本插件不是推理后端）；
 * BROWSER 域不提供 exec（§6.1 能力域隔离），终端 exec 需走 UI/显式授权审计链。
 */
class LinuxBinder(private val context: Context) : IPluginInterface.Stub() {

    private val runtime: SandboxRuntime get() = SandboxHolder.runtime(context)
    private val desktop: DesktopSession get() = SandboxHolder.desktop(context)
    private var logCallback: IPluginLogCallback? = null

    override fun getPluginInfo(): com.aibox.plugin.PluginInfo = LinuxDescriptor().pluginInfo

    override fun loadModel(request: LoadModelRequest?): LoadModelResult = LoadModelResult().apply {
        success = false
        modelHandle = ""
        errorMessage = "linux_sandbox 是沙盒插件，不提供模型推理能力"
    }

    override fun unload(modelHandle: String?) { /* no-op */ }

    override fun infer(request: InferRequest?, modelHandle: String?): InferResult = unsupportedInfer()

    override fun streamInfer(
        request: InferRequest?,
        modelHandle: String?,
        callback: IStreamCallback?
    ) {
        try {
            callback?.onError("linux_sandbox 不支持推理")
        } catch (_: RemoteException) {
        }
    }

    override fun applyOptimizations(flags: MutableMap<String, String>?) { /* no-op */ }

    override fun setLogCallback(callback: IPluginLogCallback?) {
        logCallback = callback
    }

    override fun getPluginApiVersion(): Int = 3

    override fun getRuntimeInfoBinder(): IBinder = SandboxRuntimeInfo(runtime, desktop)

    override fun getModelImporterBinder(): IBinder? = null

    /**
     * v3 通用扩展槽：向宿主 Agent 暴露可调用工具（IModuleToolProvider）。
     * 宿主 ModuleToolBridge 启用时读取并注册进 ToolRegistry，模型 function calling 可调用。
     */
    override fun getToolProviderBinder(): IBinder = com.aibox.linux.sandbox.LinuxToolProvider(context)

    private fun unsupportedInfer(): InferResult = InferResult().apply {
        success = false
        resultJson = ""
        errorMessage = "linux_sandbox 不支持推理，请通过插件自带沙盒 UI 使用"
    }

    private class SandboxRuntimeInfo(
        private val runtime: SandboxRuntime,
        private val desktop: DesktopSession
    ) : IPluginRuntimeInfo.Stub() {

        override fun getRuntimeInfoJson(): String = JSONObject().apply {
            put("backend", "linux_sandbox")
            put("version", SandboxConfig.VERSION)
            put("state", runtime.state.name)
            put("desktopRunning", desktop.running)
            put("inputOwner", desktop.arbiter.currentOwner.name)
            put("abi", android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "")
            put("deviceSupported", true)
            put("soc", android.os.Build.HARDWARE)
            put("shellEnv", runtime.executor.describe())
            put("rootfsPath", runtime.layout.rootfs.absolutePath)
            put("capabilities", JSONArray().put("terminal_exec").put("browser_cdp")
                .put("screenshot").put("human_takeover").put("self_ui"))
            put("note", "能力经通用扩展槽暴露，宿主零预留；浏览器域不继承 exec")
        }.toString()

        override fun validateConfigJson(configJson: String?): String =
            JSONObject().apply {
                put("ok", true)
                put("errors", JSONArray())
            }.toString()

        override fun probeModel(modelPath: String?, configJson: String?): String =
            JSONObject().apply {
                put("ok", false)
                put("reason", "linux_sandbox 不加载模型")
                put("estimatedRamMb", 0)
            }.toString()
    }
}
