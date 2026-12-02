package com.lunaa.app

import android.app.Application
import java.io.PrintWriter
import java.io.StringWriter

class LunaaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DiagLog.init(this)
        // Kiểm tra cập nhật định kỳ ở nền, tối thiểu 15 phút (giới hạn của Android)
        androidx.work.WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "lunaa_update",
            androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            androidx.work.PeriodicWorkRequestBuilder<UpdateWorker>(15, java.util.concurrent.TimeUnit.MINUTES)
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                        .build()
                )
                .build()
        )
        // Đăng ký listener Shizuku sớm để không bỏ lỡ binder
        com.lunaa.app.utils.ShizukuHelper.diagnose(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            DiagLog.write("CRASH", "luồng ${thread.name}:\n$sw")
            try {
                RecoveryState.scheduleRejoin(this)
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
