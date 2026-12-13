package com.monet.chat

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer

private const val FILE_CHUNK = 48 * 1024

class IncomingFile(
    val msgId: String,
    val total: Int,
    val mime: String,
    val name: String,
    val room: String,
    val kind: String = "file"
) {
    val chunks: Array<ByteArray?> = arrayOfNulls(total.coerceAtLeast(1))
}

/**
 * Native WebRTC mesh compatible with the 1.x web client:
 * two ordered DataChannels, signed hello, AES-256-GCM frames.
 */
class PeerManager(
    context: Context,
    private val identity: Identity,
    private val signal: SignalingClient,
    private val onStatus: (String) -> Unit,
    private val onPeerReady: (peerId: String, name: String, room: String) -> Unit,
    private val onMessage: (peerId: String, name: String, room: String, data: JSONObject) -> Unit,
    private val onFile: (peerId: String, peerName: String, file: IncomingFile, bytes: ByteArray) -> Unit,
    private val onFileServed: (peerId: String, msgId: String) -> Unit = { _, _ -> },
    private val turnUrl: String = "",
    private val turnUser: String = "",
    private val turnPass: String = ""
) {
    private val links = HashMap<String, PeerLink>()
    private val rooms = HashMap<String, MutableSet<String>>()
    private val factory: PeerConnectionFactory

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder()
            .setOptions(PeerConnectionFactory.Options())
            .createPeerConnectionFactory()
    }

    fun attachSignaling() {
        // Signaling events are wired by AppViewModel; this object owns peer state.
    }

    fun onPeerJoined(room: String, peer: JSONObject) {
        if (peer.optString("id").isBlank() || peer.optString("id") == identity.id) return
        Log.d("MonetPeer", "peer-joined room=$room id=${peer.optString("id")}")
        rooms.getOrPut(room) { mutableSetOf() }.add(peer.getString("id"))
        ensureLink(peer, room)
    }

    fun onSignal(room: String, from: String, data: JSONObject, profile: JSONObject?) {
        val existing = links[from]
        val link = existing ?: profile?.let {
            if (it.optString("id") == from) ensureLink(it, room) else null
        } ?: return
        when (data.optString("kind")) {
            "description" -> {
                val desc = data.optJSONObject("description") ?: return
                val type = desc.optString("type")
                val sdp = desc.optString("sdp")
                if (sdp.isNotBlank()) link.setRemote(type, sdp)
            }
            "candidate" -> {
                val c = data.optJSONObject("candidate") ?: return
                val sdp = c.optString("candidate")
                if (sdp.isNotBlank()) {
                    link.addCandidate(
                        c.optString("sdpMid", "0"),
                        c.optInt("sdpMLineIndex", 0),
                        sdp
                    )
                }
            }
        }
    }

    fun onPeerLeft(room: String, peerId: String) {
        rooms[room]?.remove(peerId)
        if (rooms.values.none { peerId in it }) {
            links.remove(peerId)?.close()
        }
    }

    suspend fun joinRoom(code: String) {
        val data = signal.joinRoom(code)
        rooms.getOrPut(code) { mutableSetOf() }
        val peers = data.optJSONArray("peers") ?: return
        for (i in 0 until peers.length()) {
            val p = peers.optJSONObject(i) ?: continue
            onPeerJoined(code, p)
        }
    }

    fun link(peerId: String): PeerLink? = links[peerId]

    /* ------------------------- serverless mode ------------------------- */

    private var pendingServerless: PeerLink? = null

    /** Step 1 (initiator): generate an invite code to send out-of-band. */
    fun createServerlessOffer(onCode: (String) -> Unit, onError: (String) -> Unit) {
        runCatching {
            val dummy = JSONObject().apply {
                put("id", "serverless-pending")
                put("name", "对方")
                put("ecdhPub", "")
            }
            val link = PeerLink(dummy, "serverless")
            link.serverless = true
            link.serverlessCodeCallback = onCode
            pendingServerless = link
            link.startServerlessOffer()
        }.onFailure { onError(it.message ?: "生成邀请码失败") }
    }

    /** Step 3 (initiator): accept the responder's answer code. */
    fun acceptServerlessAnswer(code: String, onError: (String) -> Unit) {
        runCatching {
            val payload = ServerlessCodec.decode(code)
            require(payload.optString("kind") == "answer") { "这不是应答码" }
            val profile = payload.optJSONObject("profile") ?: error("应答码缺少身份资料")
            require(MonetCrypto.verifyProfile(profile)) { "对端身份验证失败" }
            val link = pendingServerless ?: error("请先生成邀请码")
            pendingServerless = null
            link.adoptPeer(profile)
            links[link.peerId] = link
            val sdp = payload.getJSONObject("sdp")
            link.setRemote(sdp.getString("type"), sdp.getString("sdp"))
        }.onFailure { onError(it.message ?: "应答码无效") }
    }

    /** Step 2 (responder): turn an invite code into an answer code. */
    fun createServerlessAnswer(code: String, onCode: (String) -> Unit, onError: (String) -> Unit) {
        runCatching {
            val payload = ServerlessCodec.decode(code)
            require(payload.optString("kind") == "offer") { "这不是发起方的邀请码" }
            val profile = payload.optJSONObject("profile") ?: error("邀请码缺少身份资料")
            require(MonetCrypto.verifyProfile(profile)) { "对端身份验证失败" }
            val link = PeerLink(profile, "serverless")
            link.serverless = true
            link.serverlessCodeCallback = onCode
            links[link.peerId] = link
            link.startServerlessAnswer()
            val sdp = payload.getJSONObject("sdp")
            link.setRemote(sdp.getString("type"), sdp.getString("sdp"))
        }.onFailure { onError(it.message ?: "邀请码无效") }
    }

    /** Leave a room locally and tell the server; links that share no other room are dropped. */
    fun leaveRoom(code: String) {
        runCatching { signal.leaveRoom(code) }
        rooms.remove(code)
        val drop = links.values.filter { it.rooms.remove(code) && it.rooms.isEmpty() }
        drop.forEach { it.close() }
        links.keys.removeAll(drop.map { it.peerId }.toSet())
    }

    /**
     * Pick the peer to send to for a chat. Web 1.x clients get a fresh identity per browser profile,
     * so a dm room's stored peerId can go stale; fall back to any ready link that shares the room.
     */
    fun targetPeer(preferred: String?, room: String?): String? {
        if (preferred != null && links[preferred]?.ready == true) return preferred
        if (room.isNullOrBlank()) return null
        return links.values.firstOrNull { it.ready && it.rooms.contains(room) }?.peerId
    }

    /** Ready peers in a room — group chats fan out to all of them. */
    fun peersInRoom(room: String): List<String> =
        links.values.filter { it.ready && it.rooms.contains(room) }.map { it.peerId }

    fun nameOf(peerId: String): String? =
        links[peerId]?.verifiedProfile?.optString("name")?.ifBlank { null }

    fun isReady(peerId: String): Boolean = links[peerId]?.ready == true

    /** STUN + configured TURN, shared by data links and call media. */
    fun iceServers(): List<PeerConnection.IceServer> {
        // Domestic STUN first: Google STUN is unreliable from mainland China.
        val ice = listOf(
            "stun:stun.miwifi.com:3478",
            "stun:stun.chat.bilibili.com:3478",
            "stun:stun.douyucdn.cn:18000",
            "stun:stun.cloudflare.com:3478",
            "stun:stun.l.google.com:19302",
            "stun:stun1.l.google.com:19302"
        ).map { PeerConnection.IceServer.builder(it).createIceServer() }.toMutableList()
        turnUrl.split(',').map { it.trim() }.filter { it.isNotBlank() }.forEach { url ->
            ice += PeerConnection.IceServer.builder(url)
                .setUsername(turnUser)
                .setPassword(turnPass)
                .createIceServer()
        }
        return ice
    }

    /** Send a call signalling frame over the encrypted `monet-data` channel. False when the link is not ready. */
    fun sendCall(peerId: String, payload: JSONObject): Boolean {
        val link = links[peerId] ?: return false
        if (!link.ready) return false
        link.sendJson(payload)
        return true
    }

    fun sendImage(
        peerId: String,
        room: String,
        name: String,
        mime: String,
        bytes: ByteArray,
        width: Int,
        height: Int,
        msgId: String = java.util.UUID.randomUUID().toString(),
        chatType: String = "dm"
    ): String? {
        val link = links[peerId] ?: return null
        if (!link.fileReady) return null
        val ts = System.currentTimeMillis()
        val meta = JSONObject().apply {
            put("name", name)
            put("mime", mime)
            put("size", bytes.size)
            put("kind", "image")
            put("width", width)
            put("height", height)
        }
        val msg = JSONObject().apply {
            put("id", msgId)
            put("ts", ts)
            put("type", "image")
            put("text", "")
            put("from", identity.id)
            put("fromName", identity.name)
            put("meta", meta)
        }
        link.sendJson(JSONObject().apply {
            put("t", "msg")
            put("msg", msg)
            put("room", room)
            put("chatType", chatType)
        })
        link.sendFile(
            JSONObject().apply {
                put("t", "file-start")
                put("transferId", "${msgId.takeLast(10)}-${identity.id.take(4)}")
                put("msgId", msgId)
                put("chatId", "dm:$peerId")
                put("room", room)
                put("chatType", chatType)
                put("name", name)
                put("size", bytes.size)
                put("mime", mime)
                put("kind", "image")
                put("width", width)
                put("height", height)
                put("ts", ts)
                put("total", (bytes.size + FILE_CHUNK - 1) / FILE_CHUNK)
                put("chunkSize", FILE_CHUNK)
            },
            bytes
        )
        return msgId
    }

    /**
     * File payload. With [requiresAccept] the peer only receives the card and must answer
     * `{t:'file-request'}` before any bytes move — the same manual-accept rule the web client
     * applies to files and oversized images.
     */
    fun sendFile(
        peerId: String,
        room: String,
        name: String,
        mime: String,
        bytes: ByteArray,
        msgId: String = java.util.UUID.randomUUID().toString(),
        requiresAccept: Boolean = false,
        note: String? = null,
        chatType: String = "dm"
    ): String? {
        val link = links[peerId] ?: return null
        val ts = System.currentTimeMillis()
        val meta = JSONObject().apply {
            put("name", name)
            put("mime", mime)
            put("size", bytes.size)
            put("kind", "file")
            if (requiresAccept) put("requiresAccept", true)
            if (note != null) put("note", note)
        }
        val start = JSONObject().apply {
            put("t", "file-start")
            put("transferId", "${msgId.takeLast(10)}-${identity.id.take(4)}")
            put("msgId", msgId)
            put("chatId", "dm:$peerId")
            put("room", room)
            put("chatType", chatType)
            put("name", name)
            put("size", bytes.size)
            put("mime", mime)
            put("kind", "file")
            put("ts", ts)
            put("total", (bytes.size + FILE_CHUNK - 1) / FILE_CHUNK)
            put("chunkSize", FILE_CHUNK)
        }
        if (!link.fileReady) {
            // Channel still opening: keep the payload and flush it as soon as both channels are up,
            // so a send right after "peer ready" is not lost.
            link.holdOutgoing(msgId, start, bytes, autoFlush = true)
            return msgId
        }
        link.sendJson(JSONObject().apply {
            put("t", "msg")
            put("msg", JSONObject().apply {
                put("id", msgId)
                put("ts", ts)
                put("type", "file")
                put("text", "")
                put("from", identity.id)
                put("fromName", identity.name)
                put("meta", meta)
            })
            put("room", room)
            put("chatType", chatType)
        })
        if (requiresAccept) {
            link.holdOutgoing(msgId, start, bytes)
            return msgId
        }
        link.sendFile(start, bytes)
        return msgId
    }

    /** Voice note: same frame protocol as files, `kind=voice` and auto-received like the web client. */
    fun sendVoice(
        peerId: String,
        room: String,
        msgId: String,
        name: String,
        mime: String,
        bytes: ByteArray,
        durationSec: Int,
        chatType: String = "dm"
    ): Boolean {
        val link = links[peerId] ?: return false
        if (!link.fileReady) return false
        val ts = System.currentTimeMillis()
        val meta = JSONObject().apply {
            put("name", name)
            put("mime", mime)
            put("size", bytes.size)
            put("kind", "voice")
            put("duration", durationSec)
        }
        link.sendJson(JSONObject().apply {
            put("t", "msg")
            put("msg", JSONObject().apply {
                put("id", msgId)
                put("ts", ts)
                put("type", "voice")
                put("text", "")
                put("from", identity.id)
            put("fromName", identity.name)
                put("meta", meta)
            })
            put("room", room)
            put("chatType", chatType)
        })
        val ok = link.ready
        link.sendFile(
            JSONObject().apply {
                put("t", "file-start")
                put("transferId", "${msgId.takeLast(10)}-${identity.id.take(4)}")
                put("msgId", msgId)
                put("chatId", "dm:$peerId")
                put("room", room)
                put("chatType", chatType)
                put("name", name)
                put("size", bytes.size)
                put("mime", mime)
                put("kind", "voice")
                put("duration", durationSec)
                put("ts", ts)
                put("total", (bytes.size + FILE_CHUNK - 1) / FILE_CHUNK)
                put("chunkSize", FILE_CHUNK)
            },
            bytes
        )
        return ok
    }

    /** Ask the 1.x web sender to start a file it is holding for explicit accept. */
    fun requestFile(peerId: String, msgId: String): Boolean {
        val link = links[peerId] ?: return false
        if (!link.ready) return false
        link.sendJson(JSONObject().apply {
            put("t", "file-request")
            put("msgId", msgId)
        })
        return true
    }

    /** Send an arbitrary control frame ({t:'reaction'|'edit'|'delete'|'pin'|'read'|'typing'}) to a peer. */
    fun sendControl(peerId: String, payload: JSONObject): Boolean {
        val link = links[peerId] ?: return false
        link.sendJson(payload)
        return link.ready
    }

    /** Signed hello profile for [peerId], if a link has completed the handshake. */
    fun profileOf(peerId: String): JSONObject? = links[peerId]?.verifiedProfile

    fun sendText(
        peerId: String,
        room: String,
        text: String,
        msgId: String = java.util.UUID.randomUUID().toString(),
        reply: JSONObject? = null,
        chatType: String = "dm"
    ): Boolean {
        val msg = JSONObject().apply {
            put("id", msgId)
            put("ts", System.currentTimeMillis())
            put("from", identity.id)
            put("type", "text")
            put("text", text)
            put("fromName", identity.name)
            if (reply != null) put("replyTo", reply)
        }
        val payload = JSONObject().apply {
            put("t", "msg")
            put("msg", msg)
            put("room", room)
            put("chatType", chatType)
        }
        val link = links[peerId] ?: return false
        link.sendJson(payload)
        return link.ready
    }

    private fun ensureLink(peer: JSONObject, room: String): PeerLink {
        val peerId = peer.getString("id")
        val existing = links[peerId]
        if (existing != null && !existing.isClosed) {
            // A second peer-joined (or a room rejoin) must not tear down a handshake in flight.
            existing.addRoom(room)
            return existing
        }
        if (existing != null) links.remove(peerId)
        val link = PeerLink(peer, room)
        links[peerId] = link
        link.start()
        return link
    }

    fun shutdown() {
        links.values.forEach { it.close() }
        links.clear()
        factory.dispose()
    }

    inner class PeerLink(private var peer: JSONObject, firstRoom: String) {
        var peerId: String = peer.getString("id")
            private set
        var serverless: Boolean = false
        var serverlessCodeCallback: ((String) -> Unit)? = null
        private var serverlessCodeSent = false

        fun adoptPeer(profile: JSONObject) {
            peer = profile
            peerId = profile.getString("id")
            peerName = profile.optString("name", peerName)
        }

        fun startServerlessOffer() {
            initiator = true
            start()
        }

        fun startServerlessAnswer() {
            initiator = false
            start()
        }

        /** Emit the serverless code once ICE gathering completes (or on timeout). */
        private fun emitServerlessCode(kind: String) {
            if (serverlessCodeSent) return
            val desc = pc?.localDescription ?: return
            serverlessCodeSent = true
            val code = ServerlessCodec.encode(
                kind, desc.type.canonicalForm(), desc.description,
                JSONObject(identity.publicJson())
            )
            mainHandler.post { serverlessCodeCallback?.invoke(code) }
        }

        private fun scheduleServerlessCode(kind: String) {
            mainHandler.postDelayed({ emitServerlessCode(kind) }, 8000)
        }
        val rooms = mutableSetOf(firstRoom)
        private var initiator = identity.id < peerId
        private var pc: PeerConnection? = null
        private var channel: DataChannel? = null
        private var fileChannel: DataChannel? = null
        private var key: ByteArray? = null
        private var staticKey: ByteArray? = null
        private var ephemeral: MonetCrypto.Ephemeral? = null
        private var remoteSet = false
        private val pendingCandidates = mutableListOf<IceCandidate>()
        private val queue = ArrayDeque<JSONObject>()
        private val incoming = HashMap<String, IncomingFile>()
        /** Bytes kept back for peers that must tap 接收 first (msgId -> start frame + payload). */
        private val outgoing = HashMap<String, Triple<JSONObject, ByteArray, Boolean>>()

        /**
         * Queues an outgoing transfer until the peer answers `file-request` ([autoFlush] false) or
         * until the file channel finishes opening ([autoFlush] true).
         */
        fun holdOutgoing(msgId: String, start: JSONObject, bytes: ByteArray, autoFlush: Boolean = false) {
            if (outgoing.size > 24) outgoing.remove(outgoing.keys.first())
            outgoing[msgId] = Triple(start, bytes, autoFlush)
        }

        /** Flushes transfers that were only waiting for the file channel to open. */
        fun flushPendingFiles() {
            val readyIds = outgoing.filterValues { it.third }.keys.toList()
            for (mid in readyIds) {
                val (start, bytes, _) = outgoing.remove(mid) ?: continue
                sendFile(start, bytes)
                Log.d("MonetPeer", "flushed pending file msg=$mid ${bytes.size}B")
            }
        }
        @Volatile var ready = false
        /** True when the `monet-file` DataChannel is open — file sends are dropped otherwise. */
        val fileReady: Boolean get() = ready && fileChannel?.state() == DataChannel.State.OPEN
        private var announced = false
        private var reconnectAttempts = 0
        private var reconnectRunnable: Runnable? = null
        private val mainHandler = Handler(Looper.getMainLooper())
        private var peerName = peer.optString("name", "对方")
        /** Signed profile from the last verified hello — backs the profile card. */
        @Volatile var verifiedProfile: JSONObject? = null

        /** Re-creates the transport after a failure while the peer is still in a known room. Keeps key/queue. */
        private fun scheduleReconnect(reason: String) {
            if (serverless) return
            if (reconnectRunnable != null || closed) return
            if (links[peerId] !== this) return
            if (rooms.isEmpty()) return
            val delay = (3000L shl reconnectAttempts.coerceAtMost(4)).coerceAtMost(60000L)
            reconnectAttempts++
            Log.d("MonetPeer", "reconnect in ${delay}ms ($reason) attempts=$reconnectAttempts peer=$peerId")
            onStatus("P2P 连接中断，${delay / 1000} 秒后重连")
            reconnectRunnable = Runnable {
                reconnectRunnable = null
                if (closed || links[peerId] !== this || ready) return@Runnable
                restart(asInitiator = true)
            }.also { mainHandler.postDelayed(it, delay) }
        }

        private fun restart(asInitiator: Boolean) {
            close()
            closed = false
            initiator = asInitiator
            remoteSet = false
            announced = false
            pendingCandidates.clear()
            incoming.clear()
            start()
        }

        private var closed = false

        val isClosed: Boolean get() = closed

        fun addRoom(room: String) {
            rooms.add(room)
        }

        fun start() {
            if (pc != null) return
            Log.d("MonetPeer", "start peer=$peerId initiator=$initiator")
            val ice = ArrayList(iceServers())
            val config = PeerConnection.RTCConfiguration(ice).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            }
            pc = factory.createPeerConnection(config, observer)
            if (initiator) {
                channel = pc?.createDataChannel("monet-data", DataChannel.Init().apply { ordered = true })
                fileChannel = pc?.createDataChannel("monet-file", DataChannel.Init().apply { ordered = true })
                channel?.registerObserver(channelObserver)
                fileChannel?.registerObserver(fileObserver)
                createOffer()
            }
        }

        private val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                Log.d("MonetPeer", "ice $state peer=$peerId")
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> { onStatus("P2P 直连"); reconnectAttempts = 0 }
                    PeerConnection.IceConnectionState.FAILED -> { onStatus("P2P 连接中断"); scheduleReconnect("ice-failed") }
                    PeerConnection.IceConnectionState.DISCONNECTED -> onStatus("P2P 连接中断")
                    else -> Unit
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                if (serverless && state == PeerConnection.IceGatheringState.COMPLETE) {
                    emitServerlessCode(if (initiator) "offer" else "answer")
                }
            }
            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate ?: return
                if (serverless) return
                signal.sendSignal(peerId, rooms.first(), JSONObject().apply {
                    put("kind", "candidate")
                    put("candidate", JSONObject().apply {
                        put("candidate", candidate.sdp)
                        put("sdpMid", candidate.sdpMid)
                        put("sdpMLineIndex", candidate.sdpMLineIndex)
                    })
                })
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(dc: DataChannel?) {
                if (dc == null) return
                Log.d("MonetPeer", "datachannel ${dc.label()} peer=$peerId")
                if (dc.label() == "monet-data") {
                    channel = dc
                    dc.registerObserver(channelObserver)
                } else if (dc.label() == "monet-file") {
                    fileChannel = dc
                    dc.registerObserver(fileObserver)
                }
            }
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) = Unit
        }

        private val channelObserver = object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() {
                Log.d("MonetPeer", "data state=${channel?.state()} peer=$peerId")
                if (channel?.state() == DataChannel.State.OPEN) onOpen()
                else if (ready) { ready = false; if (channel?.state() == DataChannel.State.CLOSED) scheduleReconnect("closed") }
            }
            override fun onMessage(buffer: DataChannel.Buffer) = onFrame(buffer)
        }

        private val fileObserver = object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() {
                Log.d("MonetPeer", "file state=${fileChannel?.state()} peer=$peerId")
                if (fileChannel?.state() == DataChannel.State.OPEN) mainHandler.post { flushPendingFiles() }
            }
            override fun onMessage(buffer: DataChannel.Buffer) = onFrame(buffer)
        }

        private fun onOpen() {
            Log.d("MonetPeer", "channel open peer=$peerId")
            if (staticKey == null) {
                staticKey = runCatching {
                    MonetCrypto.deriveSessionKey(
                        identity, peerId, peer.getString("ecdhPub")
                    )
                }.getOrElse {
                    onStatus("密钥协商失败")
                    return
                }
            }
            key = staticKey
            // fs1: throwaway ECDH keypair; public half rides inside the
            // static-key-encrypted hello (forward secrecy, see Crypto.kt).
            ephemeral = runCatching { MonetCrypto.createEphemeral() }.getOrNull()
            sendJson(JSONObject().apply {
                put("t", "hello")
                put("profile", JSONObject(identity.publicJson()))
                put("rooms", org.json.JSONArray(rooms.toList()))
                put("caps", org.json.JSONArray(listOf("text", "file", "voice", "call", "reaction", "edit", "receipt", "fs1")))
                ephemeral?.let { put("eph", it.pub) }
                put("ts", System.currentTimeMillis())
            }, force = true)
            Log.d("MonetPeer", "hello sent peer=$peerId")
        }

        private fun onFrame(buffer: DataChannel.Buffer) {
            Log.d("MonetPeer", "frame in ${buffer.data.remaining()} peer=$peerId state=${channel?.state()}")
            val bytes = ByteArray(buffer.data.remaining())
            buffer.data.get(bytes)
            if (bytes.isEmpty()) return
            when (bytes[0].toInt()) {
                1 -> {
                    if (bytes.size < 14) return
                    val iv = bytes.copyOfRange(1, 13)
                    val body = bytes.copyOfRange(13, bytes.size)
                    if (key == null) {
                        // Passive side: hello can arrive before our onOpen.
                        staticKey = runCatching {
                            MonetCrypto.deriveSessionKey(identity, peerId, peer.getString("ecdhPub"))
                        }.getOrNull() ?: return
                        key = staticKey
                    }
                    val plain = runCatching {
                        MonetCrypto.decrypt(key!!, iv, body)
                    }.recoverCatching {
                        // Frames sent before the fs1 switch use the static key.
                        MonetCrypto.decrypt(staticKey ?: throw it, iv, body)
                    }.onFailure { Log.e("MonetPeer", "decrypt failed", it) }.getOrNull() ?: return
                    val obj = runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() ?: return
                    if (obj.optString("t") == "file-start") {
                        val tid = obj.optString("transferId")
                        if (tid.isNotBlank()) {
                            val size = obj.optLong("size")
                            val declared = obj.optInt("total")
                            val total = when {
                                declared > 0 -> declared
                                size > 0 -> ((size + FILE_CHUNK - 1) / FILE_CHUNK).toInt()
                                else -> 1
                            }
                            incoming[tid] = IncomingFile(
                                msgId = obj.optString("msgId"),
                                total = total,
                                mime = obj.optString("mime", "application/octet-stream"),
                                name = obj.optString("name", "file"),
                                room = obj.optString("room", rooms.firstOrNull().orEmpty()),
                                kind = obj.optString("kind", "file")
                            )
                        }
                        return
                    }
                    if (obj.optString("t") == "file-end") {
                        val tid = obj.optString("transferId")
                        val t = incoming.remove(tid) ?: return
                        if (t.chunks.any { it == null }) return
                        val size = t.chunks.sumOf { it?.size ?: 0 }
                        val out = ByteArray(size)
                        var p = 0
                        for (c in t.chunks) { val b = c ?: return; System.arraycopy(b, 0, out, p, b.size); p += b.size }
                        onFile(peerId, peerName, t, out)
                        return
                    }
                    if (obj.optString("t") == "hello") {
                        val profile = obj.optJSONObject("profile") ?: return
                        val verified = MonetCrypto.verifyProfile(profile)
                        Log.d("MonetPeer", "verify profile=$verified idMatch=${profile.optString("id") == peerId} ecdhMatch=${profile.optString("ecdhPub") == peer.optString("ecdhPub")}")
                        if (!verified) {
                            onStatus("对端身份签名校验失败")
                            return
                        }
                        if (profile.optString("ecdhPub") != peer.optString("ecdhPub")) {
                            onStatus("对端密钥与信令不一致")
                            return
                        }
                        val peerEph = obj.optString("eph")
                        val myEph = ephemeral
                        if (peerEph.isNotBlank() && myEph != null) {
                            key = runCatching {
                                MonetCrypto.deriveEphemeralKey(
                                    identity, peerId, peer.getString("ecdhPub"), myEph, peerEph
                                )
                            }.getOrNull() ?: staticKey
                        }
                        peerName = profile.optString("name", peerName)
                        verifiedProfile = profile
                        ready = true
                        Log.d("MonetPeer", "hello verified peer=$peerId name=$peerName")
                        if (!announced) {
                            announced = true
                            onPeerReady(peerId, peerName, rooms.first())
                        }
                        while (queue.isNotEmpty()) sendJson(queue.removeFirst())
                        // Anything queued while the file channel was still opening goes out now.
                        mainHandler.post { flushPendingFiles() }
                    } else if (obj.optString("t") == "file-request") {
                        // Peer tapped 接收: release the bytes we kept when the card was queued.
                        val mid = obj.optString("msgId")
                        val held = outgoing.remove(mid)
                        if (held != null) {
                            Log.d("MonetPeer", "file-request served msg=$mid")
                            sendFile(held.first, held.second)
                            onFileServed(peerId, mid)
                        } else {
                            sendJson(JSONObject().apply {
                                put("t", "file-error")
                                put("msgId", mid)
                                put("reason", "源文件已失效，请让对方重新发送")
                            })
                        }
                    } else if (obj.optString("t") == "file-cancel") {
                        incoming.remove(obj.optString("transferId"))
                        if (ready) onMessage(peerId, peerName, obj.optString("room", rooms.first()), obj)
                    } else if (ready) {
                        Log.d("MonetPeer", "frame type=${obj.optString("t")} peer=$peerId")
                        onMessage(peerId, peerName, obj.optString("room", rooms.first()), obj)
                    }
                }
                2 -> {
                    if (bytes.size < 20) return
                    val tidLen = ((bytes[1].toInt() and 255) shl 8) or (bytes[2].toInt() and 255)
                    if (bytes.size < 3 + tidLen + 16) return
                    val tid = String(bytes, 3, tidLen, Charsets.UTF_8)
                    var o = 3 + tidLen
                    val index = ((bytes[o].toInt() and 255) shl 24) or
                        ((bytes[o + 1].toInt() and 255) shl 16) or
                        ((bytes[o + 2].toInt() and 255) shl 8) or
                        (bytes[o + 3].toInt() and 255)
                    o += 4
                    val iv = bytes.copyOfRange(o, o + 12)
                    val ct = bytes.copyOfRange(o + 12, bytes.size)
                    val t = incoming[tid] ?: return
                    if (index !in t.chunks.indices || t.chunks[index] != null) return
                    val plain = runCatching { MonetCrypto.decrypt(key ?: return, iv, ct) }
                        .recoverCatching { MonetCrypto.decrypt(staticKey ?: throw it, iv, ct) }
                        .getOrNull() ?: return
                    t.chunks[index] = plain
                }
            }
        }

        fun sendJson(obj: JSONObject, force: Boolean = false) {
            Log.d("MonetPeer", "send t=${obj.optString("t")} force=$force ready=$ready ch=${channel?.state()} peer=$peerId")
            if (!force && (!ready || key == null || channel?.state() != DataChannel.State.OPEN)) {
                ready = false
                if (queue.size < 200) queue.addLast(obj)
                return
            }
            val k = key ?: return
            val (iv, ct) = MonetCrypto.encrypt(k, obj.toString().toByteArray(Charsets.UTF_8))
            val frame = ByteArray(1 + 12 + ct.size)
            frame[0] = 1
            System.arraycopy(iv, 0, frame, 1, 12)
            System.arraycopy(ct, 0, frame, 13, ct.size)
            channel?.send(DataChannel.Buffer(ByteBuffer.wrap(frame), true))
        }

        @Synchronized
        fun sendFile(start: JSONObject, bytes: ByteArray) {
            val k = key ?: return
            val dc = fileChannel ?: return
            if (dc.state() != DataChannel.State.OPEN) return
            Thread {
                runCatching {
                    sendJsonOn(dc, start)
                    val total = (bytes.size + FILE_CHUNK - 1) / FILE_CHUNK
                    val tidBytes = start.getString("transferId").toByteArray(Charsets.UTF_8)
                    for (i in 0 until total) {
                        val from = i * FILE_CHUNK
                        val to = minOf(bytes.size, from + FILE_CHUNK)
                        val chunk = bytes.copyOfRange(from, to)
                        val (iv, ct) = MonetCrypto.encrypt(k, chunk)
                        val frame = ByteArray(1 + 2 + tidBytes.size + 4 + 12 + ct.size)
                        frame[0] = 2
                        frame[1] = ((tidBytes.size shr 8) and 255).toByte()
                        frame[2] = (tidBytes.size and 255).toByte()
                        System.arraycopy(tidBytes, 0, frame, 3, tidBytes.size)
                        var o = 3 + tidBytes.size
                        frame[o] = ((i ushr 24) and 255).toByte()
                        frame[o + 1] = ((i ushr 16) and 255).toByte()
                        frame[o + 2] = ((i ushr 8) and 255).toByte()
                        frame[o + 3] = (i and 255).toByte()
                        o += 4
                        System.arraycopy(iv, 0, frame, o, 12)
                        System.arraycopy(ct, 0, frame, o + 12, ct.size)
                        dc.send(DataChannel.Buffer(ByteBuffer.wrap(frame), true))
                        while (dc.bufferedAmount() > 2 * 1024 * 1024) Thread.sleep(40)
                    }
                    sendJsonOn(dc, JSONObject().apply {
                        put("t", "file-end")
                        put("transferId", start.getString("transferId"))
                        put("msgId", start.getString("msgId"))
                        put("chatId", start.getString("chatId"))
                        put("total", total)
                    })
                }
            }.start()
        }

        private fun sendJsonOn(dc: DataChannel, obj: JSONObject) {
            val k = key ?: return
            val (iv, ct) = MonetCrypto.encrypt(k, obj.toString().toByteArray(Charsets.UTF_8))
            val frame = ByteArray(1 + 12 + ct.size)
            frame[0] = 1
            System.arraycopy(iv, 0, frame, 1, 12)
            System.arraycopy(ct, 0, frame, 13, ct.size)
            dc.send(DataChannel.Buffer(ByteBuffer.wrap(frame), true))
        }

        private fun createOffer() {
            val constraints = MediaConstraints()
            pc?.createOffer(object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription?) {
                    sdp ?: return
                    pc?.setLocalDescription(SimpleSdpObserver(), sdp)
                    if (serverless) {
                        scheduleServerlessCode("offer")
                        return
                    }
                    val sent = signal.sendSignal(peerId, rooms.first(), JSONObject().apply {
                        put("kind", "description")
                        put("description", JSONObject().apply {
                            put("type", "offer")
                            put("sdp", sdp.description)
                        })
                    })
                    // The server rejects signals to peers it does not see online (e.g. the peer's own
                    // session is mid-reconnect). Retry with backoff instead of leaving the link half-open.
                    if (!sent && !ready) scheduleReconnect("offer-not-delivered")
                }
                override fun onSetSuccess() = Unit
                override fun onCreateFailure(error: String?) = onStatus("创建 Offer 失败: $error")
                override fun onSetFailure(error: String?) = Unit
            }, constraints)
        }

        fun setRemote(type: String, sdp: String) {
            val t = if (type == "offer") SessionDescription.Type.OFFER else SessionDescription.Type.ANSWER
            val desc = SessionDescription(t, sdp)
            // Offer/answer glare: we already made an offer but the peer sent one too. Roll over to the
            // passive role so the remote offer can be applied (the Web client answers any offer we send later).
            if (t == SessionDescription.Type.OFFER && !remoteSet &&
                pc?.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER
            ) {
                Log.d("MonetPeer", "glare: switching to passive role peer=$peerId")
                close()
                closed = false
                initiator = false
                remoteSet = false
                announced = false
                pendingCandidates.clear()
                start()
            }
            val target = pc ?: return
            target.setRemoteDescription(object : SdpObserver {
                override fun onCreateSuccess(p0: SessionDescription?) = Unit
                override fun onSetSuccess() {
                    remoteSet = true
                    while (pendingCandidates.isNotEmpty()) {
                        target.addIceCandidate(pendingCandidates.removeAt(0))
                    }
                    if (t == SessionDescription.Type.OFFER) {
                        target.createAnswer(object : SdpObserver {
                            override fun onCreateSuccess(answer: SessionDescription?) {
                                answer ?: return
                                target.setLocalDescription(SimpleSdpObserver(), answer)
                                if (serverless) {
                                    scheduleServerlessCode("answer")
                                    return
                                }
                                signal.sendSignal(peerId, rooms.first(), JSONObject().apply {
                                    put("kind", "description")
                                    put("description", JSONObject().apply {
                                        put("type", "answer")
                                        put("sdp", answer.description)
                                    })
                                })
                            }
                            override fun onSetSuccess() = Unit
                            override fun onCreateFailure(error: String?) = onStatus("创建 Answer 失败: $error")
                            override fun onSetFailure(error: String?) = Unit
                        }, MediaConstraints())
                    }
                }
                override fun onCreateFailure(error: String?) = Unit
                override fun onSetFailure(error: String?) = onStatus("设置远端描述失败: $error")
            }, desc)
        }

        fun addCandidate(mid: String, index: Int, sdp: String) {
            val candidate = IceCandidate(mid, index, sdp)
            if (remoteSet) pc?.addIceCandidate(candidate) else pendingCandidates.add(candidate)
        }

        fun close() {
            closed = true
            ready = false
            key = null
            staticKey = null
            ephemeral = null
            reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
            reconnectRunnable = null
            channel?.close()
            fileChannel?.close()
            channel = null
            fileChannel = null
            pc?.close()
            pc = null
        }
    }

    private class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }
}






