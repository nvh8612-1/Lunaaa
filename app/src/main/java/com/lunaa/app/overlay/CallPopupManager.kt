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
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import com.lunaa.app.DiagLog

// Popup nổi: hiển thị assets/popup/index.html trong cửa sổ overlay.
// Chế độ bong bóng: cửa sổ hẹp sát mép phải/trái. Chế độ mở: cửa sổ toàn màn hình.
class CallPopupManager(
    private val context: Context,
    private val onDecline: () -> Unit,
    private val onShare: () -> Unit,
    private val onSend: (String) -> Unit,
    private val onMic: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())

    // Chạy trên luồng chính, bắt mọi lỗi để không làm sập app
    private fun post(block: () -> Unit) {
        main.post {
            try {
                block()
            } catch (e: Throwable) {
                DiagLog.write("Popup", "Lỗi ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private var webView: WebView? = null
    private var attached = false
    private var pageReady = false
    private var open = false
    private var side = "right"

    // Màn hình người khác đang chia sẻ, hiển thị phía trên khung popup
    private var remoteTrack: VideoTrack? = null
    private var eglCtx: EglBase.Context? = null
    private var videoView: SurfaceViewRenderer? = null
    private var videoSink: VideoTrack? = null
    private var lastHeightDp = 470
    private var lastMic = true

    // Trạng thái để phát lại khi WebView được tạo lại
    private var lastRoom = ""
    private var lastSharing = false
    private var lastParticipants = "[]"
    private val chatLog = ArrayList<String>()

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun bubbleParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        dp(64), WindowManager.LayoutParams.MATCH_PARENT, overlayType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = (if (side == "left") Gravity.START else Gravity.END) or Gravity.TOP
    }

    private fun openParams(hDp: Int = 470): WindowManager.LayoutParams = WindowManager.LayoutParams(
        dp(330), dp(hDp), overlayType(),
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = if (videoView != null) dp(216) else dp(60)
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
    }

    // Hiện bong bóng. Gọi lại khi đang hiện thì chỉ cập nhật tên phòng.
    fun show(roomId: String) {
        try {
            showInner(roomId)
        } catch (e: Throwable) {
            DiagLog.write("Popup", "Hiện popup lỗi: ${e.javaClass.simpleName} ${e.message}")
            hide()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showInner(roomId: String) {
        lastRoom = roomId
        if (attached) {
            exec("setRoom(${JSONObject.quote(roomId)});")
            return
        }
        if (!Settings.canDrawOverlays(context)) return

        val view = WebView(context.applicationContext).apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView?, url: String?) {
                    pageReady = true
                    replay()
                }
            }
            addJavascriptInterface(Bridge(), "PopupBridge")
            loadUrl("file:///android_asset/popup/index.html")
        }
        webView = view
        try {
            wm.addView(view, bubbleParams())
        } catch (e: Exception) {
            webView = null
            view.destroy()
            throw e
        }
        attached = true
        open = false
    }

    fun hide() {
        detachVideo()
        if (!attached) return
        try {
            webView?.let { wm.removeView(it) }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        webView?.destroy()
        webView = null
        attached = false
        pageReady = false
        open = false
    }

    // Gọi khi kết thúc cuộc gọi: ẩn và xóa trạng thái
    fun reset() {
        hide()
        lastRoom = ""
        lastSharing = false
        lastParticipants = "[]"
        chatLog.clear()
    }

    fun setMic(on: Boolean) {
        lastMic = on
        exec("setMicState($on);")
    }

    fun setRemoteVideo(track: VideoTrack?, egl: EglBase.Context?) {
        main.post {
            try {
                remoteTrack = track
                eglCtx = egl
                if (open) attachVideo()
                updateCard()
            } catch (e: Throwable) {
                DiagLog.write("Popup", "Video lỗi: ${e.javaClass.simpleName} ${e.message}")
            }
        }
    }

    private fun attachVideo() {
        detachVideo()
        val track = remoteTrack ?: return
        val egl = eglCtx ?: return
        if (!Settings.canDrawOverlays(context)) return
        val v = SurfaceViewRenderer(context)
        v.init(egl, null)
        v.setEnableHardwareScaler(true)
        v.setMirror(false)
        track.addSink(v)
        wm.addView(
            v,
            WindowManager.LayoutParams(
                dp(330), dp(186), overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(20)
            }
        )
        videoView = v
        videoSink = track
    }

    private fun detachVideo() {
        val v = videoView ?: return
        videoView = null
        try {
            videoSink?.removeSink(v)
        } catch (_: Exception) {
        }
        videoSink = null
        try {
            wm.removeView(v)
        } catch (_: Exception) {
        }
        v.release()
    }

    // Đẩy khung popup xuống khi có video phía trên
    private fun updateCard() {
        if (!open) return
        val view = webView ?: return
        try {
            wm.updateViewLayout(view, openParams(lastHeightDp))
        } catch (e: Exception) {
            DiagLog.write("Popup", "Cập nhật vị trí lỗi: ${e.message}")
        }
    }

    fun setSharing(on: Boolean) {
        lastSharing = on
        exec("setSharing($on);")
    }

    fun setParticipants(json: String) {
        lastParticipants = json
        exec("setParticipants(${JSONObject.quote(json)});")
    }

    fun setVoice(json: String) {
        exec("setVoiceLevels(${JSONObject.quote(json)});")
    }

    fun addChat(name: String, text: String, self: Boolean) {
        val json = JSONObject().put("name", name).put("text", text).put("self", self).toString()
        chatLog.add(json)
        if (chatLog.size > 100) chatLog.removeAt(0)
        exec("addChatMessage(${JSONObject.quote(json)});")
    }

    private fun exec(js: String) {
        if (!pageReady) return
        webView?.evaluateJavascript(js, null)
    }

    // Phát lại toàn bộ trạng thái sau khi trang được tải xong
    private fun replay() {
        exec("setRoom(${JSONObject.quote(lastRoom)});")
        exec("setSharing($lastSharing);")
        exec("setMicState($lastMic);")
        exec("setParticipants(${JSONObject.quote(lastParticipants)});")
        chatLog.forEach { exec("addChatMessage(${JSONObject.quote(it)});") }
    }

    private fun applyOpen(on: Boolean) {
        val view = webView ?: return
        open = on
        if (on) attachVideo() else detachVideo()
        try {
            wm.updateViewLayout(view, if (on) openParams(lastHeightDp) else bubbleParams())
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // Cầu nối JS -> Android. Các hàm này chạy trên luồng nền, nên chuyển sang luồng chính.
    private inner class Bridge {
        @JavascriptInterface
        fun setPopupOpen(on: Boolean) {
            post { applyOpen(on) }
        }

        @JavascriptInterface
        fun setSide(value: String) {
            post {
                side = if (value == "left") "left" else "right"
                if (!open) applyOpen(false)
            }
        }

        @JavascriptInterface
        fun setPopupHeight(h: Int) {
            post {
                if (!open) return@post
                val view = webView ?: return@post
                val maxDp = context.resources.displayMetrics.heightPixels / density
                val target = h.coerceIn(200, (maxDp - 100).toInt().coerceAtLeast(200))
                lastHeightDp = target
                try {
                    wm.updateViewLayout(view, openParams(target))
                } catch (e: Exception) {
                    DiagLog.write("Popup", "Đổi chiều cao lỗi: ${e.message}")
                }
            }
        }

        @JavascriptInterface
        fun toggleMic() {
            post { onMic() }
        }

        @JavascriptInterface
        fun decline() {
            post { onDecline() }
        }

        @JavascriptInterface
        fun toggleShare() {
            post { onShare() }
        }

        @JavascriptInterface
        fun sendChat(text: String) {
            DiagLog.write("Chat", "gửi (${text.length} ký tự): ${text.take(30)}")
            post { onSend(text) }
        }

        @JavascriptInterface
        fun log(msg: String) {
            DiagLog.write("PopupJS", msg)
        }
    }
}
