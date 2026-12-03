package com.lunaa.app

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.lunaa.app.utils.ShizukuShell
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Kiểm tra bản mới trên GitHub Releases (so sánh versionCode), tải và mở trình cài đặt
object UpdateManager {
    private const val API = "https://api.github.com/repos/nvh8612-1/Lunaaa/releases/latest"
    private const val FILE = "Lunaa.apk"
    private const val INTERVAL_MS = 10 * 60_000L

    data class Info(val code: Long, val name: String, val url: String)

    @Volatile
    var pending: Info? = null

    fun checkAsync(ctx: Context, onFound: (Info) -> Unit) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences("lunaa_settings", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("last_update_check", 0L) < INTERVAL_MS) return
        Thread {
            try {
                val info = fetchLatest(app)
                prefs.edit().putLong("last_update_check", System.currentTimeMillis()).apply()
                pending = info
                if (info != null) {
                    DiagLog.write("Update", "có bản mới ${info.name} (${info.code})")
                    onFound(info)
                }
            } catch (e: Throwable) {
                DiagLog.write("Update", "kiểm tra lỗi: ${e.message}")
            }
        }.start()
    }

    // Kiểm tra đồng bộ, dùng trong nền (WorkManager)
    fun checkNow(ctx: Context): Info? {
        val app = ctx.applicationContext
        val info = fetchLatest(app)
        app.getSharedPreferences("lunaa_settings", Context.MODE_PRIVATE).edit()
            .putLong("last_update_check", System.currentTimeMillis()).apply()
        pending = info
        return info
    }

    private fun fetchLatest(ctx: Context): Info? {
        val c = URL(API).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        if (c.responseCode != 200) return null
        val json = JSONObject(c.inputStream.bufferedReader().readText())
        val code = json.optString("tag_name").removePrefix("v").toLongOrNull() ?: return null
        val current = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
        if (code <= current) return null
        val assets = json.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk")) {
                return Info(code, "1.0.$code", a.getString("browser_download_url"))
            }
        }
        return null
    }

    // Tải APK trực tiếp trong app, tự theo dõi chuyển hướng của GitHub. done chạy trên luồng chính.
    fun download(ctx: Context, url: String, done: (File?) -> Unit) {
        val app = ctx.applicationContext
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val file: File? = try {
                val dir = app.getExternalFilesDir("update") ?: throw IllegalStateException("không có thư mục")
                dir.mkdirs()
                val f = File(dir, FILE)
                if (f.exists()) f.delete()
                var current = url
                var conn: HttpURLConnection
                var hops = 0
                while (true) {
                    conn = URL(current).openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 30_000
                    conn.setRequestProperty("User-Agent", "Lunaa")
                    val code = conn.responseCode
                    if (code in 300..399 && hops < 5) {
                        current = conn.getHeaderField("Location") ?: throw IllegalStateException("chuyển hướng thiếu Location")
                        conn.disconnect()
                        hops++
                        continue
                    }
                    break
                }
                if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
                conn.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
                conn.disconnect()
                DiagLog.write("Update", "tải xong ${f.length()} byte")
                f
            } catch (e: Throwable) {
                DiagLog.write("Update", "tải lỗi: ${e.message}")
                null
            }
            handler.post { done(file) }
        }.start()
    }

    // Có Shizuku: cài im lặng bằng pm install. Không có: mở trình cài đặt để người dùng xác nhận.
    fun installFile(ctx: Context, file: File, onMsg: (String) -> Unit) {
        val ok = try {
            ShizukuShell.exec("pm install -r \"${file.absolutePath}\"")?.contains("Success") == true
        } catch (_: Throwable) {
            false
        }
        if (ok) {
            onMsg("Đã cập nhật, mở lại Lunaa để dùng bản mới")
        } else {
            onMsg("Xác nhận cài đặt để cập nhật")
            install(ctx, file)
        }
    }

    fun install(ctx: Context, file: File) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
