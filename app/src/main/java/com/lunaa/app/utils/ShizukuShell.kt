package com.lunaa.app.utils

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import com.lunaa.app.DiagLog
import com.lunaa.app.IShellService
import rikka.shizuku.Shizuku

object ShizukuShell {
    private const val TAG = "ShizukuShell"

    @Volatile
    private var service: IShellService? = null

    @Volatile
    private var binding = false
    private var pkg = ""

    @Volatile
    private var pendingWatch: Boolean? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IShellService.Stub.asInterface(binder)
            binding = false
            DiagLog.write(TAG, "Đã kết nối dịch vụ shell của Shizuku")
            Thread {
                applyWatch()
                keepAlive()
            }.start()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            binding = false
            DiagLog.write(TAG, "Mất kết nối dịch vụ shell")
        }
    }

    fun connect(context: Context) {
        pkg = context.packageName
        if (service != null || binding) return
        if (!ShizukuHelper.isShizukuAvailable()) {
            DiagLog.write(TAG, "Shizuku đang dừng, bỏ qua chạy nền tự động")
            return
        }
        if (!ShizukuHelper.hasPermission()) {
            DiagLog.write(TAG, "Chưa được cấp quyền Shizuku")
            return
        }
        try {
            // daemon = true: dịch vụ shell vẫn sống khi app bị tắt, để theo dõi và gọi lại popup
            val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellUserService::class.java.name))
                .processNameSuffix("shell")
                .daemon(true)
                .version(2)
            binding = true
            Shizuku.bindUserService(args, connection)
        } catch (e: Throwable) {
            binding = false
            DiagLog.write(TAG, "Bind lỗi: ${e.message}")
        }
    }

    // Bật khi vào phòng, tắt khi rời phòng. Khi bật mà app bị đóng, Shizuku gọi lại popup khôi phục.
    fun setWatch(context: Context, on: Boolean) {
        pendingWatch = on
        val app = context.applicationContext
        Thread {
            ShizukuHelper.awaitBinder(5000)
            connect(app)
            applyWatch()
        }.start()
    }

    private fun applyWatch() {
        val on = pendingWatch ?: return
        val s = service ?: return
        try {
            s.watch(pkg, on)
            pendingWatch = null
            DiagLog.write(TAG, "Bộ theo dõi: ${if (on) "bật" else "tắt"}")
        } catch (e: Throwable) {
            DiagLog.write(TAG, "Đặt bộ theo dõi lỗi: ${e.message}")
        }
    }

    fun exec(command: String): String? = try {
        service?.exec(command)
    } catch (e: Throwable) {
        null
    }

    private fun keepAlive() {
        if (pkg.isEmpty()) return
        listOf(
            "dumpsys deviceidle whitelist +$pkg",
            "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow",
            "cmd appops set $pkg RUN_IN_BACKGROUND allow"
        ).forEach { cmd ->
            DiagLog.write(TAG, "$cmd -> ${exec(cmd)?.take(120)}")
        }
    }
}
