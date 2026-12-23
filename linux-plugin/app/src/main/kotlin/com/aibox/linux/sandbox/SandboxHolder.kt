package com.aibox.linux.sandbox

import android.content.Context

/**
 * 进程级单例：沙盒运行时与桌面会话。
 *
 * 之前 UI、Service、Binder 各自 new 一份 SandboxRuntime/DesktopSession，
 * 导致 Binder 读取的 desktop.running/arbiter 状态与 UI 完全脱节。
 * 现在统一从这里取，保证「安装状态 / 桌面是否运行 / 仲裁归属」全局一致。
 */
object SandboxHolder {

    @Volatile
    private var runtimeRef: SandboxRuntime? = null

    @Volatile
    private var desktopRef: DesktopSession? = null

    fun runtime(ctx: Context): SandboxRuntime {
        val app = ctx.applicationContext
        runtimeRef?.let { return it }
        return synchronized(this) {
            runtimeRef ?: SandboxRuntime(app).also { runtimeRef = it }
        }
    }

    fun desktop(ctx: Context): DesktopSession {
        val app = ctx.applicationContext
        desktopRef?.let { return it }
        return synchronized(this) {
            desktopRef ?: DesktopSession(runtime(app)).also { desktopRef = it }
        }
    }
}
