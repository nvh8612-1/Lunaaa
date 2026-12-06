package com.lunaa.app.service

import android.Manifest
import android.content.pm.PackageManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import com.lunaa.app.AiClient
import com.lunaa.app.overlay.CallPopupManager
import com.lunaa.app.ScreenShareActivity
import com.lunaa.app.overlay.FloatingPopupManager
import com.lunaa.app.signaling.SupabaseSignaling
import com.lunaa.app.webrtc.RtcEngine
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack

class LunaaCallService : Service(), SupabaseSignaling.SignalingListener, RtcEngine.RtcListener {

    // MainActivity gán listener này để đẩy dữ liệu lên giao diện
    interface UiListener {
        fun onParticipants(json: String)
        fun onChat(json: String)
        fun onSpeaker(on: Boolean)
        fun onScreenShare(on: Boolean)
        fun onRemoteVideo(track: VideoTrack?)
        fun onAudioLevels(json: String)
        fun onCallEnded()
        fun onSilence(on: Boolean)
        fun onMicState(on: Boolean)
    }

    private var popupManager: FloatingPopupManager? = null
    private var callPopup: CallPopupManager? = null
    private var ownPreview: com.lunaa.app.overlay.OwnSharePreview? = null
    private var signaling: SupabaseSignaling? = null
    private var rtcEngine: RtcEngine? = null
    private var audioManager: AudioManager? = null

    private var currentRoomId = ""
    private var currentPreset = "780p"
    private var myName = "Bạn"
    private var userLeft = false
    private var callSeconds = 0
    private var localSharing = false
    private var micLogTick = 0
    private var meterWait = 0
    private var lastSoundAt = 0L
    private var micOn = true
    private var silenceAlerted = false
    private var meterRetries = 0

    // peerId -> tên hiển thị, và danh sách người đang chia sẻ màn hình
    private val peers = LinkedHashMap<String, String>()
    private val lastSeen = HashMap<String, Long>()

    // Báo còn sống mỗi 5 giây; ai im lặng quá 15 giây thì coi như đã mất (ví dụ app bị tắt đột ngột)
    private val pingRunnable = object : Runnable {
        override fun run() {
            signaling?.send("presence", JSONObject().put("action", "ping").put("name", myName))
            val now = SystemClock.elapsedRealtime()
            val stale = peers.keys.filter { now - (lastSeen[it] ?: now) > STALE_MS }
            stale.forEach { id ->
                com.lunaa.app.DiagLog.write("Presence", "Mất liên lạc với $id, gỡ khỏi phòng")
                peers.remove(id)
                sharingPeers.remove(id)
                lastSeen.remove(id)
                rtcEngine?.removePeer(id)
            }
            if (stale.isNotEmpty()) {
                emitParticipants()
                if (sharingPeers.isEmpty()) pushRemoteVideo(null)
            }
            handler.postDelayed(this, PING_MS)
        }
    }
    private val sharingPeers = HashSet<String>()

    private val handler = Handler(Looper.getMainLooper())

    // Gửi mức âm thanh lên giao diện 4 lần mỗi giây để hiện viền xanh theo người đang nói
    private val levelRunnable = object : Runnable {
        override fun run() {
            // Nếu WebRTC chưa thu được mẫu nào sau ~5 giây, thiết lập lại bộ đo (tối đa 3 lần)
            rtcEngine?.let { engine ->
                if (engine.sampleCount == 0L && ++meterWait >= 20 && meterRetries < 3) {
                    meterWait = 0
                    meterRetries++
                    com.lunaa.app.DiagLog.write(MIC_TAG, "Chưa có mẫu âm thanh, thiết lập lại bộ đo lần $meterRetries")
                    engine.resetSelfMeter()
                }
            }
            rtcEngine?.collectLevels { levels ->
                val obj = JSONObject()
                levels.forEach { (k, v) -> obj.put(k, v) }
                // Log mỗi 2 giây để kiểm tra mic: lọc logcat bằng từ khóa MicDebug
                if (++micLogTick % 8 == 0) {
                    val perm = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    com.lunaa.app.DiagLog.write(MIC_TAG, "self=${levels["self"]} peers=${levels.size - 1} micPerm=$perm samples=${rtcEngine?.sampleCount}")
                }
                callPopup?.setVoice(obj.toString())
                checkSilence(levels.values.maxOrNull() ?: 0.0)
                uiListener?.onAudioLevels(obj.toString())
            }
            // Khi app ở nền thì giảm tần suất cập nhật để tiết kiệm CPU
            handler.postDelayed(this, if (uiVisible) 250L else 1000L)
        }
    }
    private val timerRunnable = object : Runnable {
        override fun run() {
            callSeconds++
            val minutes = callSeconds / 60
            val seconds = callSeconds % 60
            updateNotification("RoomID: $currentRoomId", String.format("Time: %d:%02d", minutes, seconds))
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        popupManager = FloatingPopupManager(this)
        ownPreview = com.lunaa.app.overlay.OwnSharePreview(this)
        callPopup = CallPopupManager(
            this,
            onDecline = { endCallFromPopup() },
            onShare = { toggleShareFromPopup() },
            onSend = { text -> sendChat(text) },
            onMic = { setMicState(!micOn) },
            onRecord = { toggleRecordFromPopup() },
            onAsk = { json -> AiClient.ask(json) { reply -> callPopup?.aiReply(reply) } }
        )
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val notification = createNotification("Lunaa Call", "Đang khởi tạo...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        callSeconds = 0
        handler.postDelayed(timerRunnable, 1000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Dịch vụ được hệ thống khởi động lại sau khi bị dừng: không có cuộc gọi để tiếp tục, tắt luôn
        val i: Intent = intent ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        i.getStringExtra("ROOM_ID")?.let { currentRoomId = it }
        i.getStringExtra("PRESET")?.let { currentPreset = it }

        when (i.action) {
            ACTION_START_CALL -> {
                userLeft = false
                startCall()
                // Vào từ popup khôi phục: không mở app, chỉ hiện bong bóng cuộc gọi
                if (i.getBooleanExtra("FROM_OVERLAY", false)) callPopup?.show(currentRoomId)
            }
            ACTION_STOP_CALL -> {
                userLeft = true
                uiListener?.onCallEnded()
                stopSelf()
            }
            ACTION_SET_MIC -> setMicState(i.getBooleanExtra("MIC_ON", true))
            ACTION_SET_SPEAKER -> setSpeaker(i.getBooleanExtra("SPEAKER_ON", true))
            ACTION_SEND_CHAT -> sendChat(i.getStringExtra("TEXT") ?: "")
            ACTION_START_SCREEN_SHARE -> startScreenShare(i)
            ACTION_STOP_SCREEN_SHARE -> stopScreenShare()
            ACTION_BUBBLE_SHOW -> if (rtcEngine != null) {
                callPopup?.show(currentRoomId)
                callPopup?.setSharing(localSharing)
            }
            ACTION_BUBBLE_HIDE -> callPopup?.hide()
            ACTION_PEER_VOLUME -> rtcEngine?.setPeerVolume(i.getStringExtra("PEER") ?: "", i.getDoubleExtra("VOL", 1.0))
            ACTION_OWN_PREVIEW -> {
                if (!i.getBooleanExtra("ON", false)) {
                    ownPreview?.hideAll()
                } else if (localSharing) {
                    rtcEngine?.localScreenTrack()?.let { t -> eglContext?.let { ownPreview?.show(it, t) } }
                }
            }
        }
        return START_STICKY
    }

    private fun startCall() {
        teardownCall()
        com.lunaa.app.RecoveryState.markInCall(this, currentRoomId, currentPreset)
        com.lunaa.app.LocalChat.start(this)
        com.lunaa.app.LocalChat.announceJoin(currentRoomId)
        com.lunaa.app.utils.ShizukuShell.setWatch(this, true)
        myName = "Thành viên " + Build.MODEL.take(10)
        audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeaker(true)
        val engine = RtcEngine(this, this)
        rtcEngine = engine
        meterWait = 0
        meterRetries = 0
        lastSoundAt = SystemClock.elapsedRealtime()
        silenceAlerted = false
        engine.ensureSelfMeter()
        registerNetwork()
        handler.removeCallbacks(pingRunnable)
        handler.postDelayed(pingRunnable, PING_MS)
        handler.removeCallbacks(levelRunnable)
        handler.post(levelRunnable)
        eglContext = engine.eglContext()
        signaling = SupabaseSignaling(SUPABASE_URL, SUPABASE_KEY, currentRoomId, this).also { it.connect() }
    }

    private fun teardownCall() {
        unregisterNetwork()
        ownPreview?.hideAll()
        handler.removeCallbacks(levelRunnable)
        handler.removeCallbacks(pingRunnable)
        lastSeen.clear()
        synchronized(chatHistory) { chatHistory.clear() }
        callPopup?.reset()
        signaling?.disconnect()
        signaling = null
        rtcEngine?.dispose()
        rtcEngine = null
        eglContext = null
        peers.clear()
        sharingPeers.clear()
        localSharing = false
        emitParticipants()
        sharingState = false
        uiListener?.onScreenShare(false)
        pushRemoteVideo(null)
        audioManager?.mode = AudioManager.MODE_NORMAL
    }

    // ---- Chia sẻ màn hình ----

    private fun startScreenShare(i: Intent) {
        val engine = rtcEngine ?: return
        val data = i.getParcelableExtra<Intent>("RESULT_DATA") ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    createNotification("Lunaa Call", "Đang chia sẻ màn hình"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            }
            engine.startScreenShare(data, 1280, 720)
            val prefs = getSharedPreferences("lunaa_settings", MODE_PRIVATE)
            if (prefs.getBoolean("own_preview", false)) {
                engine.localScreenTrack()?.let { t -> eglContext?.let { ownPreview?.show(it, t) } }
            }
            localSharing = true
            signaling?.send("presence", JSONObject().put("action", "screen").put("on", true))
            sharingState = true
            uiListener?.onScreenShare(true)
            callPopup?.setSharing(true)
        } catch (e: Exception) {
            Log.e(TAG, "Bắt đầu chia sẻ màn hình lỗi", e)
        }
    }

    private fun stopScreenShare() {
        if (!localSharing) return
        rtcEngine?.stopScreenShare()
        ownPreview?.hideAll()
        localSharing = false
        signaling?.send("presence", JSONObject().put("action", "screen").put("on", false))
        sharingState = false
        uiListener?.onScreenShare(false)
        callPopup?.setSharing(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                createNotification("Lunaa Call", "Đang trong phòng"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        }
    }

    // ---- SupabaseSignaling.SignalingListener ----

    override fun onConnected() {
        signaling?.send("presence", JSONObject().put("action", "join").put("name", myName))
    }

    override fun onDisconnected() {
        // Chưa tự kết nối lại khi mất mạng
    }

    override fun onMessage(type: String, payload: JSONObject) {
        val from = payload.optString("from")
        val me = signaling?.selfId ?: return
        if (from.isEmpty() || from == me) return
        lastSeen[from] = SystemClock.elapsedRealtime()
        val to = payload.optString("to")
        if (to.isNotEmpty() && to != me) return

        when (type) {
            "presence" -> onPresence(from, payload)
            "sdp" -> onSdp(from, payload)
            "ice" -> onIce(from, payload)
            "chat" -> {
                com.lunaa.app.DiagLog.write("Chat", "nhận tin từ $from")
                emitChat(payload.optString("name", "Thành viên"), payload.optString("text"), false)
            }
        }
    }

    private fun onPresence(from: String, p: JSONObject) {
        when (p.optString("action")) {
            "join" -> {
                peers[from] = p.optString("name", "Thành viên")
                emitParticipants()
                signaling?.send(
                    "presence",
                    JSONObject().put("action", "here").put("name", myName).put("to", from)
                )
                if (localSharing) {
                    signaling?.send(
                        "presence",
                        JSONObject().put("action", "screen").put("on", true).put("to", from)
                    )
                }
                connectTo(from)
            }
            "here" -> {
                peers[from] = p.optString("name", "Thành viên")
                emitParticipants()
                connectTo(from)
            }
            "ping" -> {
                val known = peers.containsKey(from)
                peers[from] = p.optString("name", "Thành viên")
                if (!known) {
                    emitParticipants()
                    connectTo(from)
                }
            }
            "leave" -> {
                lastSeen.remove(from)
                peers.remove(from)
                sharingPeers.remove(from)
                rtcEngine?.removePeer(from)
                emitParticipants()
                if (sharingPeers.isEmpty()) pushRemoteVideo(null)
            }
            "screen" -> {
                if (p.optBoolean("on")) {
                    sharingPeers.add(from)
                } else {
                    sharingPeers.remove(from)
                    if (sharingPeers.isEmpty()) pushRemoteVideo(null)
                }
                emitParticipants()
            }
        }
    }

    // Quy ước tránh offer hai chiều: người có mã nhỏ hơn là bên tạo offer
    private fun connectTo(peerId: String) {
        val engine = rtcEngine ?: return
        if (engine.hasPeer(peerId)) return
        val me = signaling?.selfId ?: return
        if (me < peerId) engine.createOffer(peerId) else engine.ensurePeer(peerId)
    }

    private fun onSdp(from: String, p: JSONObject) {
        val engine = rtcEngine ?: return
        val sdp = p.optString("sdp")
        if (p.optString("type") == "offer") {
            engine.setRemoteDescription(from, SessionDescription.Type.OFFER, sdp)
            engine.createAnswer(from)
        } else {
            engine.setRemoteDescription(from, SessionDescription.Type.ANSWER, sdp)
        }
    }

    private fun onIce(from: String, p: JSONObject) {
        val candidate = IceCandidate(
            p.optString("sdpMid"),
            p.optInt("sdpMLineIndex"),
            p.optString("candidate")
        )
        rtcEngine?.addIceCandidate(from, candidate)
    }

    // ---- RtcEngine.RtcListener ----

    override fun onLocalDescriptionCreated(peerId: String, sdp: SessionDescription) {
        signaling?.send(
            "sdp",
            JSONObject()
                .put("type", sdp.type.canonicalForm())
                .put("sdp", sdp.description)
                .put("to", peerId)
        )
    }

    override fun onIceCandidateGenerated(peerId: String, candidate: IceCandidate) {
        signaling?.send(
            "ice",
            JSONObject()
                .put("sdpMid", candidate.sdpMid)
                .put("sdpMLineIndex", candidate.sdpMLineIndex)
                .put("candidate", candidate.sdp)
                .put("to", peerId)
        )
    }

    override fun onPeerStateChanged(peerId: String, state: PeerConnection.PeerConnectionState) {
        val me = signaling?.selfId ?: return
        when (state) {
            PeerConnection.PeerConnectionState.FAILED -> {
                com.lunaa.app.DiagLog.write("Mạng", "Kết nối với $peerId lỗi, thử lại ICE")
                if (me < peerId) rtcEngine?.createOffer(peerId, true)
            }
            PeerConnection.PeerConnectionState.CLOSED -> rtcEngine?.removePeer(peerId)
            else -> {}
        }
    }

    override fun onRemoteVideo(peerId: String, track: VideoTrack) {
        pushRemoteVideo(track)
    }

    // ---- Chat, loa, giao diện ----

    private fun sendChat(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (signaling == null) {
            com.lunaa.app.DiagLog.write("Chat", "chưa có kết nối tín hiệu, tin không gửi đi được")
        }
        com.lunaa.app.DiagLog.write("Chat", "gửi tin (${clean.length} ký tự), tín hiệu=${signaling != null}")
        signaling?.send("chat", JSONObject().put("name", myName).put("text", clean))
        emitChat("Bạn", clean, true)
    }

    private fun setSpeaker(on: Boolean) {
        audioManager?.isSpeakerphoneOn = on
        uiListener?.onSpeaker(on)
    }

    private fun emitParticipants() {
        val arr = JSONArray()
        peers.forEach { (id, name) ->
            arr.put(
                JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("sharing", sharingPeers.contains(id))
            )
        }
        callPopup?.setParticipants(arr.toString())
        peersJson = arr.toString()
        uiListener?.onParticipants(arr.toString())
    }

    private fun emitChat(name: String, text: String, self: Boolean) {
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
        if (!self) notifyChat(name, text)
        callPopup?.addChat(name, text, self)
        val msg = JSONObject().put("name", name).put("text", text).put("self", self).put("time", time).put("room", currentRoomId).toString()
        synchronized(chatHistory) {
            chatHistory.add(msg)
            if (chatHistory.size > 200) chatHistory.removeAt(0)
        }
        uiListener?.onChat(msg)
    }

    // Không có ai nói quá SILENCE_MS thì báo một lần; có tiếng lại thì tắt cảnh báo
    private fun checkSilence(loudest: Double) {
        val now = SystemClock.elapsedRealtime()
        if (loudest > 0.02) {
            lastSoundAt = now
            if (silenceAlerted) {
                silenceAlerted = false
                getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID + 2)
                uiListener?.onSilence(false)
            }
        } else if (!silenceAlerted && lastSoundAt != 0L && now - lastSoundAt >= SILENCE_MS) {
            silenceAlerted = true
            notifySilence()
            uiListener?.onSilence(true)
        }
    }

    private fun notifySilence() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        val channelId = "lunaa_silence"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mgr.createNotificationChannel(
                NotificationChannel(channelId, "Lunaa cảnh báo im lặng", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val n = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Không có tiếng")
            .setContentText("Không ai nói trong 1 phút ở phòng $currentRoomId")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        mgr.notify(NOTIFICATION_ID + 2, n)
    }

    // Nút Quay trên popup: đang quay thì dừng, chưa thì xin quyền rồi bắt đầu
    private fun toggleRecordFromPopup() {
        com.lunaa.app.service.RecordingService.listener = { on, msg ->
            callPopup?.setRecording(on, msg)
        }
        if (com.lunaa.app.service.RecordingService.isRecording) {
            startService(Intent(this, com.lunaa.app.service.RecordingService::class.java).apply {
                action = com.lunaa.app.service.RecordingService.ACTION_STOP
            })
            return
        }
        try {
            startActivity(
                Intent(this, ScreenShareActivity::class.java).putExtra("PURPOSE", "record").addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            )
        } catch (e: Throwable) {
            callPopup?.setRecording(false, "Không mở được quyền quay")
        }
    }

    // Theo dõi mạng: đổi Wi-Fi/4G thì yêu cầu kết nối lại ICE với mọi người
    private var netCb: android.net.ConnectivityManager.NetworkCallback? = null
    private var netFirst = true

    private fun registerNetwork() {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        netFirst = true
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                if (netFirst) {
                    netFirst = false
                    return
                }
                handler.post { reconnectPeers() }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            netCb = cb
        } catch (e: Exception) {
            com.lunaa.app.DiagLog.write("Mạng", "Không theo dõi được mạng: ${e.message}")
        }
    }

    private fun unregisterNetwork() {
        val cb = netCb ?: return
        netCb = null
        try {
            getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    // Bên có mã nhỏ hơn là bên tạo offer, nên chỉ bên đó khởi động lại ICE
    private fun reconnectPeers() {
        val me = signaling?.selfId ?: return
        com.lunaa.app.DiagLog.write("Mạng", "Đổi mạng, kết nối lại ${peers.size} người")
        peers.keys.toList().forEach { id -> if (me < id) rtcEngine?.createOffer(id, true) }
    }

    private fun setMicState(on: Boolean) {
        micOn = on
        micState = on
        try {
            rtcEngine?.setMicEnabled(on)
            com.lunaa.app.DiagLog.write("Mic", "đổi mic: ${if (on) "bật" else "tắt"}, máy đã kết nối=${rtcEngine != null}")
        } catch (e: Throwable) {
            com.lunaa.app.DiagLog.write("Mic", "đổi mic lỗi: ${e.javaClass.simpleName} ${e.message}")
            callPopup?.setStatus("Không đổi được mic")
        }
        callPopup?.setMic(on)
        uiListener?.onMicState(on)
    }

    // Đẩy video nhận được lên popup (và giao diện chính)
    private fun pushRemoteVideo(track: VideoTrack?) {
        uiListener?.onRemoteVideo(track)
        callPopup?.setRemoteVideo(track, eglContext)
    }

    // Thông báo tin nhắn mới: tiêu đề là tên máy, nội dung là tin nhắn
    private fun notifyChat(name: String, text: String) {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        val channelId = "lunaa_chat"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mgr.createNotificationChannel(
                NotificationChannel(channelId, "Tin nhắn trong phòng", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
        val n = NotificationCompat.Builder(this, channelId)
            .setContentTitle(name)
            .setContentText(text)
            .setSubText("#Local ($time)")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setAutoCancel(true)
            .build()
        mgr.notify(NOTIFICATION_ID + 3, n)
    }

    // ---- Nút trên popup nổi ----

    private fun endCallFromPopup() {
        com.lunaa.app.DiagLog.write("Popup", "Từ chối từ popup: kết thúc cuộc gọi")
        com.lunaa.app.RecoveryState.clear(this)
        com.lunaa.app.utils.ShizukuShell.setWatch(this, false)
        uiListener?.onCallEnded()
        userLeft = true
        stopSelf()
    }

    private fun toggleShareFromPopup() {
        try {
            com.lunaa.app.DiagLog.write("Popup", "Nút chia sẻ: đang ${if (localSharing) "chia sẻ, dừng" else "chưa chia sẻ, mở hộp xin quyền"}")
            if (localSharing) {
                stopScreenShare()
            } else {
                startActivity(
                    Intent(this, ScreenShareActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                )
            }
        } catch (e: Throwable) {
            com.lunaa.app.DiagLog.write("Popup", "Chia sẻ lỗi: ${e.javaClass.simpleName} ${e.message}")
            callPopup?.setStatus("Không chia sẻ được: ${e.message}")
        }
    }

    // ---- Thông báo ----

    // Thông báo đang chạy của cuộc gọi (dòng Time): im lặng, không rung, không bật lên màn hình
    private fun createNotification(title: String, message: String): Notification {
        val channelId = "lunaa_call_silent"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Trạng thái cuộc gọi",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Hiện thời gian cuộc gọi, không gây gián đoạn"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            manager?.createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    private fun updateNotification(title: String, message: String) {
        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, createNotification(title, message))
    }

    private fun sendRejoinNotification() {
        val channelId = "lunaa_rejoin_channel"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Lunaa Rejoin Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alert when call is disconnected or killed"
                enableVibration(true)
            }
            manager?.createNotificationChannel(channel)
        }

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val acceptIntent = Intent(this, LunaaCallService::class.java).apply {
            action = ACTION_START_CALL
            putExtra("ROOM_ID", currentRoomId)
            putExtra("PRESET", currentPreset)
        }
        val pendingAccept = PendingIntent.getService(this, 0, acceptIntent, flags)
        val declineIntent = Intent(this, LunaaCallService::class.java).apply { action = ACTION_STOP_CALL }
        val pendingDecline = PendingIntent.getService(this, 1, declineIntent, flags)

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Tham gia lại RoomID: $currentRoomId")
            .setContentText("Bấm để tham gia lại hoặc từ chối cuộc gọi.")
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Từ chối", pendingDecline)
            .addAction(android.R.drawable.ic_menu_call, "Tham gia", pendingAccept)
            .setContentIntent(pendingAccept)
            .setAutoCancel(true)
            .build()
        manager?.notify(NOTIFICATION_ID + 1, notification)

        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)) {
                popupManager?.showRejoinPopup(currentRoomId, currentPreset)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        callPopup?.onScreenChanged()
    }

    // Ghi lại mức áp lực RAM của hệ thống để biết khi nào app bị thu hồi bộ nhớ
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.lunaa.app.DiagLog.write("Memory", "mức thu hồi RAM: $level")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(timerRunnable)
        signaling?.send("presence", JSONObject().put("action", "leave").put("name", myName))
        teardownCall()
        if (!userLeft && currentRoomId.isNotEmpty()) {
            sendRejoinNotification()
        }
        callPopup?.reset()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "LunaaCallService"
        private const val MIC_TAG = "MicDebug"

        // Giao diện chính đang hiển thị hay ở nền
        @Volatile
        var uiVisible = true

        @Volatile
        var uiListener: UiListener? = null

        // Lịch sử chat của phòng hiện tại, để giao diện tải lại khi mở app
        val chatHistory = ArrayList<String>()
        fun chatSnapshot(): List<String> = synchronized(chatHistory) { chatHistory.toList() }

        // Context EGL để MainActivity hiển thị video nhận được
        @Volatile
        var eglContext: EglBase.Context? = null

        const val ACTION_START_CALL = "ACTION_START_CALL"
        const val ACTION_STOP_CALL = "ACTION_STOP_CALL"
        const val ACTION_START_SCREEN_SHARE = "ACTION_START_SCREEN_SHARE"
        const val ACTION_STOP_SCREEN_SHARE = "ACTION_STOP_SCREEN_SHARE"
        const val ACTION_SET_MIC = "ACTION_SET_MIC"
        const val ACTION_SET_SPEAKER = "ACTION_SET_SPEAKER"
        const val ACTION_SEND_CHAT = "ACTION_SEND_CHAT"
        const val ACTION_BUBBLE_SHOW = "ACTION_BUBBLE_SHOW"
        const val ACTION_BUBBLE_HIDE = "ACTION_BUBBLE_HIDE"
        const val ACTION_PEER_VOLUME = "ACTION_PEER_VOLUME"
        const val ACTION_OWN_PREVIEW = "ACTION_OWN_PREVIEW"

        // Trạng thái hiện tại, để giao diện phục hồi khi được tải lại
        @Volatile
        var peersJson = "[]"

        @Volatile
        var micState = true

        @Volatile
        var sharingState = false

        private const val NOTIFICATION_ID = 1001
        private const val SILENCE_MS = 60_000L
        private const val PING_MS = 5_000L
        private const val STALE_MS = 15_000L

        @Volatile
        var isRunning = false
        private const val SUPABASE_URL = "https://aakjtgtfrlsqhghjvdmt.supabase.co"
        private const val SUPABASE_KEY = "sb_publishable_bfpDknie-GSHmTEIGT2LoA_AuoCu2oJ"
    }
}
