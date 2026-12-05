package com.monet.chat

import android.content.Context
import android.util.Log
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.util.UUID

/** Snapshot of the active 1:1 call, exposed to Compose. */
data class CallState(
    val id: String,
    val peerId: String,
    val peerName: String,
    val kind: String,        // "audio" | "video"
    val direction: String,   // "in" | "out"
    val phase: String,       // "calling" | "ringing" | "connecting" | "active"
    val muted: Boolean = false,
    val speaker: Boolean = false,
    val cameraOff: Boolean = false,
    val frontCamera: Boolean = true,
    val hasLocalVideo: Boolean = false,
    val hasRemoteVideo: Boolean = false,
    val duration: Int = 0
)

sealed class CallEvent {
    data class State(val state: CallState) : CallEvent()
    data class Incoming(val state: CallState) : CallEvent()
    data class LocalVideo(val track: VideoTrack?, val eglContext: EglBase.Context?) : CallEvent()
    data class RemoteVideo(val track: VideoTrack?, val eglContext: EglBase.Context?) : CallEvent()
    data class Ended(val reason: String, val detail: String, val state: CallState) : CallEvent()
    data class Error(val message: String) : CallEvent()
}

private const val RING_TIMEOUT = 45_000L
private const val CONNECT_TIMEOUT = 50_000L

/**
 * 1:1 audio / video calls, signalled inside the encrypted `monet-data` channel with the
 * same `{t:'call', callId, kind, action}` protocol as the 1.x web client (src/calls.js).
 * Media runs on a separate PeerConnection using the same STUN/TURN servers.
 */
class CallEngine(
    private val context: Context,
    private val iceServers: () -> List<PeerConnection.IceServer>,
    private val send: (peerId: String, payload: JSONObject) -> Boolean,
    private val onEvent: (CallEvent) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var ringtone: Ringtone? = null
    private var tone: ToneGenerator? = null
    private var ringback: Runnable? = null
    private var audioConfigured = false

    val busy: Boolean get() = session != null

    fun snapshot(): CallState? = session?.let { toState(it) }

    private inner class Session(
        val id: String,
        val peerId: String,
        val peerName: String,
        val kind: String,
        val direction: String
    ) {
        var phase: String = if (direction == "out") "calling" else "ringing"
        var pc: PeerConnection? = null
        var audioSource: AudioSource? = null
        var localAudio: AudioTrack? = null
        var videoSource: VideoSource? = null
        var localVideo: VideoTrack? = null
        var remoteVideo: VideoTrack? = null
        var videoSender: RtpSender? = null
        var capturer: VideoCapturer? = null
        var helper: SurfaceTextureHelper? = null
        var frontCamera = true
        var muted = false
        var speaker = false
        var cameraOff = false
        var connectedAt = 0L
        val pending = mutableListOf<IceCandidate>()
        var offer: JSONObject? = null
        var ended = false
        var timeout: Runnable? = null
        var ticker: Runnable? = null
    }

    private var session: Session? = null

    /* ------------------------------------------------------------------ */
    /* public API                                                          */
    /* ------------------------------------------------------------------ */

    fun startOutgoing(peerId: String, peerName: String, kind: String) {
        if (session != null) { emit(CallEvent.Error("已有通话进行中")); return }
        val s = Session("call-" + UUID.randomUUID().toString().replace("-", "").take(20), peerId, peerName, if (kind == "video") "video" else "audio", "out")
        session = s
        emit(CallEvent.State(toState(s)))
        try {
            runCatching {
                configureAudio(s.speaker)
                attachLocalMedia(s)
                createPc(s)
                val pc = s.pc!!
                pc.createOffer(object : SdpObserver {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        desc ?: return
                        pc.setLocalDescription(EmptySdp, desc)
                        send(s.peerId, callJson(s, JSONObject().put("action", "offer").put("sdp", JSONObject().put("type", "offer").put("sdp", desc.description))))
                    }
                    override fun onSetSuccess() = Unit
                    override fun onCreateFailure(error: String?) = fail("创建 Offer 失败: $error")
                    override fun onSetFailure(error: String?) = fail("设置本地描述失败: $error")
                }, MediaConstraints())
            }.onFailure { fail(it.message ?: "无法启动通话"); return }
            startRingback()
            s.timeout = Runnable { if (session === s && s.phase != "active") end("no-answer") }
                .also { main.postDelayed(it, CONNECT_TIMEOUT) }
        } catch (err: Throwable) {
            fail(err.message ?: "无法启动通话")
        }
    }

    fun onOffer(peerId: String, peerName: String, callId: String, kind: String, sdp: JSONObject?) {
        Log.d("MonetCall", "offer from $peerName kind=$kind busy=${session != null} sdp=${sdp != null}")
        if (session != null) {
            send(peerId, JSONObject().put("t", "call").put("callId", callId).put("kind", kind).put("action", "busy"))
            return
        }
        if (sdp == null) return
        val s = Session(callId, peerId, peerName, if (kind == "video") "video" else "audio", "in")
        s.offer = sdp
        s.speaker = s.kind == "video"
        session = s
        startRingtone()
        vibrate()
        s.timeout = Runnable { if (session === s && s.phase == "ringing") reject("missed") }
            .also { main.postDelayed(it, RING_TIMEOUT) }
        emit(CallEvent.Incoming(toState(s)))
    }

    fun accept() {
        val s = session ?: return
        if (s.direction != "in" || s.phase != "ringing") return
        stopRing()
        s.phase = "connecting"
        emit(CallEvent.State(toState(s)))
        try {
            runCatching {
                configureAudio(s.speaker)
                attachLocalMedia(s)
                createPc(s)
                val pc = s.pc!!
                val offer = s.offer ?: throw IllegalStateException("没有收到通话 Offer")
                pc.setRemoteDescription(object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) = Unit
                    override fun onSetSuccess() {
                        flushPending(s)
                        pc.createAnswer(object : SdpObserver {
                            override fun onCreateSuccess(answer: SessionDescription?) {
                                answer ?: return
                                pc.setLocalDescription(EmptySdp, answer)
                                send(s.peerId, callJson(s, JSONObject().put("action", "answer").put("sdp", JSONObject().put("type", "answer").put("sdp", answer.description))))
                            }
                            override fun onSetSuccess() = Unit
                            override fun onCreateFailure(error: String?) = fail("创建 Answer 失败: $error")
                            override fun onSetFailure(error: String?) = fail("设置本地描述失败: $error")
                        }, MediaConstraints())
                    }
                    override fun onCreateFailure(error: String?) = Unit
                    override fun onSetFailure(error: String?) = fail("设置远端描述失败: $error")
                }, SessionDescription(SessionDescription.Type.OFFER, offer.optString("sdp")))
            }.onFailure { fail(it.message ?: "无法接听"); return }
            s.timeout = Runnable { if (session === s && s.phase != "active") end("failed", "通话连接超时") }
                .also { main.postDelayed(it, CONNECT_TIMEOUT) }
        } catch (err: Throwable) {
            fail(err.message ?: "无法接听")
        }
    }

    fun reject(reason: String = "declined") {
        val s = session ?: return
        send(s.peerId, callJson(s, JSONObject().put("action", "reject").put("reason", reason)))
        cleanup(s, reason, "")
    }

    fun end(reason: String = "completed", detail: String = "") {
        val s = session ?: return
        send(s.peerId, callJson(s, JSONObject().put("action", "end").put("reason", reason)))
        cleanup(s, reason, detail)
    }

    /** Returns true when the payload was a call frame. */
    fun handleMessage(peerId: String, peerName: String, data: JSONObject): Boolean {
        if (data.optString("t") != "call") return false
        val callId = data.optString("callId")
        if (callId.isBlank()) return true
        val action = data.optString("action")
        if (action == "offer") {
            onOffer(peerId, peerName, callId, data.optString("kind", "audio"), data.optJSONObject("sdp"))
            return true
        }
        val s = session
        if (s == null || s.id != callId) {
            if (action == "end" || action == "reject" || action == "busy") cancelNotification()
            return true
        }
        when (action) {
            "answer" -> {
                val sd = data.optJSONObject("sdp") ?: return true
                if (s.direction != "out" || s.pc == null) return true
                s.pc?.setRemoteDescription(object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) = Unit
                    override fun onSetSuccess() = flushPending(s)
                    override fun onCreateFailure(error: String?) = Unit
                    override fun onSetFailure(error: String?) = fail("设置远端描述失败: $error")
                }, SessionDescription(SessionDescription.Type.ANSWER, sd.optString("sdp")))
            }
            "ice" -> {
                val c = data.optJSONObject("candidate") ?: return true
                val cand = c.optString("candidate")
                if (cand.isBlank()) return true
                val mid = if (c.isNull("sdpMid")) null else c.optString("sdpMid")
                val ice = IceCandidate(mid, c.optInt("sdpMLineIndex", 0), cand)
                if (s.pc?.remoteDescription != null) s.pc?.addIceCandidate(ice) else s.pending.add(ice)
            }
            "reject" -> cleanup(s, data.optString("reason", "declined"), "")
            "busy" -> cleanup(s, "busy", "")
            "end" -> cleanup(s, data.optString("reason", "completed"), "")
        }
        return true
    }

    fun toggleMute() {
        val s = session ?: return
        s.muted = !s.muted
        s.localAudio?.setEnabled(!s.muted)
        emit(CallEvent.State(toState(s)))
    }

    fun toggleSpeaker() {
        val s = session ?: return
        setSpeaker(s, !s.speaker)
        emit(CallEvent.State(toState(s)))
    }

    fun toggleCamera() {
        val s = session ?: return
        if (s.kind != "video" || s.localVideo == null) return
        s.cameraOff = !s.cameraOff
        s.localVideo?.setEnabled(!s.cameraOff)
        emit(CallEvent.State(toState(s)))
    }

    fun switchCamera() {
        val s = session ?: return
        if (s.kind != "video") return
        s.frontCamera = !s.frontCamera
        runCatching { startCapture(s, s.frontCamera) }
            .onFailure { emit(CallEvent.Error(it.message ?: "没有可切换的摄像头")) }
        emit(CallEvent.LocalVideo(s.localVideo, eglBase?.eglBaseContext))
        emit(CallEvent.State(toState(s)))
    }

    fun release() {
        session?.let { cleanup(it, "completed", "") }
        stopRing()
        factory?.dispose(); factory = null
        eglBase?.release(); eglBase = null
    }

    private fun fail(message: String) {
        Log.w("MonetCall", "fail: $message")
        val s = session ?: return
        cleanup(s, "failed", message)
    }

    /* ------------------------------------------------------------------ */
    /* media                                                               */
    /* ------------------------------------------------------------------ */

    private fun ensureFactory(): PeerConnectionFactory {
        factory?.let { return it }
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        val egl = eglBase ?: EglBase.create().also { eglBase = it }
        val f = PeerConnectionFactory.builder()
            .setOptions(PeerConnectionFactory.Options())
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        factory = f
        return f
    }

    @Suppress("DEPRECATION")
    private fun configureAudio(speaker: Boolean) {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.isSpeakerphoneOn = speaker
        audioConfigured = true
    }

    @Suppress("DEPRECATION")
    private fun setSpeaker(s: Session, on: Boolean) {
        s.speaker = on
        if (audioConfigured) audioManager.isSpeakerphoneOn = on
    }

    @Suppress("DEPRECATION")
    private fun restoreAudio() {
        if (!audioConfigured) return
        audioConfigured = false
        runCatching {
            audioManager.isSpeakerphoneOn = false
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun attachLocalMedia(s: Session) {
        val f = ensureFactory()
        s.audioSource = f.createAudioSource(MediaConstraints())
        s.localAudio = f.createAudioTrack("audio0", s.audioSource).also { it.setEnabled(!s.muted) }
        if (s.kind == "video") {
            runCatching { startCapture(s, s.frontCamera) }
                .onFailure { emit(CallEvent.Error("摄像头不可用：${it.message}")) }
        }
    }

    /** Starts (or restarts on camera switch) capture. Reuses the existing VideoSource/track when present. */
    private fun startCapture(s: Session, front: Boolean) {
        val f = ensureFactory()
        runCatching { s.capturer?.stopCapture() }
        runCatching { s.capturer?.dispose() }
        s.capturer = null
        val enumerator = Camera2Enumerator(context)
        val names = enumerator.deviceNames
        val name = names.firstOrNull { enumerator.isFrontFacing(it) == front } ?: names.firstOrNull()
            ?: throw IllegalStateException("没有摄像头")
        val capturer = enumerator.createCapturer(name, null)
        val helper = SurfaceTextureHelper.create("CallCapture", ensureFactoryEgl())
        val source = s.videoSource ?: f.createVideoSource(capturer.isScreencast).also { s.videoSource = it }
        capturer.initialize(helper, context, source.capturerObserver)
        capturer.startCapture(960, 540, 24)
        s.capturer = capturer
        s.helper = helper
        val track = s.localVideo ?: f.createVideoTrack("video0", source).also { track ->
            track.setEnabled(!s.cameraOff)
            s.localVideo = track
            s.videoSender = s.pc?.addTrack(track, listOf("monet-stream"))
        }
        s.frontCamera = front
        emit(CallEvent.LocalVideo(track, eglBase?.eglBaseContext))
    }

    private fun ensureFactoryEgl(): EglBase.Context {
        ensureFactory()
        return eglBase!!.eglBaseContext
    }

    private fun stopCapture(s: Session) {
        runCatching { s.capturer?.stopCapture() }
        runCatching { s.capturer?.dispose() }
        s.capturer = null
        runCatching { s.helper?.dispose() }
        s.helper = null
        runCatching { s.videoSource?.dispose() }
        s.videoSource = null
        s.localVideo = null
    }

    private fun createPc(s: Session) {
        val f = ensureFactory()
        val config = PeerConnection.RTCConfiguration(iceServers()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        }
        val pc = f.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
                Log.d("MonetCall", "pc state=$state")
                when (state) {
                    PeerConnection.PeerConnectionState.CONNECTED -> onConnected(s)
                    PeerConnection.PeerConnectionState.FAILED -> if (session === s) cleanup(s, "failed", "网络连接失败")
                    PeerConnection.PeerConnectionState.DISCONNECTED -> main.postDelayed({
                        if (session === s && s.pc?.connectionState() == PeerConnection.PeerConnectionState.DISCONNECTED) cleanup(s, "failed", "连接中断")
                    }, 20_000)
                    else -> Unit
                }
            }
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate ?: return
                send(s.peerId, callJson(s, JSONObject().put("action", "ice").put("candidate", JSONObject().apply {
                    put("candidate", candidate.sdp)
                    put("sdpMid", candidate.sdpMid ?: JSONObject.NULL)
                    put("sdpMLineIndex", candidate.sdpMLineIndex)
                })))
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(dc: org.webrtc.DataChannel?) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track() ?: return
                if (track is VideoTrack) {
                    s.remoteVideo = track
                    emit(CallEvent.RemoteVideo(track, eglBase?.eglBaseContext))
                    emit(CallEvent.State(toState(s)))
                }
            }
        }) ?: throw IllegalStateException("无法创建媒体连接")
        s.pc = pc
        s.localAudio?.let { pc.addTrack(it, listOf("monet-stream")) }
        s.localVideo?.let { s.videoSender = pc.addTrack(it, listOf("monet-stream")) }
    }

    private fun flushPending(s: Session) {
        while (s.pending.isNotEmpty()) {
            val c = s.pending.removeAt(0)
            runCatching { s.pc?.addIceCandidate(c) }
        }
    }

    private fun onConnected(s: Session) {
        if (session !== s) return
        if (s.connectedAt == 0L) s.connectedAt = System.currentTimeMillis()
        s.phase = "active"
        stopRing()
        cancelNotification()
        s.timeout?.let { main.removeCallbacks(it) }
        s.ticker = object : Runnable {
            override fun run() {
                if (session !== s) return
                emit(CallEvent.State(toState(s)))
                main.postDelayed(this, 1000)
            }
        }.also { main.postDelayed(it, 1000) }
        emit(CallEvent.State(toState(s)))
    }

    private fun cleanup(s: Session, reason: String, detail: String) {
        if (s.ended) return
        Log.d("MonetCall", "cleanup reason=$reason detail=$detail phase=${s.phase}")
        s.ended = true
        s.timeout?.let { main.removeCallbacks(it) }
        s.ticker?.let { main.removeCallbacks(it) }
        stopRing()
        cancelNotification()
        val hadVideo = s.localVideo != null
        runCatching { s.pc?.close() }
        s.pc = null
        if (hadVideo) stopCapture(s)
        runCatching { s.localAudio?.dispose() }
        s.localAudio = null
        runCatching { s.audioSource?.dispose() }
        s.audioSource = null
        s.remoteVideo = null
        if (session === s) {
            session = null
            restoreAudio()
            emit(CallEvent.LocalVideo(null, null))
            emit(CallEvent.RemoteVideo(null, null))
            emit(CallEvent.Ended(reason, detail, toState(s)))
        }
    }

    private fun toState(s: Session): CallState {
        val duration = if (s.connectedAt == 0L) 0 else ((System.currentTimeMillis() - s.connectedAt) / 1000).toInt()
        return CallState(
            id = s.id, peerId = s.peerId, peerName = s.peerName, kind = s.kind, direction = s.direction,
            phase = if (s.ended) "ended" else s.phase, muted = s.muted, speaker = s.speaker,
            cameraOff = s.cameraOff, frontCamera = s.frontCamera,
            hasLocalVideo = s.localVideo != null, hasRemoteVideo = s.remoteVideo != null, duration = duration
        )
    }

    private fun callJson(s: Session, payload: JSONObject): JSONObject {
        val obj = JSONObject().put("t", "call").put("callId", s.id).put("kind", s.kind)
        val keys = payload.keys()
        while (keys.hasNext()) { val k = keys.next(); obj.put(k, payload.get(k)) }
        return obj
    }

    private fun emit(event: CallEvent) {
        main.post { onEvent(event) }
    }

    /* ------------------------------------------------------------------ */
    /* ringtone / vibration / notification                                 */
    /* ------------------------------------------------------------------ */

    private fun startRingtone() {
        stopRing()
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getValidRingtoneUri(context)
            val r = RingtoneManager.getRingtone(context, uri)
            r.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            r.isLooping = true
            r.play()
            ringtone = r
        }
    }

    private fun startRingback() {
        stopRing()
        val toneGen = tone ?: ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80).also { tone = it }
        val r = object : Runnable {
            override fun run() {
                if (session?.phase == "calling" || session?.phase == "ringing") {
                    toneGen.startTone(ToneGenerator.TONE_SUP_RINGTONE, 1500)
                    main.postDelayed(this, 3500)
                }
            }
        }
        ringback = r
        r.run()
    }

    private fun stopRing() {
        ringback?.let { main.removeCallbacks(it) }
        ringback = null
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { tone?.release() }
        tone = null
    }

    private fun vibrate() {
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400, 600), intArrayOf(0, 180, 0, 180), -1))
        }
    }

    private fun cancelNotification() { CallNotification.cancel(context) }

    fun showIncomingNotification(peerName: String, kind: String) { CallNotification.show(context, peerName, kind) }

    private object EmptySdp : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }
}
