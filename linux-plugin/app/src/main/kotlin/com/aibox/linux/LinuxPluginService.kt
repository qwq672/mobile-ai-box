package com.aibox.linux

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.aibox.linux.sandbox.SandboxRuntime
import com.aibox.plugin.api.PluginConstants

/**
 * 通用后端插件 Service —— 宿主通过 BACKEND_PLUGIN action 发现并绑定。
 *
 * 延续「宿主零预留」：Service 侧复用宿主通用发现/绑定通道，onBind 返回 [LinuxBinder]
 * （实现通用 IPluginInterface + 扩展槽）；UI 全在 [com.aibox.linux.ui.SandboxActivity]。
 */
class LinuxPluginService : Service() {

    private val runtime by lazy { com.aibox.linux.sandbox.SandboxHolder.runtime(applicationContext) }
    private val binder by lazy { LinuxBinder(applicationContext) }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "LinuxPluginService created (完整沙盒, state=${runtime.state})")
    }

    override fun onBind(intent: Intent?): IBinder {
        Log.i(TAG, "onBind action=${intent?.action}")
        return binder
    }

    companion object {
        private const val TAG = "aibox.plugin.linux.service"
        // 共享常量来自 plugin-api AAR，不再各插件硬编码 action 字符串。
        const val ACTION_BACKEND_PLUGIN = PluginConstants.ACTION_BACKEND_PLUGIN
    }
}
