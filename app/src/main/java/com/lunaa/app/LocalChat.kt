package com.lunaa.app

import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.lunaa.app.signaling.SupabaseSignaling
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

// Chat chung "Local": tin lưu trên Supabase (bảng local_messages) và phát realtime qua kênh Supabase.
// Nhãn tin là tên thiết bị gửi (Build.MODEL).
object LocalChat : SupabaseSignaling.SignalingListener {
    private const val ROOM = "lunaa-local"
    private const val SUPABASE_URL = "https://aakjtgtfrlsqhghjvdmt.supabase.co"
    private const val SUPABASE_KEY = "sb_publishable_bfpDknie-GSHmTEIGT2LoA_AuoCu2oJ"
    private const val TABLE = "$SUPABASE_URL/rest/v1/local_messages"
    private const val CHANNEL = "lunaa_local"
    private const val NOTIFY_ID = 4010
    private const val LIMIT = 200

    @Volatile
    var listener: ((String) -> Unit)? = null

    // Gọi khi lịch sử vừa tải xong, để giao diện vẽ lại
    @Volatile
    var onHistory: (() -> Unit)? = null

    @Volatile
    var foreground = false

    private val history = ArrayList<String>()
    private var sig: SupabaseSignaling? = null
    private var appCtx: Context? = null
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val myName: String get() = Build.MODEL.take(20)

    fun start(ctx: Context) {
        if (sig != null) return
        appCtx = ctx.applicationContext
        sig = SupabaseSignaling(SUPABASE_URL, SUPABASE_KEY, ROOM, this).also { it.connect() }
        fetchHistory()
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
        saveRemote(myName, clean)
        emit(myName, clean, true, label(Date()))
    }

    fun snapshot(): List<String> = synchronized(history) { history.toList() }

    private fun emit(name: String, text: String, self: Boolean, time: String, hist: Boolean = false) {
        val json = JSONObject()
            .put("name", name).put("text", text).put("self", self)
            .put("time", time).put("room", name).put("hist", hist).toString()
        synchronized(history) {
            history.add(json)
            if (history.size > 300) history.removeAt(0)
        }
        listener?.invoke(json)
    }

    // Tải lịch sử từ Supabase, mới nhất xếp sau cùng
    private fun fetchHistory() {
        Thread {
            try {
                val req = Request.Builder()
                    .url("$TABLE?select=device,text,created_at&order=created_at.desc&limit=$LIMIT")
                    .header("apikey", SUPABASE_KEY)
                    .header("Authorization", "Bearer $SUPABASE_KEY")
                    .build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) {
                        DiagLog.write("Local", "tải lịch sử lỗi HTTP ${r.code}")
                        return@Thread
                    }
                    val arr = JSONArray(r.body?.string() ?: "[]")
                    val items = (arr.length() - 1 downTo 0).map { i ->
                        val o = arr.getJSONObject(i)
                        val device = o.optString("device")
                        val d = parseUtc(o.optString("created_at")) ?: Date()
                        JSONObject()
                            .put("name", device).put("text", o.optString("text"))
                            .put("self", device == myName).put("time", label(d))
                            .put("room", device).put("hist", true).toString()
                    }
                    synchronized(history) {
                        history.clear()
                        history.addAll(items)
                    }
                }
                onHistory?.invoke()
            } catch (e: Exception) {
                DiagLog.write("Local", "tải lịch sử lỗi: ${e.message}")
            }
        }.start()
    }

    // Lưu tin lên Supabase
    private fun saveRemote(name: String, text: String) {
        Thread {
            try {
                val body = JSONObject().put("device", name).put("text", text)
                    .toString().toRequestBody("application/json".toMediaType())
                val req = Request.Builder()
                    .url(TABLE)
                    .post(body)
                    .header("apikey", SUPABASE_KEY)
                    .header("Authorization", "Bearer $SUPABASE_KEY")
                    .header("Prefer", "return=minimal")
                    .build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) DiagLog.write("Local", "lưu tin lỗi HTTP ${r.code}")
                }
            } catch (e: Exception) {
                DiagLog.write("Local", "lưu tin lỗi: ${e.message}")
            }
        }.start()
    }

    private fun parseUtc(s: String): Date? = try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.parse(s.take(19))
    } catch (e: Exception) {
        null
    }

    // Cùng ngày: chỉ giờ. Khác ngày: ngày/tháng và giờ.
    private fun label(d: Date): String {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US)
        return if (day.format(d) == day.format(Date()))
            SimpleDateFormat("HH:mm", Locale.US).format(d)
        else
            SimpleDateFormat("dd/MM HH:mm", Locale.US).format(d)
    }

    // Thông báo vào phòng nhanh và tin nhắn khi app đang chạy nền
    fun announceJoin(room: String) {
        if (room != RecoveryState.QUICK_ROOM) return
        sig?.send("join", JSONObject().put("name", myName).put("room", room))
    }

    override fun onMessage(type: String, payload: JSONObject) {
        if (payload.optString("from") == sig?.selfId) return
        val name = payload.optString("name", "Thành viên")
        when (type) {
            "chat" -> {
                val text = payload.optString("text")
                emit(name, text, false, label(Date()))
                if (!foreground) notifyChat(name, text)
            }
            "join" -> {
                if (payload.optString("room") == RecoveryState.QUICK_ROOM) notifyJoin(name)
            }
        }
    }

    private fun channel(mgr: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mgr.createNotificationChannel(NotificationChannel(CHANNEL, "Chat và phòng thoại", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    // Chạm thông báo: mở app và vào tab Chat
    private fun openChatIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java)
            .putExtra("OPEN_TAB", "chat")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun notifyChat(name: String, text: String) {
        val ctx = appCtx ?: return
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        channel(mgr)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setContentTitle(name)
            .setContentText(text)
            .setSubText("Nhấn vào để xem thêm")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setAutoCancel(true)
            .setContentIntent(openChatIntent(ctx))
            .build()
        mgr.notify(NOTIFY_ID, n)
    }

    private fun notifyJoin(name: String) {
        val ctx = appCtx ?: return
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        channel(mgr)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setContentTitle("Lunaa")
            .setContentText("Bạn bè $name đã vào phòng thoại.")
            .setSmallIcon(android.R.drawable.stat_notify_call_mute)
            .setAutoCancel(true)
            .setContentIntent(openChatIntent(ctx))
            .build()
        mgr.notify(NOTIFY_ID + 1, n)
    }

    override fun onConnected() {
        DiagLog.write("Local", "đã vào kênh $ROOM")
    }

    override fun onDisconnected() {
        DiagLog.write("Local", "mất kết nối kênh $ROOM")
    }
}
