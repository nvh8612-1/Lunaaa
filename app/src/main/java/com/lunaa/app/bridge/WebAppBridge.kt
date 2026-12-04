package com.lunaa.app.bridge

import android.webkit.JavascriptInterface

class WebAppBridge(private val callback: BridgeCallback) {

    interface BridgeCallback {
        fun onRoomCreate(roomId: String, preset: String)
        fun onRoomJoin(roomId: String, preset: String)
        fun onLeaveRoom()
        fun onToggleScreenShare()
        fun onUpdateAvatar(avatarUrl: String)
        fun onSetPreset(preset: String)
        fun onUiReady()
        fun onConnectShizuku()
        fun onMicToggle(enabled: Boolean)
        fun onSpeakerToggle(on: Boolean)
        fun onSendChat(text: String)
        fun onVideoRect(x: Double, y: Double, w: Double, h: Double)
        fun onTestMic()
        fun onSendLocal(text: String)
        fun onPeerVolume(peer: String, vol: Double)
        fun onStrongNoise(on: Boolean)
        fun onSetting(key: String, on: Boolean)
        fun onInstallUpdate()
        fun onAskAi(json: String)
        fun onTheme(light: Boolean)
        fun onSaveAi(json: String)
        fun onLoadAi()
    }

    @JavascriptInterface
    fun createRoom(roomId: String, preset: String) { callback.onRoomCreate(roomId, preset) }

    @JavascriptInterface
    fun joinRoom(roomId: String, preset: String) { callback.onRoomJoin(roomId, preset) }

    @JavascriptInterface
    fun leaveRoom() { callback.onLeaveRoom() }

    @JavascriptInterface
    fun toggleScreenShare() { callback.onToggleScreenShare() }

    @JavascriptInterface
    fun updateAvatar(avatarUrl: String) { callback.onUpdateAvatar(avatarUrl) }

    @JavascriptInterface
    fun setPreset(preset: String) { callback.onSetPreset(preset) }

    @JavascriptInterface
    fun onUiReady() { callback.onUiReady() }

    @JavascriptInterface
    fun connectShizuku() { callback.onConnectShizuku() }

    @JavascriptInterface
    fun onMicToggle(enabled: Boolean) { callback.onMicToggle(enabled) }

    @JavascriptInterface
    fun onSpeakerToggle(on: Boolean) { callback.onSpeakerToggle(on) }

    @JavascriptInterface
    fun sendChat(text: String) { callback.onSendChat(text) }

    @JavascriptInterface
    fun setVideoRect(x: Double, y: Double, w: Double, h: Double) { callback.onVideoRect(x, y, w, h) }

    @JavascriptInterface
    fun testMic() { callback.onTestMic() }

    @JavascriptInterface
    fun sendLocal(text: String) { callback.onSendLocal(text) }

    @JavascriptInterface
    fun setPeerVolume(peer: String, vol: Double) { callback.onPeerVolume(peer, vol) }

    @JavascriptInterface
    fun setStrongNoise(on: Boolean) { callback.onStrongNoise(on) }

    @JavascriptInterface
    fun setSetting(key: String, on: Boolean) { callback.onSetting(key, on) }

    @JavascriptInterface
    fun installUpdate() { callback.onInstallUpdate() }

    @JavascriptInterface
    fun askAi(json: String) { callback.onAskAi(json) }

    @JavascriptInterface
    fun setTheme(light: Boolean) { callback.onTheme(light) }

    @JavascriptInterface
    fun saveAiHistory(json: String) { callback.onSaveAi(json) }

    @JavascriptInterface
    fun loadAiHistory() { callback.onLoadAi() }
}
