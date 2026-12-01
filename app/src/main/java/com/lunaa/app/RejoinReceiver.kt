package com.lunaa.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lunaa.app.overlay.RejoinPopupManager
import com.lunaa.app.service.LunaaCallService

// Được hẹn sau khi app crash: hiện popup nhập mã phòng để tham gia lại
class RejoinReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val st = RecoveryState.read(context)
        if (!st.inCall) {
            com.lunaa.app.utils.ShizukuShell.setWatch(context.applicationContext, false)
            return
        }
        // Dịch vụ cuộc gọi vẫn đang chạy thì không cần khôi phục
        if (LunaaCallService.isRunning) {
            RecoveryState.startWatchdog(context)
            return
        }
        DiagLog.write("Rejoin", "Hiện popup khôi phục phòng ${st.room}")
        RejoinPopupManager(context).show(st.room, st.preset)
    }
}
