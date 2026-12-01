package com.lunaa.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.lunaa.app.DiagLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Quay màn hình ra file MP4 bằng MediaProjection. Chạy trong dịch vụ tiền cảnh để giảm khả năng bị dừng.
class RecordingService : Service() {
    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var file: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_STOP -> stop()
        }
        return START_NOT_STICKY
    }

    private fun start(i: Intent) {
        if (isRecording) return
        val code = i.getIntExtra("CODE", 0)
        val data: Intent = i.getParcelableExtra("DATA") ?: return
        startForegroundCompat()
        try {
            val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            projection = mp
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stop()
                }
            }, null)

            val dm = resources.displayMetrics
            var h = minOf(dm.heightPixels, 1280)
            h -= h % 2
            var w = (dm.widthPixels.toLong() * h / dm.heightPixels).toInt()
            w -= w % 2

            // Ghi tạm trong bộ nhớ riêng của app, khi dừng sẽ chép vào thư viện
            val dir = cacheDir
            dir.mkdirs()
            val f = File(dir, "Lunaa_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4")
            file = f

            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(w, h)
            rec.setVideoFrameRate(30)
            rec.setVideoEncodingBitRate(6_000_000)
            rec.setOutputFile(f.absolutePath)
            rec.prepare()
            recorder = rec

            display = mp.createVirtualDisplay(
                "LunaaRecord", w, h, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                rec.surface, null, null
            )
            rec.start()
            isRecording = true
            DiagLog.write("Quay", "bắt đầu quay ${w}x$h -> ${f.name}")
            report(true, "Đang quay màn hình")
        } catch (e: Throwable) {
            DiagLog.write("Quay", "không quay được: ${e.javaClass.simpleName} ${e.message}")
            cleanup()
            isRecording = false
            report(false, "Không quay được màn hình")
            stopSelf()
        }
    }

    private fun stop() {
        val was = isRecording
        isRecording = false
        try {
            recorder?.stop()
        } catch (e: Throwable) {
            DiagLog.write("Quay", "dừng lỗi (video quá ngắn?): ${e.message}")
        }
        cleanup()
        val src = file
        val handler = Handler(Looper.getMainLooper())
        // Chép vào thư viện ở luồng nền, rồi mới dừng dịch vụ
        Thread {
            val msg = try {
                if (src == null || !src.exists()) "Không có video để lưu"
                else if (publishToGallery(src) != null) "Đã lưu vào Video: ${src.name}"
                else "Không lưu được video"
            } catch (e: Throwable) {
                "Không lưu được video: ${e.message}"
            }
            DiagLog.write("Quay", msg)
            handler.post {
                if (was) report(false, msg)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.start()
    }

    // Chép file tạm vào Movies/Lunaa để hiện trong mục Video của hệ thống
    private fun publishToGallery(src: File): android.net.Uri? {
        val resolver = contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, src.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Lunaa")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)?.use { out ->
            src.inputStream().use { it.copyTo(out) }
        } ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        }
        src.delete()
        return uri
    }

    private fun cleanup() {
        try { display?.release() } catch (_: Throwable) {}
        try { recorder?.release() } catch (_: Throwable) {}
        try { projection?.stop() } catch (_: Throwable) {}
        display = null
        recorder = null
        projection = null
    }

    private fun report(on: Boolean, msg: String) {
        listener?.invoke(on, msg)
    }

    private fun startForegroundCompat() {
        val channelId = "lunaa_record"
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mgr?.createNotificationChannel(
                NotificationChannel(channelId, "Quay màn hình", NotificationManager.IMPORTANCE_LOW).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Lunaa đang quay màn hình")
            .setContentText("Bấm Dừng để kết thúc")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setSilent(true)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Dừng", stopIntent)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFY_ID, n)
        }
    }

    override fun onDestroy() {
        if (isRecording) stop()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "ACTION_RECORD_START"
        const val ACTION_STOP = "ACTION_RECORD_STOP"
        private const val NOTIFY_ID = 5001

        @Volatile
        var isRecording = false

        // Popup gán hàm này để đổi nút Quay và báo trạng thái
        @Volatile
        var listener: ((Boolean, String) -> Unit)? = null
    }
}
