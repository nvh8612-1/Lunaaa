package com.lunaa.app

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import com.lunaa.app.service.LunaaCallService
import com.lunaa.app.service.RecordingService

// Mở hộp xin quyền ghi màn hình từ popup. PURPOSE = "record" thì quay, ngược lại thì chia sẻ.
class ScreenShareActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SCREEN)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCREEN && resultCode == RESULT_OK && data != null) {
            if (intent?.getStringExtra("PURPOSE") == "record") {
                startForegroundService(Intent(this, RecordingService::class.java).apply {
                    action = RecordingService.ACTION_START
                    putExtra("CODE", resultCode)
                    putExtra("DATA", data)
                })
            } else {
                startService(Intent(this, LunaaCallService::class.java).apply {
                    action = LunaaCallService.ACTION_START_SCREEN_SHARE
                    putExtra("RESULT_DATA", data)
                })
            }
        }
        finish()
    }

    companion object {
        private const val REQ_SCREEN = 201
    }
}
