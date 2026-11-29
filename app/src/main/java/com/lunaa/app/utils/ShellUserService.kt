package com.lunaa.app.utils

import com.lunaa.app.IShellService

// Chạy trong tiến trình của Shizuku với quyền shell, vẫn sống khi app bị tắt (daemon)
class ShellUserService : IShellService.Stub() {
    @Volatile
    private var watching = false

    @Volatile
    private var watchPkg = ""
    private var worker: Thread? = null

    override fun exec(command: String): String = shell(command)

    private fun shell(command: String): String {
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

    // Khi đang bật theo dõi mà tiến trình app không còn, gọi RejoinReceiver để hiện popup khôi phục
    override fun watch(pkg: String, on: Boolean) {
        watchPkg = pkg
        watching = on
        if (on && worker == null) {
            worker = Thread {
                while (true) {
                    try {
                        Thread.sleep(10_000)
                    } catch (e: InterruptedException) {
                        break
                    }
                    if (!watching) continue
                    val pid = shell("pidof $watchPkg").trim()
                    if (pid.isEmpty() || pid.startsWith("error")) {
                        shell("am broadcast -n $watchPkg/.RejoinReceiver")
                        try {
                            Thread.sleep(40_000)
                        } catch (e: InterruptedException) {
                            break
                        }
                    }
                }
            }.also {
                it.isDaemon = true
                it.start()
            }
        }
    }
}
