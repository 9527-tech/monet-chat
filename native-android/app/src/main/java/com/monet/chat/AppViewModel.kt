package com.monet.chat

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

const val DEFAULT_SERVER = "https://monet-chat.tailb40225.ts.net"

data class Invite(
    val code: String,
    val link: String,
    val server: String
)

data class AppUiState(
    val ready: Boolean = false,
    val identity: Identity? = null,
    val chats: List<Chat> = emptyList(),
    val activeId: String? = null,
    val messages: List<Message> = emptyList(),
    val friendsMode: Boolean = false,
    val settingsOpen: Boolean = false,
    val invite: Invite? = null,
    val inviteBusy: Boolean = false,
    val inviteError: String? = null,
    val joinOpen: Boolean = false,
    val joinBusy: Boolean = false,
    val serverUrl: String = DEFAULT_SERVER,
    val turnUrl: String = "",
    val turnUser: String = "",
    val turnPass: String = "",
    val keepAlive: Boolean = true,
    val networkStatus: String = "未连接",
    val toast: String? = null,
    val recording: Boolean = false,
    val recSeconds: Int = 0,
    val playingId: String? = null,
    val call: CallState? = null
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val db = ChatDb(app)
    private val prefs = app.getSharedPreferences("monet_settings", Context.MODE_PRIVATE)
    private var signaling: SignalingClient? = null
    private var peers: PeerManager? = null
    private var networkStarting = false

    var state by androidx.compose.runtime.mutableStateOf(AppUiState())
        private set

    /** Video tracks for the active call; read directly by the call screen (not part of [AppUiState]). */
    var localVideoTrack by androidx.compose.runtime.mutableStateOf<org.webrtc.VideoTrack?>(null)
        private set
    var remoteVideoTrack by androidx.compose.runtime.mutableStateOf<org.webrtc.VideoTrack?>(null)
        private set
    var callEglContext by androidx.compose.runtime.mutableStateOf<org.webrtc.EglBase.Context?>(null)
        private set
    private var callEngine: CallEngine? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val identity = IdentityStore.load(app)
            val server = prefs.getString("serverUrl", DEFAULT_SERVER) ?: DEFAULT_SERVER
            val turnUrl = prefs.getString("turnUrl", "") ?: ""
            val turnUser = prefs.getString("turnUser", "") ?: ""
            val turnPass = prefs.getString("turnPass", "") ?: ""
            if (identity != null) db.seedWelcome(identity)
            withContext(Dispatchers.Main) {
                state = state.copy(
                    ready = true,
                    identity = identity,
                    chats = db.chats(),
                    serverUrl = server,
                    turnUrl = turnUrl,
                    turnUser = turnUser,
                    turnPass = turnPass
                )
            }
            val keep = prefs.getBoolean("keepAlive", true)
            withContext(Dispatchers.Main) { state = state.copy(keepAlive = keep) }
            if (keep) KeepAliveService.start(app)
            identity?.let { launchNetwork(it, server, turnUrl, turnUser, turnPass) }
        }
    }

    fun createIdentity(name: String, bio: String, server: String) {
        val clean = name.trim().ifBlank { "我" }
        viewModelScope.launch(Dispatchers.IO) {
            val identity = IdentityStore.create(getApplication(), clean, bio.trim())
            prefs.edit().putString("serverUrl", normalizeServer(server)).apply()
            db.seedWelcome(identity)
            withContext(Dispatchers.Main) {
                state = state.copy(
                    ready = true,
                    identity = identity,
                    chats = db.chats(),
                    serverUrl = normalizeServer(server)
                )
            }
            launchNetwork(
                identity,
                normalizeServer(server),
                prefs.getString("turnUrl", "") ?: "",
                prefs.getString("turnUser", "") ?: "",
                prefs.getString("turnPass", "") ?: ""
            )
        }
    }

    fun setListMode(friends: Boolean) {
        state = state.copy(friendsMode = friends, activeId = null, messages = emptyList())
    }

    fun openChat(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.markerRead(id)
            var messages = db.messages(id)
            if (messages.isEmpty() && id.startsWith("dm:") && db.chat(id)?.peerId != null) {
                db.insertMessage(
                    Message(
                        id = UUID.randomUUID().toString(),
                        chatId = id,
                        ts = System.currentTimeMillis(),
                        fromMe = true,
                        type = "system",
                        text = "端到端加密通道已建立"
                    )
                )
                messages = db.messages(id)
            }
            val chats = db.chats()
            withContext(Dispatchers.Main) {
                state = state.copy(activeId = id, messages = messages, chats = chats)
            }
        }
    }

    fun closeChat() {
        state = state.copy(activeId = null, messages = emptyList())
    }

    fun send(text: String) {
        val clean = text.trim()
        val chatId = state.activeId ?: return
        if (clean.isEmpty()) return
        val chat = state.chats.firstOrNull { it.id == chatId }
        viewModelScope.launch(Dispatchers.IO) {
            val msg = Message(
                id = UUID.randomUUID().toString(),
                chatId = chatId,
                ts = System.currentTimeMillis(),
                fromMe = true,
                type = "text",
                text = clean,
                sender = state.identity?.name.orEmpty()
            )
            val target = chat?.let { peers?.targetPeer(it.peerId, it.room) }
            val delivered = target?.let { peers?.sendText(it, chat.room.orEmpty(), clean, msg.id) } ?: false
            val stored = if (delivered || chat?.peerId == null) msg
            else msg.copy(status = "queued")
            db.insertMessage(stored)
            val messages = db.messages(chatId)
            val chats = db.chats()
            withContext(Dispatchers.Main) {
                state = state.copy(messages = messages, chats = chats)
            }
        }
    }

    fun sendImage(uri: Uri) {
        val chatId = state.activeId ?: return
        val chat = state.chats.firstOrNull { it.id == chatId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = getApplication<Application>().contentResolver
            val mime = resolver.getType(uri) ?: "image/jpeg"
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return@launch
            if (bytes.size > 30 * 1024 * 1024) return@launch
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            val ext = when (mime) { "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg" }
            val dir = File(getApplication<Application>().filesDir, "images").apply { mkdirs() }
            val id = UUID.randomUUID().toString()
            val file = File(dir, "$id.$ext")
            file.writeBytes(bytes)
            val msg = Message(
                id = id,
                chatId = chatId,
                ts = System.currentTimeMillis(),
                fromMe = true,
                type = "image",
                text = file.absolutePath,
                sender = state.identity?.name.orEmpty()
            )
            val peerId = peers?.targetPeer(chat.peerId, chat.room)
            val sent = if (peerId != null && peers != null) {
                peers?.sendImage(
                    peerId, chat.room.orEmpty(), "photo.$ext", mime, bytes,
                    maxOf(1, opts.outWidth), maxOf(1, opts.outHeight)
                ) != null
            } else false
            db.insertMessage(if (sent) msg else msg.copy(status = "queued"))
            val messages = db.messages(chatId)
            withContext(Dispatchers.Main) {
                state = state.copy(messages = messages, chats = db.chats())
            }
        }
    }

    fun sendAttachmentBytes(name: String, mime: String, bytes: ByteArray) {
        val chatId = state.activeId ?: return
        val chat = state.chats.firstOrNull { it.id == chatId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (bytes.size > 200 * 1024 * 1024) return@launch
            val dir = File(getApplication<Application>().filesDir, "files").apply { mkdirs() }
            val id = UUID.randomUUID().toString()
            val file = File(dir, id)
            file.writeBytes(bytes)
            val msg = Message(
                id = id,
                chatId = chatId,
                ts = System.currentTimeMillis(),
                fromMe = true,
                type = "file",
                text = FileCard(name, bytes.size.toLong(), mime, "file", file.absolutePath).encode(),
                sender = state.identity?.name.orEmpty()
            )
            val peerId = peers?.targetPeer(chat.peerId, chat.room)
            val sent = if (peerId != null && peers != null) {
                peers?.sendFile(peerId, chat.room.orEmpty(), name, mime, bytes) != null
            } else false
            db.insertMessage(if (sent) msg else msg.copy(status = "queued"))
            val messages = db.messages(chatId)
            withContext(Dispatchers.Main) {
                state = state.copy(messages = messages, chats = db.chats())
            }
        }
    }

    fun sendDocument(uri: Uri) {
        val chatId = state.activeId ?: return
        val chat = state.chats.firstOrNull { it.id == chatId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = getApplication<Application>().contentResolver
            var display = "文件"
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) display = c.getString(0) ?: display
            }
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return@launch
            if (bytes.size > 200 * 1024 * 1024) return@launch
            val dir = File(getApplication<Application>().filesDir, "files").apply { mkdirs() }
            val id = UUID.randomUUID().toString()
            val file = File(dir, id)
            file.writeBytes(bytes)
            val msg = Message(
                id = id,
                chatId = chatId,
                ts = System.currentTimeMillis(),
                fromMe = true,
                type = "file",
                text = FileCard(display, bytes.size.toLong(), mime, "file", file.absolutePath).encode(),
                sender = state.identity?.name.orEmpty()
            )
            val peerId = peers?.targetPeer(chat.peerId, chat.room)
            val sent = if (peerId != null && peers != null) {
                peers?.sendFile(peerId, chat.room.orEmpty(), display, mime, bytes) != null
            } else false
            db.insertMessage(if (sent) msg else msg.copy(status = "queued"))
            val messages = db.messages(chatId)
            withContext(Dispatchers.Main) {
                state = state.copy(messages = messages, chats = db.chats())
            }
        }
    }

    fun openSettings() {
        state = state.copy(settingsOpen = true)
    }

    /* ---------------- voice notes ---------------- */

    private val voiceRecorder = VoiceRecorder(app)
    private val voicePlayer = VoicePlayer()
    private var recTimer: Job? = null

    fun startRecording() {
        if (state.recording) return
        try {
            voiceRecorder.start()
        } catch (e: Exception) {
            state = state.copy(toast = "无法录音：${e.message ?: "未知错误"}")
            return
        }
        state = state.copy(recording = true, recSeconds = 0)
        recTimer = viewModelScope.launch {
            while (true) {
                delay(1000)
                state = state.copy(recSeconds = state.recSeconds + 1)
            }
        }
    }

    fun stopRecording(cancel: Boolean) {
        recTimer?.cancel()
        recTimer = null
        val note = runCatching { voiceRecorder.stop(cancel) }.getOrNull()
        if (state.recording) state = state.copy(recording = false, recSeconds = 0)
        when {
            cancel -> return
            note == null -> state = state.copy(toast = "录音太短，已取消")
            else -> sendVoiceNote(note)
        }
    }

    private fun sendVoiceNote(note: VoiceNote) {
        val chatId = state.activeId ?: return
        val chat = state.chats.firstOrNull { it.id == chatId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = note.file.readBytes()
            val id = UUID.randomUUID().toString()
            val stored = File(note.file.parentFile, "$id.${if (note.mime.contains("webm")) "webm" else "m4a"}")
            note.file.renameTo(stored)
            val name = "语音 ${formatDuration(note.durationSec)}.${if (stored.extension.isBlank()) "webm" else stored.extension}"
            val msg = Message(
                id = id,
                chatId = chatId,
                ts = System.currentTimeMillis(),
                fromMe = true,
                type = "voice",
                text = FileCard(name, bytes.size.toLong(), note.mime, "voice", stored.absolutePath, duration = note.durationSec).encode(),
                sender = state.identity?.name.orEmpty()
            )
            val peerId = peers?.targetPeer(chat.peerId, chat.room)
            val sent = if (peerId != null && peers != null) {
                peers?.sendVoice(peerId, chat.room.orEmpty(), id, name, note.mime, bytes, note.durationSec) == true
            } else false
            db.insertMessage(if (sent) msg else msg.copy(status = "queued"))
            val messages = db.messages(chatId)
            withContext(Dispatchers.Main) {
                state = state.copy(messages = messages, chats = db.chats())
            }
        }
    }

    /** Play / pause a voice bubble. Runs on the main thread; MediaPlayer callbacks update state. */
    fun toggleVoice(msg: Message) {
        val card = msg.fileCard() ?: return
        val path = card.path ?: return
        val wasPlaying = state.playingId == msg.id
        if (wasPlaying) {
            voicePlayer.release()
            state = state.copy(playingId = null)
            return
        }
        voicePlayer.release()
        try {
            voicePlayer.play(path) {
                if (state.playingId == msg.id) state = state.copy(playingId = null)
            }
            state = state.copy(playingId = msg.id)
        } catch (e: Exception) {
            state = state.copy(toast = "无法播放语音：${e.message ?: "未知错误"}")
        }
    }

    fun releaseVoicePlayer() {
        voicePlayer.release()
        if (state.playingId != null) state = state.copy(playingId = null)
    }

    fun closeSettings() {
        state = state.copy(settingsOpen = false)
    }

    fun setKeepAlive(enabled: Boolean) {
        prefs.edit().putBoolean("keepAlive", enabled).apply()
        state = state.copy(keepAlive = enabled)
        if (enabled) KeepAliveService.start(getApplication()) else KeepAliveService.stop(getApplication())
    }

    fun setServer(url: String) {
        val clean = normalizeServer(url)
        if (clean == state.serverUrl) return
        prefs.edit().putString("serverUrl", clean).apply()
        state = state.copy(serverUrl = clean, networkStatus = "正在重连…")
        viewModelScope.launch(Dispatchers.IO) {
            peers?.shutdown()
            signaling?.disconnect()
            peers = null
            signaling = null
            networkStarting = false
            state.identity?.let { launchNetwork(it, clean, state.turnUrl, state.turnUser, state.turnPass) }
        }
    }

    fun setTurn(url: String, user: String, pass: String) {
        val clean = url.trim()
        prefs.edit()
            .putString("turnUrl", clean)
            .putString("turnUser", user.trim())
            .putString("turnPass", pass)
            .apply()
        state = state.copy(
            turnUrl = clean,
            turnUser = user.trim(),
            turnPass = pass,
            networkStatus = "正在重连…"
        )
        viewModelScope.launch(Dispatchers.IO) {
            peers?.shutdown()
            signaling?.disconnect()
            peers = null
            signaling = null
            networkStarting = false
            state.identity?.let { launchNetwork(it, state.serverUrl, clean, user.trim(), pass) }
        }
    }

    fun createInvite() {
        if (state.inviteBusy) return
        state = state.copy(inviteBusy = true, inviteError = null)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val base = normalizeServer(state.serverUrl)
                val conn = URL("$base/api/rooms").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 12000
                conn.readTimeout = 12000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val name = state.identity?.name ?: "我"
                conn.outputStream.use {
                    it.write("{\"kind\":\"dm\",\"name\":\"$name\"}".toByteArray(Charsets.UTF_8))
                }
                val body = if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader().readText()
                } else {
                    throw IllegalStateException("HTTP ${conn.responseCode}")
                }
                conn.disconnect()
                val code = Regex("[DG]-[A-Z0-9]{4}-[A-Z0-9]{4}").find(body)?.value
                    ?: throw IllegalStateException("邀请码解析失败")
                Invite(code = code, link = "$base/?join=$code", server = base)
            }.onSuccess { invite ->
                db.upsertChat(
                    Chat(
                        id = "dm-pending:${invite.code}",
                        type = "dm",
                        name = "对话 ${invite.code}",
                        room = invite.code,
                        lastTs = System.currentTimeMillis(),
                        preview = "分享邀请码，等朋友加入"
                    )
                )
                runCatching { peers?.joinRoom(invite.code) }
                withContext(Dispatchers.Main) {
                    state = state.copy(
                        invite = invite,
                        inviteBusy = false,
                        chats = db.chats()
                    )
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    state = state.copy(
                        inviteBusy = false,
                        inviteError = "无法创建邀请码：${err.message ?: "网络错误"}"
                    )
                }
            }
        }
    }

    fun closeInvite() {
        state = state.copy(invite = null, inviteError = null, inviteBusy = false)
    }

    fun clearToast() {
        state = state.copy(toast = null)
    }

    private fun launchNetwork(
        identity: Identity,
        server: String,
        turnUrl: String = state.turnUrl,
        turnUser: String = state.turnUser,
        turnPass: String = state.turnPass
    ) {
        if (networkStarting) return
        networkStarting = true
        viewModelScope.launch(Dispatchers.IO) {
            val sc = SignalingClient(identity, server) { event, data -> handleSignalEvent(event, data) }
            signaling = sc
            val pm = PeerManager(
                getApplication(),
                identity,
                sc,
                onStatus = { msg ->
                    viewModelScope.launch(Dispatchers.Main) {
                        state = state.copy(networkStatus = msg)
                    }
                },
                onPeerReady = { peerId, name, room ->
                    viewModelScope.launch(Dispatchers.Main) {
                        state = state.copy(networkStatus = "在线 · P2P 直连")
                    }
                    viewModelScope.launch(Dispatchers.IO) { ensurePeerChat(peerId, name, room) }
                    viewModelScope.launch(Dispatchers.IO) { resendQueued(room) }
                },
                onMessage = { peerId, name, room, data ->
                    viewModelScope.launch(Dispatchers.IO) { receiveMessage(peerId, name, room, data) }
                },
                onFile = { peerId, name, file, bytes ->
                    viewModelScope.launch(Dispatchers.IO) {
                        receiveFile(peerId, name, file, bytes)
                    }
                },
                turnUrl = turnUrl,
                turnUser = turnUser,
                turnPass = turnPass
            )
            peers = pm
            runCatching {
                withContext(Dispatchers.Main) { state = state.copy(networkStatus = "正在连接信令…") }
                sc.connect()
                withContext(Dispatchers.Main) { state = state.copy(networkStatus = "在线") }
                val codes = db.chats().mapNotNull { it.room }.distinct()
                for (code in codes) {
                    runCatching { pm.joinRoom(code) }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    state = state.copy(networkStatus = "离线 · ${err.message ?: "无法连接服务器"}")
                }
            }
        }
    }

    private fun handleSignalEvent(event: String, data: JSONObject) {
        val pm = peers ?: return
        when (event) {
            "peer-joined" -> {
                val room = data.optString("room")
                data.optJSONObject("peer")?.let { pm.onPeerJoined(room, it) }
            }
            "signal" -> {
                val from = data.optString("from")
                val room = data.optString("room")
                val payload = data.optJSONObject("data") ?: return
                pm.onSignal(room, from, payload, data.optJSONObject("profile"))
            }
            "peer-left" -> {
                val room = data.optString("room")
                data.optJSONObject("peer")?.optString("id")?.let { pm.onPeerLeft(room, it) }
            }
            "room-closed" -> {
                viewModelScope.launch(Dispatchers.Main) {
                    state = state.copy(networkStatus = "房间已关闭")
                }
            }
        }
    }

    private fun ensurePeerChat(peerId: String, name: String, room: String) {
        val id = "dm:$peerId"
        val old = db.chats().firstOrNull { it.room == room && it.type == "dm" && it.id != id }
        if (old != null) db.remapChat(old.id, id)
        val existing = db.chat(id)
        db.upsertChat(
            Chat(
                id = id,
                type = "dm",
                name = name.ifBlank { existing?.name ?: "朋友" },
                peerId = peerId,
                room = room,
                lastTs = existing?.lastTs ?: System.currentTimeMillis(),
                preview = existing?.preview ?: "已建立端到端加密通道",
                online = true
            )
        )
        if (db.messages(id, 1).isEmpty()) {
            db.insertMessage(
                Message(
                    id = UUID.randomUUID().toString(),
                    chatId = id,
                    ts = System.currentTimeMillis(),
                    fromMe = true,
                    type = "system",
                    text = "端到端加密通道已建立"
                )
            )
        }
        val chats = db.chats()
        viewModelScope.launch(Dispatchers.Main) {
            val active = if (state.activeId == old?.id) id else state.activeId
            state = state.copy(
                chats = chats,
                activeId = active,
                messages = if (active == id) db.messages(id) else state.messages
            )
        }
    }

    /**
     * Re-send messages that were stored as "queued" because the peer link was not ready when the user
     * sent them. Called when a link becomes ready for the room. Keeps the original message ids so the
     * web side can de-duplicate.
     */
    private fun resendQueued(room: String) {
        val pm = peers ?: return
        val chats = db.chats().filter { it.room == room && it.type == "dm" }
        for (chat in chats) {
            val target = pm.targetPeer(chat.peerId, chat.room) ?: continue
            val queued = db.messages(chat.id).filter { it.fromMe && it.status == "queued" }
            for (msg in queued) {
                val ok = when (msg.type) {
                    "text" -> pm.sendText(target, room, msg.text, msg.id)
                    "voice" -> msg.fileCard()?.path?.let { p ->
                        val f = File(p)
                        f.exists() && pm.sendVoice(
                            target, room, msg.id, msg.fileCard()?.name ?: "语音.webm",
                            msg.fileCard()?.mime ?: "audio/webm", f.readBytes(), msg.fileCard()?.duration ?: 0
                        )
                    } ?: false
                    "file" -> msg.fileCard()?.path?.let { p ->
                        val f = File(p)
                        f.exists() && pm.sendFile(
                            target, room, msg.fileCard()?.name ?: f.name, msg.fileCard()?.mime ?: "application/octet-stream",
                            f.readBytes(), msg.id
                        ) != null
                    } ?: false
                    "image" -> runCatching {
                        val f = File(msg.text)
                        if (!f.exists()) return@runCatching false
                        val bytes = f.readBytes()
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        pm.sendImage(
                            target, room, "photo.${f.extension.ifBlank { "jpg" }}",
                            when (f.extension) { "png" -> "image/png"; "webp" -> "image/webp"; else -> "image/jpeg" },
                            bytes, maxOf(1, opts.outWidth), maxOf(1, opts.outHeight), msg.id
                        ) != null
                    }.getOrDefault(false)
                    else -> false
                }
                if (ok) db.insertMessage(msg.copy(status = "sent"))
            }
        }
        viewModelScope.launch(Dispatchers.Main) {
            state = state.copy(
                chats = db.chats(),
                messages = state.activeId?.let { db.messages(it) } ?: state.messages
            )
        }
    }

    private fun receiveMessage(peerId: String, name: String, room: String, payload: JSONObject) {
        val t = payload.optString("t")
        if (t == "call") {
            // The engine is created lazily; an incoming call may be the first call of this process.
            runCatching { engine().handleMessage(peerId, name, payload) }
                .onFailure { Log.w("MonetCall", "call frame ignored from $name: ${it.message}") }
            return
        }
        val chatId = "dm:$peerId"
        if (t == "file-error" || t == "file-cancel") {
            val msgId = payload.optString("msgId")
            val old = db.messages(chatId).firstOrNull { it.id == msgId }
            if (old != null && !old.fromMe) {
                val card = old.fileCard() ?: FileCard("文件")
                db.insertMessage(
                    old.copy(
                        text = card.copy(error = payload.optString("reason", if (t == "file-cancel") "对方取消了发送" else "文件已不可用")).encode(),
                        status = "failed"
                    )
                )
                viewModelScope.launch(Dispatchers.Main) {
                    state = state.copy(
                        messages = if (state.activeId == chatId) db.messages(chatId) else state.messages,
                        chats = db.chats()
                    )
                }
            }
            return
        }
        if (t != "msg") return
        val msg = payload.optJSONObject("msg") ?: return
        ensurePeerChat(peerId, name, room)
        val meta = msg.optJSONObject("meta")
        val type = msg.optString("type", "text")
        var text = msg.optString("text")
        var status = "received"
        if ((type == "file" || type == "voice") && meta != null) {
            // The web sender holds the bytes until we send {t:'file-request'}.
            text = FileCard(
                meta.optString("name", if (type == "voice") "语音" else "文件"),
                meta.optLong("size"),
                meta.optString("mime", "application/octet-stream"),
                meta.optString("kind", type),
                duration = meta.optInt("duration")
            ).encode()
            status = if (meta.optBoolean("requiresAccept")) "waiting" else "downloading"
        } else if (type == "image" && meta != null) {
            text = FileCard(
                meta.optString("name", "图片"),
                meta.optLong("size"),
                meta.optString("mime", "image/jpeg"),
                "image"
            ).encode()
        }
        val existing = db.messages(chatId).firstOrNull { it.id == msg.optString("id") }
        val local = Message(
            id = msg.optString("id", UUID.randomUUID().toString()),
            chatId = chatId,
            ts = msg.optLong("ts", System.currentTimeMillis()),
            fromMe = false,
            type = type,
            text = text,
            sender = msg.optString("fromName", name),
            status = status
        )
        // Keep a finished download if the metadata message arrives after the bytes.
        db.insertMessage(if (existing?.status == "received") existing else local)
        val chats = db.chats()
        viewModelScope.launch(Dispatchers.Main) {
            state = state.copy(
                chats = chats,
                messages = if (state.activeId == chatId) db.messages(chatId) else state.messages
            )
        }
    }

    /** User tapped "接收" on a web-sent file that requires explicit accept. */
    fun acceptIncomingFile(msg: Message) {
        val chatId = msg.chatId
        val chat = db.chat(chatId) ?: return
        val peerId = peers?.targetPeer(chat.peerId, chat.room) ?: run {
            state = state.copy(toast = "对方当前不在线，文件需要双方同时在线"); return
        }
        val ok = peers?.requestFile(peerId, msg.id) == true
        if (!ok) {
            state = state.copy(toast = "对方当前不在线，文件需要双方同时在线")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            db.insertMessage(msg.copy(status = "downloading"))
            withContext(Dispatchers.Main) {
                state = state.copy(messages = if (state.activeId == chatId) db.messages(chatId) else state.messages)
            }
        }
    }

    /** Open a downloaded (or sent) file through FileProvider. */
    fun openFile(msg: Message) {
        val card = msg.fileCard() ?: return
        val path = card.path ?: return
        val file = File(path)
        if (!file.exists()) {
            state = state.copy(toast = "文件已不在本机")
            return
        }
        runCatching {
            val app = getApplication<Application>()
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, card.mime.ifBlank { "*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(intent)
        }.onFailure {
            state = state.copy(toast = "没有能打开此文件的应用")
        }
    }

    private fun receiveFile(peerId: String, name: String, file: IncomingFile, bytes: ByteArray) {
        ensurePeerChat(peerId, name, file.room)
        val chatId = "dm:$peerId"
        val isImage = file.kind == "image" || file.mime.startsWith("image/")
        val isVoice = file.kind == "voice"
        val type = when { isVoice -> "voice"; isImage -> "image"; else -> "file" }
        val safeName = file.name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), "_").ifBlank { "file" }
        val sub = when { isImage -> "images"; isVoice -> "voice"; else -> "files" }
        val dir = File(getApplication<Application>().filesDir, sub).apply { mkdirs() }
        val extFromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(file.mime)
        val ext = when {
            isImage -> when { file.mime.contains("png") -> "png"; file.mime.contains("webp") -> "webp"; file.mime.contains("gif") -> "gif"; else -> "jpg" }
            safeName.contains('.') -> safeName.substringAfterLast('.').lowercase().take(8)
            extFromMime != null -> extFromMime
            else -> "bin"
        }
        val base = safeName.substringBeforeLast('.')
        val target = File(dir, "$base.$ext")
        val out = if (target.exists()) File(dir, "${base}-${file.msgId.take(6)}.$ext") else target
        out.writeBytes(bytes)
        val old = db.messages(chatId).firstOrNull { it.id == file.msgId }
        val card = (old?.fileCard() ?: FileCard(file.name)).copy(
            name = file.name.ifBlank { old?.fileCard()?.name ?: "file" },
            size = bytes.size.toLong(),
            mime = file.mime,
            kind = file.kind
        )
        val msg = old?.copy(type = type, text = card.encode(out.absolutePath), status = "received") ?: Message(
            id = file.msgId.ifBlank { UUID.randomUUID().toString() },
            chatId = chatId,
            ts = System.currentTimeMillis(),
            fromMe = false,
            type = type,
            text = card.encode(out.absolutePath),
            sender = name,
            status = "received"
        )
        db.insertMessage(msg)
        val chats = db.chats()
        viewModelScope.launch(Dispatchers.Main) {
            state = state.copy(
                chats = chats,
                messages = if (state.activeId == chatId) db.messages(chatId) else state.messages
            )
        }
    }

    private fun receiveFile(peerId: String, name: String, room: String, msgId: String, mime: String, bytes: ByteArray) {
        ensurePeerChat(peerId, name, room)
        val chatId = "dm:$peerId"
        val ext = when {
            mime.contains("png") -> "png"
            mime.contains("webp") -> "webp"
            mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
            else -> "bin"
        }
        val dir = File(getApplication<Application>().filesDir, "images").apply { mkdirs() }
        val file = File(dir, "${msgId.ifBlank { UUID.randomUUID().toString() }}.$ext")
        file.writeBytes(bytes)
        val old = db.messages(chatId).firstOrNull { it.id == msgId }
        val msg = old?.copy(
            type = if (mime.startsWith("image/")) "image" else "file",
            text = file.absolutePath,
            status = "received"
        ) ?: Message(
            id = msgId.ifBlank { UUID.randomUUID().toString() },
            chatId = chatId,
            ts = System.currentTimeMillis(),
            fromMe = false,
            type = if (mime.startsWith("image/")) "image" else "file",
            text = file.absolutePath,
            sender = name,
            status = "received"
        )
        db.insertMessage(msg)
        val chats = db.chats()
        viewModelScope.launch(Dispatchers.Main) {
            state = state.copy(
                chats = chats,
                messages = if (state.activeId == chatId) db.messages(chatId) else state.messages
            )
        }
    }

    fun openJoin() {
        state = state.copy(joinOpen = true, joinBusy = false)
    }

    fun closeJoin() {
        state = state.copy(joinOpen = false, joinBusy = false)
    }

    fun joinInvite(codeRaw: String) {
        val code = codeRaw.trim().uppercase()
        if (!Regex("[DG]-[A-Z0-9]{4}-[A-Z0-9]{4}").matches(code)) {
            state = state.copy(toast = "邀请码格式不对")
            return
        }
        state = state.copy(joinBusy = true)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                if (peers == null) {
                    val identity = state.identity ?: error("请先创建身份")
                    launchNetwork(identity, state.serverUrl)
                }
                var waits = 0
                while (peers == null || signaling?.connected != true) {
                    if (waits++ > 150) error("信令连接超时，请检查服务器地址")
                    Thread.sleep(200)
                }
                peers?.joinRoom(code) ?: error("网络尚未就绪")
                val existing = db.chats().firstOrNull { it.room == code }
                if (existing == null) {
                    db.upsertChat(
                        Chat(
                            id = "dm-pending:$code",
                            type = "dm",
                            name = "对话 $code",
                            room = code,
                            lastTs = System.currentTimeMillis(),
                            preview = "等待对方加入…"
                        )
                    )
                }
                val chats = db.chats()
                viewModelScope.launch(Dispatchers.Main) {
                    state = state.copy(
                        chats = chats,
                        toast = "已加入对话",
                        activeId = existing?.id,
                        joinOpen = false,
                        joinBusy = false
                    )
                }
            }.onFailure { err ->
                viewModelScope.launch(Dispatchers.Main) {
                    state = state.copy(
                        toast = "加入失败：${err.message}",
                        joinBusy = false
                    )
                }
            }
        }
    }

    override fun onCleared() {
        runCatching { callEngine?.release() }
        runCatching { if (voiceRecorder.active) voiceRecorder.stop(cancel = true) }
        voicePlayer.release()
        peers?.shutdown()
        signaling?.disconnect()
        super.onCleared()
    }

    /* ------------------------------------------------------------------ */
    /* 1:1 audio / video calls                                             */
    /* ------------------------------------------------------------------ */

    private fun engine(): CallEngine {
        callEngine?.let { return it }
        val pm = peers ?: throw IllegalStateException("网络未就绪")
        val e = CallEngine(
            getApplication(),
            iceServers = { peers?.iceServers() ?: pm.iceServers() },
            send = { peerId, payload -> peers?.sendCall(peerId, payload) ?: false },
            onEvent = { event -> onCallEvent(event) }
        )
        callEngine = e
        return e
    }

    /** Start an outgoing call. Caller must already hold RECORD_AUDIO (+ CAMERA for video). */
    fun startCall(peerId: String?, kind: String) {
        val chat = state.chats.firstOrNull { it.id == state.activeId }
        val target = peerId ?: peers?.targetPeer(chat?.peerId, chat?.room)
        if (target == null || peers?.isReady(target) != true) {
            state = state.copy(toast = "对方还未建立 P2P 连接")
            return
        }
        val name = state.chats.firstOrNull { it.peerId == target }?.name ?: chat?.name ?: "对方"
        if (state.recording) stopRecording(cancel = true)
        if (state.playingId != null) state.chats.firstOrNull { it.id == state.activeId }?.let { c ->
            db.messages(c.id).firstOrNull { it.id == state.playingId }?.let { toggleVoice(it) }
        }
        runCatching { engine().startOutgoing(target, name, kind) }
            .onFailure { state = state.copy(toast = "无法发起通话：${it.message}") }
    }

    fun acceptCall() { runCatching { engine().accept() }.onFailure { state = state.copy(toast = "无法接听：${it.message}") } }
    fun rejectCall() { runCatching { callEngine?.reject("declined") } }
    fun endCall() { runCatching { callEngine?.end("completed") } }
    fun toggleCallMute() { runCatching { callEngine?.toggleMute() } }
    fun toggleCallSpeaker() { runCatching { callEngine?.toggleSpeaker() } }
    fun toggleCallCamera() { runCatching { callEngine?.toggleCamera() } }
    fun switchCallCamera() { runCatching { callEngine?.switchCamera() } }

    private fun onCallEvent(event: CallEvent) {
        when (event) {
            is CallEvent.State -> state = state.copy(call = event.state)
            is CallEvent.Incoming -> {
                state = state.copy(call = event.state)
                CallNotification.show(getApplication(), event.state.peerName, event.state.kind)
                // Bring the app forward when possible (works while the screen is on and the app is recent).
                runCatching {
                    getApplication<Application>().startActivity(
                        Intent(getApplication(), MainActivity::class.java).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        )
                    )
                }
            }
            is CallEvent.LocalVideo -> { localVideoTrack = event.track; event.eglContext?.let { callEglContext = it } }
            is CallEvent.RemoteVideo -> { remoteVideoTrack = event.track; event.eglContext?.let { callEglContext = it } }
            is CallEvent.Error -> state = state.copy(toast = event.message)
            is CallEvent.Ended -> {
                localVideoTrack = null
                remoteVideoTrack = null
                val c = event.state
                state = state.copy(call = null, toast = when (event.reason) {
                    "no-answer" -> "对方没有接听"
                    "busy" -> "对方正在通话中"
                    "declined" -> "对方已拒绝"
                    "missed" -> "未接来电"
                    "failed" -> "通话失败：${event.detail.ifBlank { "无法建立媒体通道，请检查网络或 TURN 设置" }}"
                    else -> null
                })
                logCall(c, event.reason)
            }
        }
    }

    /** Store a local-only `call` record (same shape as the web client's logCall) in the chat. */
    private fun logCall(c: CallState, reason: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val chatId = "dm:${c.peerId}"
            val duration = c.duration
            val missed = c.direction == "in" && duration == 0 && reason != "declined"
            val status = when {
                reason == "declined" -> "declined"
                missed -> "missed"
                reason == "failed" || reason == "no-answer" || reason == "busy" -> reason
                else -> "completed"
            }
            val card = JSONObject().apply {
                put("kind", c.kind)
                put("duration", duration)
                put("status", status)
                put("direction", c.direction)
            }
            db.insertMessage(
                Message(
                    id = UUID.randomUUID().toString(),
                    chatId = chatId,
                    ts = System.currentTimeMillis(),
                    fromMe = c.direction == "out",
                    type = "call",
                    text = card.toString(),
                    status = "sent",
                    sender = if (c.direction == "out") "" else c.peerName
                )
            )
            viewModelScope.launch(Dispatchers.Main) {
                state = state.copy(
                    chats = db.chats(),
                    messages = if (state.activeId == chatId) db.messages(chatId) else state.messages
                )
            }
        }
    }

    companion object {
        fun normalizeServer(raw: String): String {
            var s = raw.trim().ifBlank { DEFAULT_SERVER }
            if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
            return s.trimEnd('/')
        }
    }
}

