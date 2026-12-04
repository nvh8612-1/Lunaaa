package com.lunaa.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// Gọi Supabase Edge Function gemini-chat. Khóa Gemini nằm trên server, không có trong app.
object AiClient {
    private const val URL = "https://aakjtgtfrlsqhghjvdmt.supabase.co/functions/v1/gemini-chat"
    private const val KEY = "sb_publishable_bfpDknie-GSHmTEIGT2LoA_AuoCu2oJ"

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    // messagesJson: {"messages":[{"role":"user|model","text":"..."}]}. done nhận câu trả lời (luồng nền).
    fun ask(messagesJson: String, done: (String) -> Unit) {
        Thread {
            val reply = try {
                val req = Request.Builder()
                    .url(URL)
                    .header("apikey", KEY)
                    .header("Authorization", "Bearer $KEY")
                    .post(messagesJson.toRequestBody("application/json".toMediaType()))
                    .build()
                http.newCall(req).execute().use { r ->
                    val body = r.body?.string() ?: ""
                    if (r.isSuccessful) JSONObject(body).optString("text", "(trống)")
                    else JSONObject(body).optString("error", "Lỗi ${r.code}")
                }
            } catch (e: Exception) {
                "Không kết nối được AI: ${e.message}"
            }
            done(reply)
        }.start()
    }
}
