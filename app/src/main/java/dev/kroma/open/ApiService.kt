package dev.kroma.open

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

/**
 * 本地 HTTP 接口的常驻前台服务：App 切到后台/锁屏后 8081 仍然应答。
 * 生成本身仍走 MainActivity.generate()（要求进程活着、MainActivity 实例在）。
 */
class ApiService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Lang.load(this)
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("Metheus-Qing API")
            .setContentText((if (ApiServer.lan) "0.0.0.0" else "127.0.0.1") + ":${ApiServer.port}")
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, n)
        ApiServer.start(this)
        return START_STICKY
    }

    override fun onDestroy() {
        ApiServer.stop()
        super.onDestroy()
    }

    companion object {
        private const val CH = "api_run"
        private const val ID = 3

        fun ensure(ctx: Context) {
            runCatching {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(NotificationChannel(CH, "API", NotificationManager.IMPORTANCE_LOW))
                ctx.startForegroundService(Intent(ctx, ApiService::class.java))
            }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, ApiService::class.java)) }
        }
    }
}
