package com.lunaa.app.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.lunaa.app.DiagLog
import com.lunaa.app.RecoveryState
import com.lunaa.app.service.LunaaCallService
import com.lunaa.app.utils.ShizukuShell
import kotlin.math.abs

// Sau khi app bị dừng: hiện một bong bóng nhỏ có dấu "!".
// Bấm bong bóng mới mở khung nhỏ để tham gia lại. Tham gia không mở app, chỉ hiện bong bóng cuộc gọi.
class RejoinPopupManager(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    companion object {
        // Dùng chung: mỗi lần RejoinReceiver chạy đều tạo một đối tượng mới, nên trạng thái phải nằm ở đây
        private var bubble: View? = null
        private var card: View? = null
    }
    private var room = ""
    private var preset = "780p"

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun rounded(color: String, radius: Int = 12) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(Color.parseColor(color))
    }

    fun show(room: String, preset: String) {
        if (bubble?.isAttachedToWindow == true) return
        bubble = null
        if (!Settings.canDrawOverlays(context)) {
            DiagLog.write("Rejoin", "Chưa có quyền hiển thị trên ứng dụng khác")
            return
        }
        this.room = room
        this.preset = preset
        try {
            val v = TextView(context).apply {
                text = "!"
                setTextColor(Color.WHITE)
                textSize = 17f
                gravity = Gravity.CENTER
                setTypeface(null, android.graphics.Typeface.BOLD)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#F97316"))
                }
            }
            val p = WindowManager.LayoutParams(
                dp(38), dp(38), overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = dp(6)
                y = dp(220)
            }
            var sx = 0
            var sy = 0
            var tx = 0f
            var ty = 0f
            v.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = p.x; sy = p.y; tx = e.rawX; ty = e.rawY; true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = sx - (e.rawX - tx).toInt()
                        p.y = sy + (e.rawY - ty).toInt()
                        wm.updateViewLayout(v, p)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (abs(e.rawX - tx) < 10 && abs(e.rawY - ty) < 10) toggleCard()
                        true
                    }
                    else -> false
                }
            }
            wm.addView(v, p)
            bubble = v
        } catch (e: Throwable) {
            DiagLog.write("Rejoin", "Hiện bong bóng lỗi: ${e.message}")
            removeAll()
        }
    }

    private fun toggleCard() {
        if (card != null) hideCard() else showCard()
    }

    // Khung nhỏ: tên phòng, Tham gia, Tham gia nhanh, Từ chối
    private fun showCard() {
        try {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded("#1F2330", 16)
                setPadding(dp(12), dp(10), dp(12), dp(12))
            }
            box.addView(TextView(context).apply {
                text = "Cuộc gọi bị gián đoạn"
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            val input = EditText(context).apply {
                setText(room)
                hint = "Mã phòng"
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#6B7280"))
                textSize = 13f
                setSingleLine(true)
                background = rounded("#14161E", 10)
                setPadding(dp(10), dp(6), dp(10), dp(6))
            }
            box.addView(input, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })

            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Button(context).apply {
                text = "Từ chối"
                isAllCaps = false
                textSize = 12f
                setTextColor(Color.WHITE)
                background = rounded("#DC2626", 10)
                setOnClickListener { decline() }
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(4) })
            row.addView(Button(context).apply {
                text = "Tham gia"
                isAllCaps = false
                textSize = 12f
                setTextColor(Color.WHITE)
                background = rounded("#5865F2", 10)
                setOnClickListener {
                    val r = input.text.toString().trim()
                    if (r.isEmpty()) return@setOnClickListener
                    join(r)
                }
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { leftMargin = dp(4) })
            box.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })

            box.addView(Button(context).apply {
                text = "Tham gia nhanh: ${RecoveryState.QUICK_ROOM}"
                isAllCaps = false
                textSize = 11f
                setTextColor(Color.WHITE)
                background = rounded("#16A34A", 10)
                setOnClickListener { join(RecoveryState.QUICK_ROOM) }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36)
            ).apply { topMargin = dp(6) })

            val p = WindowManager.LayoutParams(
                dp(250), WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = dp(50)
                y = dp(200)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            }
            wm.addView(box, p)
            card = box
        } catch (e: Throwable) {
            DiagLog.write("Rejoin", "Mở khung lỗi: ${e.message}")
        }
    }

    private fun hideCard() {
        card?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        card = null
    }

    // Vào phòng ở nền: không mở app, chỉ hiện bong bóng cuộc gọi
    private fun join(roomId: String) {
        val intent = Intent(context, LunaaCallService::class.java).apply {
            action = LunaaCallService.ACTION_START_CALL
            putExtra("ROOM_ID", roomId)
            putExtra("PRESET", preset)
            putExtra("FROM_OVERLAY", true)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            DiagLog.write("Rejoin", "Tham gia phòng $roomId ở nền")
        } catch (e: Exception) {
            DiagLog.write("Rejoin", "Không vào được phòng: ${e.message}")
        }
        dismissAll()
    }

    private fun decline() {
        RecoveryState.clear(context)
        ShizukuShell.setWatch(context.applicationContext, false)
        dismissAll()
    }

    // Đóng hẳn: gỡ bong bóng và dừng dịch vụ giữ bong bóng
    fun dismissAll() {
        removeAll()
        context.stopService(Intent(context, com.lunaa.app.service.RejoinService::class.java))
    }

    private fun removeAll() {
        hideCard()
        bubble?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        bubble = null
    }
}
