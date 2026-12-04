package com.lunaa.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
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
    private val onMic: () -> Unit,
    private val onRecord: () -> Unit,
    private val onAsk: (String) -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val bubbleSize = dp(34)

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

    private var webView: WebView? = null
    private var pageReady = false

    private var bubble: BubbleView? = null
    private val bubbleParams = WindowManager.LayoutParams(
        bubbleSize, bubbleSize, overlayType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = 200
    }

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

    // Mọi lối vào công khai đều đi qua đây: lỗi được ghi vào log, không làm sập app
    private fun safe(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            DiagLog.write("Popup", "Lỗi ${e.javaClass.simpleName}: ${e.message}")
        }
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

    private fun screenWpx(): Int = context.resources.displayMetrics.widthPixels
    private fun screenHpx(): Int = context.resources.displayMetrics.heightPixels

    // ---- Vòng đời ----

    fun show(roomId: String) {
        safe { showImpl(roomId) }
    }

    private fun showImpl(roomId: String) {
        lastRoom = roomId
        if (!Settings.canDrawOverlays(context)) {
            DiagLog.write("Popup", "Chưa có quyền hiển thị trên ứng dụng khác")
            return
        }
        active = true
        ensureWebView()
        addBubble()
    }

    fun hide() {
        safe { hideImpl() }
    }

    private fun hideImpl() {
        active = false
        closeCard()
        removeBubble()
    }

    fun reset() {
        safe { resetImpl() }
    }

    private fun resetImpl() {
        hide()
        detachVideo()
        try {
            if (cardAdded) root?.let { wm.removeView(it) }
        } catch (_: Exception) {
        }
        cardAdded = false
        webView?.destroy()
        webView = null
        root = null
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
            settings.useWideViewPort = false
            settings.loadWithOverviewMode = false
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView?, url: String?) {
                    pageReady = true
                    replay()
                }
            }
            addJavascriptInterface(Bridge(), "PopupBridge")
            loadUrl("file:///android_asset/popup/index.html")
        }
        root = android.widget.FrameLayout(context.applicationContext).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(webView, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
    }

    // ---- Bong bóng logo ----

    // Logo: vòng tròn chuyển màu với các thanh sóng âm, số tin chưa đọc ở góc
    private inner class BubbleView(ctx: Context) : View(ctx) {
        var unread = 0
            set(value) {
                field = value
                invalidate()
            }
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DA373C") }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = dp(8).toFloat()
            typeface = Typeface.DEFAULT_BOLD
        }
        private val bars = floatArrayOf(0.30f, 0.62f, 0.42f, 0.72f, 0.34f)

        override fun onDraw(canvas: Canvas) {
            try { drawBubble(canvas) } catch (e: Throwable) { DiagLog.write("Popup", "Vẽ bong bóng lỗi: ${e.message}") }
        }

        private fun drawBubble(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val r = minOf(w, h) / 2f - dp(1)
            bgPaint.shader = LinearGradient(
                0f, 0f, w, h,
                Color.parseColor("#5865F2"), Color.parseColor("#A855F7"), Shader.TileMode.CLAMP
            )
            canvas.drawCircle(w / 2f, h / 2f, r, bgPaint)

            val barW = r * 0.2f
            val gap = r * 0.12f
            val total = bars.size * barW + (bars.size - 1) * gap
            var x = w / 2f - total / 2f
            for (b in bars) {
                val half = r * b
                canvas.drawRoundRect(RectF(x, h / 2f - half, x + barW, h / 2f + half), barW / 2f, barW / 2f, barPaint)
                x += barW + gap
            }

            if (unread > 0) {
                val br = dp(6).toFloat()
                canvas.drawCircle(w - br, br, br, badgePaint)
                canvas.drawText(
                    if (unread > 9) "9+" else unread.toString(),
                    w - br, br + textPaint.textSize / 3f, textPaint
                )
            }
        }
    }

    private fun makeBubble(): BubbleView {
        val v = BubbleView(context)
        var sx = 0
        var sy = 0
        var tx = 0f
        var ty = 0f
        v.setOnTouchListener { _, e ->
            try {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = bubbleParams.x
                        sy = bubbleParams.y
                        tx = e.rawX
                        ty = e.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val maxX = maxOf(0, screenWpx() - bubbleSize)
                        val maxY = maxOf(0, screenHpx() - bubbleSize)
                        bubbleParams.x = (sx + (e.rawX - tx).toInt()).coerceIn(0, maxX)
                        bubbleParams.y = (sy + (e.rawY - ty).toInt()).coerceIn(0, maxY)
                        wm.updateViewLayout(v, bubbleParams)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (abs(e.rawX - tx) < 10 && abs(e.rawY - ty) < 10) openCard() else snapToEdge()
                        true
                    }
                    else -> false
                }
            } catch (t: Throwable) {
                DiagLog.write("Popup", "Kéo bong bóng lỗi: ${t.javaClass.simpleName} ${t.message}")
                true
            }
        }
        return v
    }

    // Bám vào mép trái hoặc phải gần nhất
    private fun snapToEdge() {
        val screenW = screenWpx()
        val screenH = screenHpx()
        bubbleParams.x = if (bubbleParams.x + bubbleSize / 2 < screenW / 2) dp(6) else screenW - bubbleSize - dp(6)
        val minY = dp(40)
        val maxY = maxOf(minY, screenH - bubbleSize - dp(40))
        bubbleParams.y = bubbleParams.y.coerceIn(minY, maxY)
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
        bubble?.unread = unread
    }

    // ---- Popup nhỏ ----

    private var root: android.widget.FrameLayout? = null
    private var lastRect = doubleArrayOf(0.0, 0.0, 0.0, 0.0)

    private fun landscape(): Boolean = screenWpx() > screenHpx()

    // Hình chia sẻ ngang: cửa sổ rộng hơn, hình bên trái, menu bên phải
    private fun cardWidthPx(): Int {
        val wide = landscape() && remoteTrack != null
        return minOf(dp(if (wide) 680 else 330), screenWpx() - dp(16))
    }

    private fun cardParams(h: Int): WindowManager.LayoutParams {
        val hPx = minOf(dp(h), screenHpx() - dp(24))
        val yPx = minOf(dp(60), screenHpx() - hPx - dp(8)).coerceAtLeast(0)
        return WindowManager.LayoutParams(
            cardWidthPx(), hPx, overlayType(),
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
        val view = root ?: return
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
            detachVideo()
            addBubble()
        }
    }

    fun closeCard() {
        safe { closeCardImpl() }
    }

    private fun closeCardImpl() {
        if (!cardOpen) return
        cardOpen = false
        detachVideo()
        root?.let {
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
        val view = root ?: return
        try {
            wm.updateViewLayout(view, cardParams(lastHeightDp))
        } catch (e: Exception) {
            DiagLog.write("Popup", "Cập nhật vị trí lỗi: ${e.message}")
        }
    }

    fun onScreenChanged() {
        safe { onScreenChangedImpl() }
    }

    private fun onScreenChangedImpl() {
        if (bubbleAdded) snapToEdge()
        if (cardOpen && cardAdded) updateCard()
    }

    fun setRemoteVideo(track: VideoTrack?, egl: EglBase.Context?) {
        post {
            remoteTrack = track
            eglCtx = egl
            if (cardOpen) attachVideo()
            updateCard()
        }
    }

    // Vị trí ô hình chia sẻ do giao diện popup báo (đơn vị dp trong cửa sổ)
    fun setVideoRect(x: Double, y: Double, w: Double, h: Double) {
        post {
            lastRect = doubleArrayOf(x, y, w, h)
            placeVideo()
        }
    }

    private fun attachVideo() {
        val track = remoteTrack
        val egl = eglCtx
        val r = root
        if (track == null || egl == null || r == null || !cardOpen) {
            detachVideo()
            return
        }
        if (videoView != null && videoSink === track) return
        detachVideo()
        val v = SurfaceViewRenderer(context)
        v.init(egl, null)
        v.setEnableHardwareScaler(true)
        v.setMirror(false)
        track.addSink(v)
        r.addView(v, 0, android.widget.FrameLayout.LayoutParams(0, 0))  // đặt dưới WebView
        v.visibility = View.GONE
        videoView = v
        videoSink = track
        placeVideo()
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
            root?.removeView(v)
        } catch (_: Exception) {
        }
        try {
            v.release()
        } catch (_: Exception) {
        }
    }

    private fun placeVideo() {
        val v = videoView ?: return
        val x = lastRect[0]
        val y = lastRect[1]
        val w = lastRect[2]
        val h = lastRect[3]
        if (w <= 0 || h <= 0) {
            v.visibility = View.GONE
            return
        }
        val lp = android.widget.FrameLayout.LayoutParams((w * density).toInt(), (h * density).toInt())
        lp.leftMargin = (x * density).toInt()
        lp.topMargin = (y * density).toInt()
        v.layoutParams = lp
        v.visibility = View.VISIBLE
    }

    fun setSharing(on: Boolean) {
        safe { setSharingImpl(on) }
    }

    private fun setSharingImpl(on: Boolean) {
        lastSharing = on
        exec("setSharing($on);")
    }

    // Dòng trạng thái nhỏ trên popup, dùng để báo lỗi thao tác
    fun setStatus(msg: String) {
        safe { setStatusImpl(msg) }
    }

    private fun setStatusImpl(msg: String) {
        exec("setStatus(${JSONObject.quote(msg)});")
    }

    // Gửi câu trả lời Gemini vào khung chat trong popup
    fun aiReply(text: String) {
        exec("onAiReply(${JSONObject.quote(text)});")
    }

    fun setRecording(on: Boolean, msg: String) {
        exec("setRecording($on, ${JSONObject.quote(msg)});")
    }

    fun setMic(on: Boolean) {
        safe { setMicImpl(on) }
    }

    private fun setMicImpl(on: Boolean) {
        lastMic = on
        exec("setMicState($on);")
    }

    fun setParticipants(json: String) {
        safe { setParticipantsImpl(json) }
    }

    private fun setParticipantsImpl(json: String) {
        lastParticipants = json
        exec("setParticipants(${JSONObject.quote(json)});")
    }

    fun setVoice(json: String) {
        safe { setVoiceImpl(json) }
    }

    private fun setVoiceImpl(json: String) {
        exec("setVoiceLevels(${JSONObject.quote(json)});")
    }

    fun addChat(name: String, text: String, self: Boolean) {
        safe { addChatImpl(name, text, self) }
    }

    private fun addChatImpl(name: String, text: String, self: Boolean) {
        val json = JSONObject().put("name", name).put("text", text).put("self", self).toString()
        chatLog.add(json)
        if (chatLog.size > 100) chatLog.removeAt(0)
        exec("addChatMessage(${JSONObject.quote(json)});")
        if (!self && !cardOpen) {
            unread++
            refreshBubble()
        }
    }

    // Dịch vụ gọi popup từ luồng tín hiệu Supabase: luôn chuyển về luồng chính trước khi đụng WebView
    private fun exec(js: String) {
        main.post {
            if (pageReady) webView?.evaluateJavascript(js, null)
        }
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
                lastHeightDp = h.coerceIn(200, (screenHpx() / density).toInt() - 100)
                updateCard()
            }
        }

        @JavascriptInterface
        fun setVideoRect(x: Double, y: Double, w: Double, h: Double) {
            this@CallPopupManager.setVideoRect(x, y, w, h)
        }

        @JavascriptInterface
        fun close() {
            post { closeCard() }
        }

        @JavascriptInterface
        fun askAi(json: String) {
            post { onAsk(json) }
        }

        @JavascriptInterface
        fun toggleRecord() {
            post { onRecord() }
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
