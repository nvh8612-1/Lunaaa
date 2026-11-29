package com.lunaa.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock

object RecoveryState {
    private const val PREFS = "lunaa_state"
    private const val REQ_REJOIN = 77

    data class State(val inCall: Boolean, val room: String, val preset: String)

    fun markInCall(context: Context, room: String, preset: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("inCall", true)
            .putString("room", room)
            .putString("preset", preset)
            .commit()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("inCall", false)
            .commit()
    }

    fun read(context: Context): State {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return State(
            inCall = p.getBoolean("inCall", false),
            room = p.getString("room", "") ?: "",
            preset = p.getString("preset", "780p") ?: "780p"
        )
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQ_REJOIN,
        Intent(context, RejoinReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    // Hẹn popup khôi phục sau delayMs. Nếu dịch vụ cuộc gọi vẫn chạy khi hẹn đến, popup sẽ không hiện.
    fun scheduleRejoin(context: Context, delayMs: Long = 2000L) {
        if (!read(context).inCall) return
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, pendingIntent(context))
    }

    fun cancelRejoin(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pendingIntent(context))
    }
}
