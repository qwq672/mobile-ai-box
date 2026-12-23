package com.aibox.linux.sandbox

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * 沙盒桌面会话前台服务（对齐宿主 InferenceForegroundService 范式）。
 * Android 8+ 后台服务限制下保活 Xvfb/Chromium/VNC，用户可见常驻通知并可直接回到插件 UI。
 * 使用 framework Notification.Builder（minSdk 28），不引入 androidx 依赖。
 */
class SandboxForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("沙盒桌面会话运行中"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_UPDATE -> {
                val text = intent.getStringExtra(EXTRA_TEXT) ?: "沙盒桌面会话运行中"
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(text))
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        // 服务被系统回收/用户停止时，同步停掉桌面栈，避免孤儿 Xvfb/Chromium
        runCatching { SandboxHolder.desktop(applicationContext).stop() }
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "AIBox Linux 沙盒", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "迷你 Linux 桌面会话保活" }
        )
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, com.aibox.linux.ui.SandboxActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("AIBox Linux 沙盒")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "aibox_linux_sandbox"
        private const val NOTIFICATION_ID = 20221
        const val ACTION_STOP = "com.aibox.linux.sandbox.STOP"
        const val ACTION_UPDATE = "com.aibox.linux.sandbox.UPDATE"
        const val EXTRA_TEXT = "text"
    }
}
