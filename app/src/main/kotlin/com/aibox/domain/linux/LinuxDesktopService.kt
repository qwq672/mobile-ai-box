package com.aibox.domain.linux

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.aibox.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Linux 桌面前台服务：防止用户切到桌面/WebView 或切后台时系统回收 proot 子进程。 */
class LinuxDesktopService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = LinuxRuntimeProvider.desktop(this)
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch {
                    session.stopFromService()
                    stopForegroundCompat()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            else -> {
                startForegroundWithNotification()
                val distro = intent?.getStringExtra(EXTRA_DISTRO)
                scope.launch {
                    val res = session.start(distro)
                    if (res.isFailure) {
                        stopForegroundCompat()
                        stopSelf()
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "aibox_linux_desktop"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "Linux 桌面会话", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(Intent.ACTION_MAIN)
        val contentPi = PendingIntent.getActivity(
            this, 1, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, LinuxDesktopService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this, 2, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AIBox Linux 桌面运行中")
            .setContentText("内置沙盒桌面环境后台保活 · 点击返回 AIBox 查看")
            .setContentIntent(contentPi)
            .addAction(0, "停止桌面", stopPi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    companion object {
        private const val NOTIF_ID = 29301
        private const val ACTION_START = "com.aibox.domain.linux.desktop.START"
        private const val ACTION_STOP = "com.aibox.domain.linux.desktop.STOP"
        private const val EXTRA_DISTRO = "distro"

        fun start(context: Context, distroId: String? = null) {
            val intent = Intent(context, LinuxDesktopService::class.java).apply {
                action = ACTION_START
                distroId?.let { putExtra(EXTRA_DISTRO, it) }
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, LinuxDesktopService::class.java).apply { action = ACTION_STOP }
            runCatching { context.startService(intent) }
        }
    }
}
