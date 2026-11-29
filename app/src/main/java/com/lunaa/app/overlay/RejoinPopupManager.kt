package com.lunaa.app.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.lunaa.app.DiagLog
import com.lunaa.app.MainActivity
import com.lunaa.app.RecoveryState

class RejoinPopupManager(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private var view: View? = null

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun rounded(color: String) = GradientDrawable().apply {
        cornerRadius = dp(10).toFloat()
        setColor(Color.parseColor(color))
    }

    fun show(room: String, preset: String) {
        if (view != null) return
        if (!Settings.canDrawOverlays(context)) {
            DiagLog.write("Rejoin", "Chưa có quyền hiển thị trên ứng dụng khác")
            return
        }
        try {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.parseColor("#2B2D31"))
                }
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            box.addView(TextView(context).apply {
                text = "Cuộc gọi bị gián đoạn"
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            box.addView(TextView(context).apply {
                text = "Nhập mã phòng để tham gia lại"
                setTextColor(Color.LTGRAY)
                textSize = 12f
                setPadding(0, dp(2), 0, dp(10))
            })

            val input = EditText(context).apply {
                setText(room)
                hint = "Mã phòng"
                setTextColor(Color.WHITE)
                setHintTextColor(Color.LTGRAY)
                setSingleLine(true)
                background = rounded("#1E1F22")
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            box.addView(input)

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(12), 0, 0)
            }
            row.addView(
                Button(context).apply {
                    text = "Từ chối"
                    setTextColor(Color.WHITE)
                    background = rounded("#DA373C")
                    setOnClickListener {
                        RecoveryState.clear(context)
                        com.lunaa.app.utils.ShizukuShell.setWatch(context.applicationContext, false)
                        remove()
                    }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
            )
            row.addView(
                Button(context).apply {
                    text = "Tham gia"
                    setTextColor(Color.WHITE)
                    background = rounded("#5865F2")
                    setOnClickListener {
                        val r = input.text.toString().trim()
                        if (r.isEmpty()) return@setOnClickListener
                        context.startActivity(
                            Intent(context, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                .putExtra("JOIN_ROOM", r)
                                .putExtra("JOIN_PRESET", preset)
                        )
                        remove()
                    }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) }
            )
            box.addView(row)

            // Tham gia nhanh vào phòng mặc định
            box.addView(
                Button(context).apply {
                    text = "Tham gia nhanh: ${RecoveryState.QUICK_ROOM}"
                    setTextColor(Color.WHITE)
                    background = rounded("#16A34A")
                    setOnClickListener {
                        context.startActivity(
                            Intent(context, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                .putExtra("JOIN_ROOM", RecoveryState.QUICK_ROOM)
                                .putExtra("JOIN_PRESET", preset)
                        )
                        remove()
                    }
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            )

            val params = WindowManager.LayoutParams(
                dp(300), WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
                0, PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(80)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
            wm.addView(box, params)
            view = box
        } catch (e: Throwable) {
            DiagLog.write("Rejoin", "Hiện popup lỗi: ${e.message}")
            remove()
        }
    }

    fun remove() {
        view?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
                DiagLog.write("Rejoin", "Gỡ popup lỗi: ${e.message}")
            }
        }
        view = null
    }
}
