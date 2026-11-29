package com.lunaa.app

import android.app.Application
import java.io.PrintWriter
import java.io.StringWriter

class LunaaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DiagLog.init(this)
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
