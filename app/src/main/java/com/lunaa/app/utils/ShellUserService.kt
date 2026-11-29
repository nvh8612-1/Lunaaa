package com.lunaa.app.utils

import com.lunaa.app.IShellService

// Chạy trong tiến trình của Shizuku, với quyền shell (uid 2000), không phải quyền của app
class ShellUserService : IShellService.Stub() {
    override fun exec(command: String): String {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val out = p.inputStream.bufferedReader().readText()
            val err = p.errorStream.bufferedReader().readText()
            p.waitFor()
            out + err
        } catch (e: Exception) {
            "error: ${e.message}"
        }
    }
}
