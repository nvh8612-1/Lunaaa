package com.lunaa.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.lunaa.app.DiagLog
import org.webrtc.EglBase
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import kotlin.math.abs

// Bong bóng "S" và cửa sổ nhỏ xem màn hình đang chia sẻ của chính mình (để debug).
class OwnSharePreview(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private var egl: EglBase.Context? = null
    private var track: VideoTrack? = null
    private var sink: VideoTrack? = null
    private var renderer: SurfaceViewRenderer? = null
    private var bubble: TextView? = null
    private var bubbleAdded = false
    private var panel: FrameLayout? = null
    private var panelAdded = false

    private val bubbleParams = WindowManager.LayoutParams(
        dp(44), dp(44), overlayType(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(6)
        y = dp(260)
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

    fun show(eglCtx: EglBase.Context, t: VideoTrack) {
        egl = eglCtx
        track = t
        if (!Settings.canDrawOverlays(context)) {
            DiagLog.write("Preview", "Chưa có quyền hiển thị trên ứng dụng khác")
            return
        }
        addBubble()
    }

    fun hideAll() {
        closePanel()
        removeBubble()
        track = null
        egl = null
    }

    private fun addBubble() {
        if (bubbleAdded) return
        val tv = TextView(context).apply {
            text = "S"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 14f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#6D7BFF"))
            }
        }
        var sx = 0
        var sy = 0
        var tx = 0f
        var ty = 0f
        tv.setOnTouchListener { _, e ->
            try {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = bubbleParams.x; sy = bubbleParams.y; tx = e.rawX; ty = e.rawY; true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        bubbleParams.x = sx + (e.rawX - tx).toInt()
                        bubbleParams.y = sy + (e.rawY - ty).toInt()
                        wm.updateViewLayout(tv, bubbleParams)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (abs(e.rawX - tx) < 10 && abs(e.rawY - ty) < 10) togglePanel()
                        true
                    }
                    else -> false
                }
            } catch (t: Throwable) {
                DiagLog.write("Preview", "Kéo bong bóng lỗi: ${t.message}")
                true
            }
        }
        try {
            wm.addView(tv, bubbleParams)
            bubble = tv
            bubbleAdded = true
        } catch (e: Exception) {
            DiagLog.write("Preview", "Hiện bong bóng lỗi: ${e.message}")
        }
    }

    private fun removeBubble() {
        if (!bubbleAdded) return
        try { wm.removeView(bubble) } catch (_: Exception) {}
        bubbleAdded = false
    }

    private fun togglePanel() {
        if (panelAdded) closePanel() else openPanel()
    }

    private fun openPanel() {
        val eglCtx = egl ?: return
        val t = track ?: return
        try {
            val r = SurfaceViewRenderer(context)
            r.init(eglCtx, null)
            r.setEnableHardwareScaler(true)
            r.setMirror(false)
            t.addSink(r)
            renderer = r
            sink = t

            val box = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
            box.addView(r, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            box.addView(TextView(context).apply {
                text = "×"
                setTextColor(Color.WHITE)
                textSize = 16f
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#99000000")) }
                setOnClickListener { closePanel() }
            }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.END or Gravity.TOP).apply { topMargin = dp(4); rightMargin = dp(4) })

            val p = WindowManager.LayoutParams(
                dp(240), dp(135), overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(56)
                y = dp(260)
            }
            wm.addView(box, p)
            panel = box
            panelAdded = true
        } catch (e: Throwable) {
            DiagLog.write("Preview", "Mở cửa sổ xem lỗi: ${e.javaClass.simpleName} ${e.message}")
            closePanel()
        }
    }

    private fun closePanel() {
        if (panelAdded) {
            try { wm.removeView(panel) } catch (_: Exception) {}
        }
        panelAdded = false
        panel = null
        renderer?.let { r ->
            try { sink?.removeSink(r) } catch (_: Exception) {}
            try { r.release() } catch (_: Exception) {}
        }
        renderer = null
        sink = null
    }
}
