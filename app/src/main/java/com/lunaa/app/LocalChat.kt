package com.lunaa.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.lunaa.app.signaling.SupabaseSignaling
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Chat chung "Local": kênh Supabase cố định, không cần vào phòng gọi
object LocalChat : SupabaseSignaling.SignalingListener {
    private const val ROOM = "lunaa-local"
    private const val SUPABASE_URL = "https://aakjtgtfrlsqhghjvdmt.supabase.co"
    private const val SUPABASE_KEY = "sb_publishable_bfpDknie-GSHmTEIGT2LoA_AuoCu2oJ"
    private const val CHANNEL = "lunaa_local"
    private const val NOTIFY_ID = 4010

    @Volatile
    var listener: ((String) -> Unit)? = null

    @Volatile
    var foreground = false

    private val history = ArrayList<String>()
    private var sig: SupabaseSignaling? = null
    private var appCtx: Context? = null
    private val myName: String get() = Build.MODEL.take(14)

    fun start(ctx: Context) {
        if (sig != null) return
        appCtx = ctx.applicationContext
        sig = SupabaseSignaling(SUPABASE_URL, SUPABASE_KEY, ROOM, this).also { it.connect() }
        DiagLog.write("Local", "Kết nối kênh Local")
    }

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val s = sig
        if (s == null) {
            DiagLog.write("Local", "chưa có kết nối kênh, tin chỉ hiện trên máy này")
        } else {
            s.send("chat", JSONObject().put("name", myName).put("text", clean))
        }
        emit(myName, clean, true)
    }

    fun snapshot(): List<String> = synchronized(history) { history.toList() }

    private fun emit(name: String, text: String, self: Boolean) {
        val time = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val json = JSONObject()
            .put("name", name).put("text", text).put("self", self)
            .put("time", time).put("room", "Local").toString()
        synchronized(history) {
            history.add(json)
            if (history.size > 300) history.removeAt(0)
        }
        listener?.invoke(json)
    }

    override fun onMessage(type: String, payload: JSONObject) {
        if (type != "chat") return
        if (payload.optString("from") == sig?.selfId) return
        val name = payload.optString("name", "Thành viên")
        val text = payload.optString("text")
        emit(name, text, false)
        if (!foreground) notify(name, text)
    }

    private fun notify(name: String, text: String) {
        val ctx = appCtx ?: return
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mgr.createNotificationChannel(NotificationChannel(CHANNEL, "Chat Local", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setContentTitle(name)
            .setContentText(text)
            .setSubText("#Local")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setAutoCancel(true)
            .build()
        mgr.notify(NOTIFY_ID, n)
    }

    override fun onConnected() {
        DiagLog.write("Local", "đã vào kênh $ROOM")
    }

    override fun onDisconnected() {
        DiagLog.write("Local", "mất kết nối kênh $ROOM")
    }
}
