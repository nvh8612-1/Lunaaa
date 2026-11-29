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

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IShellService.Stub.asInterface(binder)
            binding = false
            DiagLog.write(TAG, "Đã kết nối dịch vụ shell của Shizuku")
            Thread { keepAlive() }.start()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            binding = false
            DiagLog.write(TAG, "Mất kết nối dịch vụ shell")
        }
    }

    // Gọi khi bắt đầu cuộc gọi. Không làm gì nếu Shizuku đang dừng hoặc chưa được cấp quyền.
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
            val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellUserService::class.java.name))
                .processNameSuffix("shell")
                .daemon(false)
                .version(1)
            binding = true
            Shizuku.bindUserService(args, connection)
        } catch (e: Throwable) {
            binding = false
            DiagLog.write(TAG, "Bind lỗi: ${e.message}")
        }
    }

    fun exec(command: String): String? = try {
        service?.exec(command)
    } catch (e: Throwable) {
        null
    }

    // Đưa app vào danh sách không bị hệ thống dừng nền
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
