package com.lunaa.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.lunaa.app.DiagLog

// Cửa sổ nổi phát video YouTube bằng trình phát nhúng chính thức (IFrame API).
// Không trích xuất luồng video. Có thanh tiêu đề để kéo, nút đóng, đổi kích thước từ giao diện.
class VideoPopupManager(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val headerPx = dp(28)

    private var root: LinearLayout? = null
    private var webView: WebView? = null
    private var params: WindowManager.LayoutParams? = null
    private var widthDp = 300
    private var webHeightDp = 260

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun screenW(): Int = context.resources.displayMetrics.widthPixels
    private fun screenH(): Int = context.resources.displayMetrics.heightPixels

    private fun post(block: () -> Unit) {
        main.post {
            try {
                block()
            } catch (e: Throwable) {
                DiagLog.write("Video", "Lỗi ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun applySize(p: WindowManager.LayoutParams) {
        p.width = minOf(dp(widthDp), screenW() - dp(16))
        p.height = minOf(headerPx + dp(webHeightDp), screenH() - dp(24))
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    fun show() {
        if (root != null) return
        if (!Settings.canDrawOverlays(context)) {
            DiagLog.write("Video", "Chưa có quyền hiển thị trên ứng dụng khác")
            return
        }
        try {
            val web = WebView(context.applicationContext).apply {
                setBackgroundColor(Color.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webChromeClient = WebChromeClient()
                addJavascriptInterface(Bridge(), "VideoBridge")
            }
            val html = context.assets.open("video/index.html").bufferedReader().use { it.readText() }
            // Địa chỉ gốc https để trình phát YouTube chấp nhận nhúng
            web.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "utf-8", null)

            val header = FrameLayout(context).apply { setBackgroundColor(Color.parseColor("#111827")) }
            val title = TextView(context).apply {
                text = "YouTube"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11f
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            header.addView(title, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val close = TextView(context).apply {
                text = "×"
                setTextColor(Color.WHITE)
                textSize = 18f
                gravity = Gravity.CENTER
                setOnClickListener { hide() }
            }
            header.addView(close, FrameLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))

            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.BLACK)
            }
            box.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerPx))
            box.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

            val p = WindowManager.LayoutParams(
                dp(widthDp), headerPx + dp(webHeightDp), overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(8)
                y = dp(120)
            }
            applySize(p)

            // Kéo cửa sổ bằng thanh tiêu đề (tính bằng toạ độ màn hình nên không bị lệch khi cửa sổ di chuyển)
            var sx = 0
            var sy = 0
            var tx = 0f
            var ty = 0f
            header.setOnTouchListener { _, e ->
                val cur = params
                val view = root
                if (cur == null || view == null) return@setOnTouchListener false
                try {
                    when (e.action) {
                        MotionEvent.ACTION_DOWN -> {
                            sx = cur.x
                            sy = cur.y
                            tx = e.rawX
                            ty = e.rawY
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            cur.x = (sx + (e.rawX - tx).toInt()).coerceIn(0, maxOf(0, screenW() - cur.width))
                            cur.y = (sy + (e.rawY - ty).toInt()).coerceIn(0, maxOf(0, screenH() - cur.height))
                            wm.updateViewLayout(view, cur)
                            true
                        }
                        else -> false
                    }
                } catch (t: Throwable) {
                    DiagLog.write("Video", "Kéo cửa sổ lỗi: ${t.message}")
                    true
                }
            }

            wm.addView(box, p)
            root = box
            webView = web
            params = p
        } catch (e: Throwable) {
            DiagLog.write("Video", "Mở video lỗi: ${e.javaClass.simpleName} ${e.message}")
            hide()
        }
    }

    fun hide() {
        root?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        root = null
        webView?.destroy()
        webView = null
        params = null
    }

    // Xoay màn hình: co cửa sổ lại cho vừa
    fun onScreenChanged() {
        post { resize() }
    }

    private fun resize() {
        val p = params ?: return
        val view = root ?: return
        applySize(p)
        p.x = p.x.coerceIn(0, maxOf(0, screenW() - p.width))
        p.y = p.y.coerceIn(0, maxOf(0, screenH() - p.height))
        wm.updateViewLayout(view, p)
    }

    private inner class Bridge {
        @JavascriptInterface
        fun setWidth(w: Int) {
            post {
                widthDp = w.coerceIn(200, 480)
                resize()
            }
        }

        @JavascriptInterface
        fun setHeight(h: Int) {
            post {
                webHeightDp = h.coerceIn(120, 640)
                resize()
            }
        }

        @JavascriptInterface
        fun log(msg: String) {
            DiagLog.write("VideoJS", msg)
        }
    }
}
