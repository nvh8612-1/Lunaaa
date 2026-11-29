package com.lunaa.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import com.lunaa.app.DiagLog
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import kotlin.math.abs

// Bong bóng nhỏ (view gốc) bám mép màn hình. Bấm bong bóng để mở popup nhỏ.
// Popup chỉ chiếm đúng khung của nó, mọi chạm bên ngoài đi xuống app bên dưới.
class CallPopupManager(
    private val context: Context,
    private val onDecline: () -> Unit,
    private val onShare: () -> Unit,
    private val onSend: (String) -> Unit,
    private val onMic: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val bubbleSize = dp(56)

    private var active = false
    private var cardOpen = false
    private var cardAdded = false
    private var bubbleAdded = false
    private var unread = 0
    private var lastHeightDp = 420
    private var lastRoom = ""
    private var lastSharing = false
    private var lastMic = true
    private var lastParticipants = "[]"
    private val chatLog = ArrayList<String>()

    // WebView của popup, giữ lại giữa các lần mở để không mất trạng thái
    private var webView: WebView? = null
    private var pageReady = false

    // Bong bóng
    private var bubble: TextView? = null
    private val bubbleParams = WindowManager.LayoutParams(
        bubbleSize, bubbleSize, overlayType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = 200
    }

    // Màn hình người khác chia sẻ, hiển thị phía trên khung popup
    private var remoteTrack: VideoTrack? = null
    private var eglCtx: EglBase.Context? = null
    private var videoView: SurfaceViewRenderer? = null
    private var videoSink: VideoTrack? = null

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun post(block: () -> Unit) {
        main.post {
            try {
                block()
            } catch (e: Throwable) {
                DiagLog.write("Popup", "Lỗi ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    // ---- Vòng đời ----

    fun show(roomId: String) {
        lastRoom = roomId
        if (!Settings.canDrawOverlays(context)) {
            DiagLog.write("Popup", "Chưa có quyền hiển thị trên ứng dụng khác")
            return
        }
        active = true
        ensureWebView()
        addBubble()
    }

    // App mở lại: ẩn bong bóng và popup
    fun hide() {
        active = false
        closeCard()
        removeBubble()
    }

    fun reset() {
        hide()
        detachVideo()
        try {
            if (cardAdded) webView?.let { wm.removeView(it) }
        } catch (_: Exception) {
        }
        cardAdded = false
        webView?.destroy()
        webView = null
        pageReady = false
        unread = 0
        lastRoom = ""
        lastSharing = false
        lastParticipants = "[]"
        chatLog.clear()
        remoteTrack = null
        eglCtx = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView() {
        if (webView != null) return
        webView = WebView(context.applicationContext).apply {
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
    }

    // ---- Bong bóng ----

    private fun makeBubble(): TextView {
        val tv = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#5865F2"))
            }
        }
        var sx = 0
        var sy = 0
        var tx = 0f
        var ty = 0f
        tv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = bubbleParams.x
                    sy = bubbleParams.y
                    tx = e.rawX
                    ty = e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    bubbleParams.x = sx + (e.rawX - tx).toInt()
                    bubbleParams.y = sy + (e.rawY - ty).toInt()
                    try {
                        wm.updateViewLayout(tv, bubbleParams)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (abs(e.rawX - tx) < 10 && abs(e.rawY - ty) < 10) openCard() else snapToEdge()
                    true
                }
                else -> false
            }
        }
        return tv
    }

    // Bám vào mép trái hoặc phải gần nhất
    private fun snapToEdge() {
        val dm = context.resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        bubbleParams.x = if (bubbleParams.x + bubbleSize / 2 < screenW / 2) dp(6) else screenW - bubbleSize - dp(6)
        bubbleParams.y = bubbleParams.y.coerceIn(dp(40), screenH - bubbleSize - dp(40))
        bubble?.let {
            try {
                wm.updateViewLayout(it, bubbleParams)
            } catch (_: Exception) {
            }
        }
    }

    private fun addBubble() {
        if (!active || bubbleAdded || cardOpen) return
        if (bubble == null) bubble = makeBubble()
        try {
            wm.addView(bubble, bubbleParams)
            bubbleAdded = true
        } catch (e: Exception) {
            DiagLog.write("Popup", "Hiện bong bóng lỗi: ${e.message}")
        }
        refreshBubble()
    }

    private fun removeBubble() {
        if (!bubbleAdded) return
        try {
            wm.removeView(bubble)
        } catch (_: Exception) {
        }
        bubbleAdded = false
    }

    private fun refreshBubble() {
        bubble?.text = if (unread > 0) unread.toString() else "Chat"
    }

    // ---- Popup nhỏ ----

    private fun screenWpx(): Int = context.resources.displayMetrics.widthPixels
    private fun screenHpx(): Int = context.resources.displayMetrics.heightPixels

    // Khung hình người khác chia sẻ: 16:9, không chiếm quá 35% chiều cao màn hình
    private fun videoWidthPx(): Int = minOf(dp(330), screenWpx() - dp(16))
    private fun videoHeightPx(): Int = minOf(videoWidthPx() * 9 / 16, screenHpx() * 35 / 100)

    // Tính lại mỗi lần cần, để đúng với hướng màn hình hiện tại
    private fun cardParams(h: Int): WindowManager.LayoutParams {
        val w = minOf(dp(330), screenWpx() - dp(16))
        val hPx = minOf(dp(h), screenHpx() - dp(24))
        val topPx = if (videoView != null) dp(20) + videoHeightPx() + dp(10) else dp(60)
        val yPx = minOf(topPx, screenHpx() - hPx - dp(8)).coerceAtLeast(0)
        return WindowManager.LayoutParams(
            w, hPx, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            this.y = yPx
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }
    }

    private fun openCard() {
        if (cardOpen || !active) return
        ensureWebView()
        cardOpen = true
        unread = 0
        refreshBubble()
        removeBubble()
        attachVideo()
        val view = webView ?: return
        try {
            if (cardAdded) {
                wm.updateViewLayout(view, cardParams(lastHeightDp))
            } else {
                wm.addView(view, cardParams(lastHeightDp))
                cardAdded = true
            }
        } catch (e: Exception) {
            DiagLog.write("Popup", "Mở popup lỗi: ${e.message}")
            cardOpen = false
            addBubble()
        }
    }

    fun closeCard() {
        if (!cardOpen) return
        cardOpen = false
        detachVideo()
        webView?.let {
            if (cardAdded) {
                try {
                    wm.removeView(it)
                } catch (_: Exception) {
                }
                cardAdded = false
            }
        }
        addBubble()
    }

    private fun updateCard() {
        if (!cardOpen || !cardAdded) return
        val view = webView ?: return
        try {
            wm.updateViewLayout(view, cardParams(lastHeightDp))
        } catch (e: Exception) {
            DiagLog.write("Popup", "Cập nhật vị trí lỗi: ${e.message}")
        }
    }

    // Xoay màn hình: đặt lại bong bóng, popup và khung hình theo kích thước mới
    fun onScreenChanged() {
        post {
            if (bubbleAdded) snapToEdge()
            if (cardOpen && cardAdded) {
                if (videoView != null) attachVideo()
                updateCard()
            }
        }
    }

    // ---- Video người khác chia sẻ ----

    fun setRemoteVideo(track: VideoTrack?, egl: EglBase.Context?) {
        post {
            remoteTrack = track
            eglCtx = egl
            if (cardOpen) attachVideo()
            updateCard()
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
                videoWidthPx(), videoHeightPx(), overlayType(),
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

    // ---- Trạng thái gửi vào popup ----

    fun setSharing(on: Boolean) {
        lastSharing = on
        exec("setSharing($on);")
    }

    fun setMic(on: Boolean) {
        lastMic = on
        exec("setMicState($on);")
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
        if (!self && !cardOpen) {
            unread++
            refreshBubble()
        }
    }

    private fun exec(js: String) {
        if (!pageReady) return
        webView?.evaluateJavascript(js, null)
    }

    private fun replay() {
        exec("setRoom(${JSONObject.quote(lastRoom)});")
        exec("setSharing($lastSharing);")
        exec("setMicState($lastMic);")
        exec("setParticipants(${JSONObject.quote(lastParticipants)});")
        chatLog.forEach { exec("addChatMessage(${JSONObject.quote(it)});") }
    }

    // ---- Cầu nối JS -> Android ----

    private inner class Bridge {
        @JavascriptInterface
        fun setPopupHeight(h: Int) {
            post {
                lastHeightDp = h.coerceIn(200, (context.resources.displayMetrics.heightPixels / density).toInt() - 100)
                updateCard()
            }
        }

        @JavascriptInterface
        fun close() {
            post { closeCard() }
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
