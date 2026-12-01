package com.lunaa.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.lunaa.app.DiagLog
import com.lunaa.app.RecoveryState
import com.lunaa.app.overlay.RejoinPopupManager

// Giữ bong bóng "!" khôi phục chạy nền. Tự kiểm tra và tạo lại bong bóng nếu bị mất hoặc lỗi.
class RejoinService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var retries = 0

    private val ensure = Runnable { ensureBubble() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startFg()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureBubble()
        return START_STICKY
    }

    private fun ensureBubble() {
        handler.removeCallbacks(ensure)
        val st = RecoveryState.read(this)
        if (!st.inCall || com.lunaa.app.service.LunaaCallService.isRunning) {
            // Đã vào lại phòng hoặc không còn cuộc gọi: không cần bong bóng
            stopSelf()
            return
        }
        try {
            RejoinPopupManager(applicationContext).show(st.room, st.preset)
            retries = 0
        } catch (e: Throwable) {
            DiagLog.write("Rejoin", "Tạo bong bóng lỗi, thử lại: ${e.javaClass.simpleName} ${e.message}")
            if (retries < 10) retries++
        }
        // Kiểm tra định kỳ: nếu bong bóng bị mất thì tạo lại (thử lại nhanh hơn khi vừa lỗi)
        handler.postDelayed(ensure, if (retries > 0) 3_000L else 5_000L)
    }

    // Bị hệ thống dừng khi bị vuốt khỏi danh sách: hẹn khởi động lại
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        RecoveryState.scheduleRejoin(applicationContext, 1_000L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun startFg() {
        val channelId = "lunaa_rejoin_bg"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(channelId, "Khôi phục cuộc gọi", NotificationManager.IMPORTANCE_MIN).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            )
        }
        val n: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Lunaa đang giữ cuộc gọi")
            .setContentText("Bấm bong bóng ! để tham gia lại")
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFY_ID, n)
        }
    }

    companion object {
        private const val NOTIFY_ID = 6001

        fun start(ctx: Context) {
            val i = Intent(ctx, RejoinService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (e: Throwable) {
                DiagLog.write("Rejoin", "Không khởi động được dịch vụ bong bóng: ${e.message}")
            }
        }
    }
}
