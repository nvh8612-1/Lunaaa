package com.lunaa.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters

// Chạy định kỳ ở nền (tối thiểu 15 phút). Có bản mới thì chỉ hiện thông báo, không mở app.
class UpdateWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        return try {
            val info = UpdateManager.checkNow(applicationContext) ?: return Result.success()
            notifyNew(applicationContext, info)
            Result.success()
        } catch (e: Throwable) {
            DiagLog.write("Update", "kiểm tra nền lỗi: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val NOTIFY_ID = 4020

        fun notifyNew(ctx: Context, info: UpdateManager.Info) {
            val prefs = ctx.getSharedPreferences("lunaa_settings", Context.MODE_PRIVATE)
            // Mỗi phiên bản chỉ thông báo một lần
            if (prefs.getLong("notified_update", 0L) >= info.code) return
            prefs.edit().putLong("notified_update", info.code).apply()

            val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
            val channelId = "lunaa_update"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                mgr.createNotificationChannel(
                    NotificationChannel(channelId, "Cập nhật ứng dụng", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val open = PendingIntent.getActivity(
                ctx, 0,
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            mgr.notify(
                NOTIFY_ID,
                NotificationCompat.Builder(ctx, channelId)
                    .setContentTitle("Bản cập nhật mới đã đến")
                    .setContentText("Lunaa ${info.name} đã có. Chạm để cập nhật.")
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build()
            )
        }
    }
}
