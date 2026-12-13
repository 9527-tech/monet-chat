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
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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
    val serverlessOpen: Boolean = false,
    val serverlessCode: String? = null,
    val serverlessBusy: Boolean = false,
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
    val call: CallState? = null,
    val replyTo: Message? = null,
    val editing: Message? = null,
    val typingName: String? = null,
    val highlightId: String? = null,
    val searchHits: List<SearchHit> = emptyList(),
    val chatHits: List<Message> = emptyList(),
    val peers: List<com.monet.chat.data.PeerEntity> = emptyList(),
    val infoOpen: Boolean = false,
    val infoPeer: com.monet.chat.data.PeerEntity? = null,
    val safety: List<String> = emptyList(),
    val themeStyle: String = "tonal",
    val darkMode: String = "system",
    val wallpaper: String = "linen",
    val minimal: Boolean = false
)

@HiltViewModel
class AppViewModel @Inject constructor(
    app: Application,
    private val db: com.monet.chat.data.ChatRepository,
    private val settings: com.monet.chat.data.SettingsStore
) : AndroidViewModel(app) {
    private val prefs = SettingsProxy(settings)
    private var signaling: SignalingClient? = null
    private var peers: PeerManager? = null
    private var networkStarting = false

    /** Minimal SharedPreferences-like facade over DataStore so existing call sites keep working during the migration. */
    private class SettingsProxy(private val store: com.monet.chat.data.SettingsStore) {
        private fun key(name: String): com.monet.chat.data.SettingsStore.Key = when (name) {
            "keepAlive" -> com.monet.chat.data.SettingsStore.Key.KEEP_ALIVE
            "serverUrl" -> com.monet.chat.data.SettingsStore.Key.SERVER_URL
            "turnUrl" -> com.monet.chat.data.SettingsStore.Key.TURN_URL
            "turnUser" -> com.monet.chat.data.SettingsStore.Key.TURN_USER
            "turnPass" -> com.monet.chat.data.SettingsStore.Key.TURN_PASS
            else -> com.monet.chat.data.SettingsStore.Key.valueOf(name.uppercase().replace(Regex("([a-z])([A-Z])"), "$1_$2"))
        }
        class Editor(private val store: com.monet.chat.data.SettingsStore, private val name: (String) -> com.monet.chat.data.SettingsStore.Key) {
            private val pending = LinkedHashMap<com.monet.chat.data.SettingsStore.Key, Any>()
            fun putString(key: String, value: String?) = apply { pending[name(key)] = value ?: "" }
            fun putBoolean(key: String, value: Boolean) = apply { pending[name(key)] = value }
            fun apply() {
                pending.forEach { (k, v) ->
                    when (v) {
                        is Boolean -> scope.launch { store.set(k, v) }
                        else -> scope.launch { store.set(k, v as String) }
                    }
                }
            }
            companion object { private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob()) }
        }
        fun getString(key: String, def: String?): String = store.string(key(key))
        fun getBoolean(key: String, def: Boolean): Boolean = store.bool(key(key))
        fun edit() = Editor(store) { key(it) }
    }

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
            db.importLegacy(app)
            // Queued attachments whose payload was never stored locally can never be delivered.
            db.chats().forEach { c ->
                db.messages(c.id, 500)
                    .filter { it.fromMe && it.status == "queued" && it.type in setOf("file", "voice") }
                    .forEach { m ->
                        val p = m.fileCard()?.path
                        if (p == null || !File(p).exists()) db.setMessageStatus(m.id, "failed")
                    }
            }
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
                    peers = db.peerList(),
                    serverUrl = server,
                    turnUrl = turnUrl,
                    turnUser = turnUser,
                    turnPass = turnPass
                )
            }
            val keep = prefs.getBoolean("keepAlive", true)
            val themeStyle = settings.string(com.monet.chat.data.SettingsStore.Key.THEME_STYLE).let {
                if (it == "auto" || it.isBlank()) "tonal" else it
            }
            val darkMode = settings.string(com.monet.chat.data.SettingsStore.Key.DARK_MODE)
            val wallpaper = settings.string(com.monet.chat.data.SettingsStore.Key.WALLPAPER).let {
                if (it == "none" || it.isBlank()) "linen" else it
            }
            val minimal = settings.bool(com.monet.chat.data.SettingsStore.Key.MINIMAL)
            withContext(Dispatchers.Main) {
                state = state.copy(
                    keepAlive = keep, themeStyle = themeStyle, darkMode = darkMode,
                    wallpaper = wallpaper, minimal = minimal
                )
            }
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
            // Group member lists are rebuilt from live links every time the chat opens.
            val groupRoom = db.chat(id)?.takeIf { it.type == "group" }?.room
            if (groupRoom != null) groupChatId(groupRoom)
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
                state = state.copy(activeId = id, messages = messages, chats = chats, replyTo = null, editing = null, highlightId = null)
            }
            sendReadReceipts(id)
        }
    }

    fun closeChat() {
        state = state.copy(activeId = null, messages = emptyList(), replyTo = null, editing = null)
    }

    /** Opens the Web 1.4.3-style info panel / profile card for the active chat. */
    fun openInfo() {
        val id = state.activeId ?: return
        val chat = state.chats.firstOrNull { it.id == id } ?: return
        val peer = chat.peerId?.let { db.peer(it) }
        val me = state.identity?.id
        val safety = if (chat.type == "dm" && me != null && chat.peerId != null) {
            safetyNumber(me, chat.peerId)
        } else emptyList()
        state = state.copy(infoOpen = true, infoPeer = peer, safety = safety)
    }

    /** Web 1.4.3 安全号码：sha256("monet-safety-v1|" + 排序后的两个 id) 取 12 组 5 位数字。 */
    private fun safetyNumber(a: String, b: String): List<String> {
        val sorted = listOf(a, b).sorted().joinToString("|")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("monet-safety-v1|$sorted".toByteArray(Charsets.UTF_8))
        return (0 until 12).map { i ->
            val v = (((digest[i * 2].toInt() and 255) shl 8) or (digest[i * 2 + 1].toInt() and 255)) % 100000
            v.toString().padStart(5, '0')
        }
    }

    fun closeInfo() {
        state = state.copy(infoOpen = false)
    }

    // ---------- appearance (A-8) ----------

    fun setThemeStyle(id: String) {
        state = state.copy(themeStyle = id)
        viewModelScope.launch(Dispatchers.IO) { settings.set(com.monet.chat.data.SettingsStore.Key.THEME_STYLE, id) }
    }

    fun setDarkMode(mode: String) {
        state = state.copy(darkMode = mode)
        viewModelScope.launch(Dispatchers.IO) { settings.set(com.monet.chat.data.SettingsStore.Key.DARK_MODE, mode) }
    }

    fun setWallpaper(id: String) {
        state = state.copy(wallpaper = id)
        viewModelScope.launch(Dispatchers.IO) { settings.set(com.monet.chat.data.SettingsStore.Key.WALLPAPER, id) }
    }

    fun setMinimal(on: Boolean) {
        state = state.copy(minimal = on)
        viewModelScope.launch(Dispatchers.IO) { settings.set(com.monet.chat.data.SettingsStore.Key.MINIMAL, on) }
    }

    fun toggleChatPin(chat: Chat) {
        viewModelScope.launch(Dispatchers.IO) {
            db.setPinned(chat.id, !chat.pinned)
            val chats = db.chats()
            withContext(Dispatchers.Main) {
                state = state.copy(chats = chats, toast = if (chat.pinned) "已取消置顶" else "已置顶会话")
            }
        }
    }

    fun toggleChatMute(chat: Chat) {
        viewModelScope.launch(Dispatchers.IO) {
            db.setMuted(chat.id, !chat.muted)
            val chats = db.chats()
            withContext(Dispatchers.Main) {
                state = state.copy(chats = chats, toast = if (chat.muted) "已开启提醒" else "已静音通知")
            }
        }
    }

    /** Removes the conversation and its messages from this device only. */
    fun deleteChat(chat: Chat) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteChat(chat.id)
            val chats = db.chats()
            withContext(Dispatchers.Main) {
                state = state.copy(
                    chats = chats,
                    activeId = if (state.activeId == chat.id) null else state.activeId,
                    messages = if (state.activeId == chat.id) emptyList() else state.messages,
                    infoOpen = false,
                    toast = "已删除会话"
                )
            }
        }
    }

    fun clearChatMessages(chat: Chat) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteMessages(chat.id)
            val chats = db.chats()
            withContext(Dispatchers.Main) {
                state = state.copy(
                    chats = chats,
                    messages = if (state.activeId == chat.id) emptyList() else state.messages,
                    toast = "已清空本机会话记录"
                )
            }
        }
    }

    /** Saves (or refreshes) the signed hello profile so profile cards and the friends list have data. */
    private fun rememberPeer(peerId: String, name: String) {
        val profile = peers?.profileOf(peerId) ?: return
        val old = db.peer(peerId)
        db.upsertPeer(
            com.monet.chat.data.PeerEntity(
                id = peerId,
                name = profile.optString("name", name).ifBlank { name },
                bio = profile.optString("bio", ""),
                ecdhPub = profile.optString("ecdhPub", ""),
                sigPub = profile.optString("sigPub", ""),
                sig = profile.optString("sig", ""),
                createdAt = profile.optLong("createdAt", 0),
                firstSeen = old?.firstSeen ?: System.currentTimeMillis(),
                lastSeen = System.currentTimeMillis(),
                friend = old?.friend ?: true,
                avatar = old?.avatar
            )
        )
        val list = db.peerList()
        viewModelScope.launch(Dispatchers.Main) { state = state.copy(peers = list) }
    }

    /** Quote `msg` in the next outgoing text (Web 1.4.3 parity). */
    fun startReply(msg: Message) {
        state = state.copy(replyTo = msg, editing = null)
    }

    /** Edit one of our own text messages in the composer. */
    fun startEdit(msg: Message) {
        if (!msg.fromMe || msg.deleted || msg.type != "text") return
        state = state.copy(editing = msg, replyTo = null)
    }

    fun cancelComposerContext() {
        state = state.copy(replyTo = null, editing = null)
    }

    /** Message id to highlight after a "jump to pinned/reply" request. */
    fun highlight(id: String?) {
        state = state.copy(highlightId = id)
    }

    /** Full-text search across every chat (Web 1.4.3 search results list). */
    fun searchAll(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            state = state.copy(searchHits = emptyList())
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val chats = db.chats().associateBy { it.id }
            val hits = db.searchAllMessages(q).mapNotNull { msg ->
                chats[msg.chatId]?.let { SearchHit(it.id, it.name, msg) }
            }
            withContext(Dispatchers.Main) { state = state.copy(searchHits = hits) }
        }
    }

    /** Full-text search inside the active chat. */
    fun searchInChat(chatId: String, query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            state = state.copy(chatHits = emptyList())
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val hits = db.searchMessages(chatId, q)
            withContext(Dispatchers.Main) { state = state.copy(chatHits = hits) }
        }
    }

    /** Open a search hit's chat and jump to (highlight) that message. */
    fun openSearchHit(hit: SearchHit) {
        openChat(hit.chatId)
        highlight(hit.message.id)
        viewModelScope.launch(Dispatchers.Main) {
            delay(250)
            state = state.copy(highlightId = hit.message.id)
        }
    }

    fun send(text: String) {
        val clean = text.trim()
        val chatId = state.activeId ?: return
        if (clean.isEmpty()) return
        val editing = state.editing
        if (editing != null) {
            commitEdit(editing, clean)
            return
        }
        val chat = state.chats.firstOrNull { it.id == chatId }
        val reply = state.replyTo
        viewModelScope.launch(Dispatchers.IO) {
            val msg = Message(
                id = UUID.randomUUID().toString(),
                chatId = chatId,
                ts = System.currentTimeMillis(),
                fromMe = true,
                type = "text",
                text = clean,
                sender = state.identity?.name.orEmpty(),
                replyToId = reply?.id,
                replyName = reply?.let { quoteName(it) },
                replyPreview = reply?.let { quotePreview(it) }
            )
            val replyJson = reply?.let {
                // Web 1.4.3 reads {id, text, fromName} (render.js replyMarkup).
                JSONObject().put("id", it.id)
                    .put("name", quoteName(it))
                    .put("fromName", quoteName(it))
                    .put("preview", quotePreview(it))
                    .put("text", quotePreview(it))
            }
            val targets = targetsOf(chat)
            var delivered = false
            targets.forEach { t ->
                if (peers?.sendText(
                        t, chat?.room.orEmpty(), clean, msg.id, replyJson,
                        chatType = chat?.type ?: "dm"
                    ) == true
                ) delivered = true
            }
            val stored = if (delivered || (chat != null && chat.type != "group" && chat.peerId == null)) msg
            else msg.copy(status = "queued")
            db.insertMessage(stored)
            val messages = db.messages(chatId)
            val chats = db.chats()
            withContext(Dispatchers.Main) {
                state = state.copy(messages = messages, chats = chats, replyTo = null)
            }
        }
    }

    private fun quoteName(m: Message): String =
        if (m.fromMe) state.identity?.name.orEmpty() else m.sender.ifBlank { "对方" }

    private fun quotePreview(m: Message): String = when {
        m.deleted -> "此消息已删除"
        m.type == "image" -> "[图片]"
        m.type == "file" -> "[文件]"
        m.type == "voice" -> "[语音]"
        m.type == "call" -> "[通话]"
        else -> m.text.take(90)
    }

    private fun commitEdit(msg: Message, text: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.editMessage(msg.id, text)
            val chat = db.chat(msg.chatId)
            chat?.let { c ->
                val target = peers?.targetPeer(c.peerId, c.room)
                target?.let {
                    peers?.sendControl(it, JSONObject().put("t", "edit").put("msgId", msg.id).put("text", text))
                }
            }
            val messages = db.messages(msg.chatId)
            withContext(Dispatchers.Main) {
                state = state.copy(messages = messages, editing = null, chats = db.chats())
            }
        }
    }

    fun deleteMessage(msg: Message) {
        if (!msg.fromMe) return
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteMessage(msg.id)
            val chat = db.chat(msg.chatId)
            chat?.let { c ->
                val target = peers?.targetPeer(c.peerId, c.room)
                target?.let { peers?.sendControl(it, JSONObject().put("t", "delete").put("msgId", msg.id)) }
            }
            val messages = db.messages(msg.chatId)
            withContext(Dispatchers.Main) {
                state = state.copy(messages = messages, chats = db.chats())
            }
        }
    }

    fun toggleReaction(msg: Message, emoji: String) {
        val me = state.identity?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val had = msg.reactions[emoji]?.contains(me) == true
            db.toggleReaction(msg.id, emoji, me)
            val chat = db.chat(msg.chatId)
            chat?.let { c ->
                val target = peers?.targetPeer(c.peerId, c.room)
                target?.let {
                    peers?.sendControl(
                        it,
                        JSONObject().put("t", "reaction").put("msgId", msg.id).put("emoji", emoji)
                            .put("op", if (had) "remove" else "add")
                    )
                }
            }
            val messages = db.messages(msg.chatId)
            withContext(Dispatchers.Main) { state = state.copy(messages = messages) }
        }
    }

    fun pinMessage(msg: Message) {
        viewModelScope.launch(Dispatchers.IO) {
            val pinned = !msg.pinned
            db.setPinnedMessage(msg.chatId, msg.id, pinned)
            val chat = db.chat(msg.chatId)
            chat?.let { c ->
                val target = peers?.targetPeer(c.peerId, c.room)
                target?.let {
                    peers?.sendControl(it, JSONObject().put("t", "pin").put("msgId", msg.id).put("pinned", pinned))
                }
            }
            val messages = db.messages(msg.chatId)
            withContext(Dispatchers.Main) {
                state = state.copy(messages = messages, chats = db.chats(), toast = if (pinned) "已置顶" else "已取消置顶")
            }
        }
    }

    /** Tell the peer we read their messages when opening/refreshing a chat. */
    private fun sendReadReceipts(chatId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val chat = db.chat(chatId) ?: return@launch
            val unread = db.messages(chatId).filter { !it.fromMe && it.status != "read" && !it.deleted }
            if (unread.isEmpty()) return@launch
            unread.forEach { db.setMessageStatus(it.id, "read") }
            val target = peers?.targetPeer(chat.peerId, chat.room) ?: return@launch
            val ids = JSONArray().apply { unread.forEach { put(it.id) } }
            peers?.sendControl(target, JSONObject().put("t", "read").put("ids", ids))
            val messages = db.messages(chatId)
            withContext(Dispatchers.Main) {
                if (state.activeId == chatId) state = state.copy(messages = messages)
            }
        }
    }

    private var typingJob: Job? = null

    /** Debounced {t:'typing'} ping, mirroring Web 1.4.3's 3s validity window. */
    fun notifyTyping() {
        val chat = state.chats.firstOrNull { it.id == state.activeId } ?: return
        if (chat.peerId == null) return
        if (typingJob?.isActive == true) return
        typingJob = viewModelScope.launch(Dispatchers.IO) {
            val target = peers?.targetPeer(chat.peerId, chat.room) ?: return@launch
            peers?.sendControl(
                target,
                JSONObject().put("t", "typing").put("chatId", chat.id).put("chatType", chat.type)
                    .put("until", System.currentTimeMillis() + 3000)
            )
            delay(2600)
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
            val ext = when (mime) { "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg" }
            val dir = File(getApplication<Application>().filesDir, "images").apply { mkdirs() }
            val id = UUID.randomUUID().toString()
            val file = File(dir, "$id.$ext")
            file.writeBytes(bytes)
            // Same rule as Web 1.4.3: images above 8 MB become a file the receiver must accept,
            // because inline rendering of that size would stall the chat.
            val oversized = bytes.size > 8 * 1024 * 1024
            if (oversized) {
                val card = FileCard("photo.$ext", bytes.size.toLong(), mime, "file", path = file.absolutePath).encode()
                val msg = Message(
                    id = id, chatId = chatId, ts = System.currentTimeMillis(), fromMe = true,
                    type = "file", text = card, sender = state.identity?.name.orEmpty()
                )
                val sent = targetsOf(chat).any { t ->
                    peers?.sendFile(
                        t, chat.room.orEmpty(), "photo.$ext", mime, bytes, id,
                        requiresAccept = true, note = "图片超过 8MB，已按文件发送",
                        chatType = chat.type
                    ) != null
                }
                db.insertMessage(if (sent) msg.copy(status = "waiting") else msg.copy(status = "queued"))
                val messages = db.messages(chatId)
                withContext(Dispatchers.Main) {
                    state = state.copy(messages = messages, chats = db.chats(), toast = "图片超过 8MB，已按文件发送")
                }
                return@launch
            }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            val msg = Message(
                id = id,
                chatId = chatId,
                ts = System.currentTimeMillis(),
                fromMe = true,
                type = "image",
                text = file.absolutePath,
                sender = state.identity?.name.orEmpty()
            )
            val sent = targetsOf(chat).any { t ->
                peers?.sendImage(
                    t, chat.room.orEmpty(), "photo.$ext", mime, bytes,
                    maxOf(1, opts.outWidth), maxOf(1, opts.outHeight),
                    chatType = chat.type
                ) != null
            }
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
            val sent = targetsOf(chat).any { t ->
                peers?.sendFile(t, chat.room.orEmpty(), name, mime, bytes, chatType = chat.type) != null
            }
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
            val sent = targetsOf(chat).any { t ->
                peers?.sendFile(
                    t, chat.room.orEmpty(), display, mime, bytes, id, requiresAccept = true,
                    chatType = chat.type
                ) != null
            }
            db.insertMessage(if (sent) msg.copy(status = "waiting") else msg.copy(status = "queued"))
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
            val sent = targetsOf(chat).any { t ->
                peers?.sendVoice(
                    t, chat.room.orEmpty(), id, name, note.mime, bytes, note.durationSec,
                    chatType = chat.type
                ) == true
            }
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
                val api = com.monet.chat.data.remote.ApiFactory.of(base)
                val created = api.createRoom(
                    com.monet.chat.data.remote.CreateRoomRequestDto(
                        kind = "dm",
                        name = state.identity?.name ?: "我"
                    )
                ).room ?: throw IllegalStateException("服务器未返回房间")
                val code = created.code
                if (!Regex("[DG]-[A-Z0-9]{4,6}-[A-Z0-9]{4,6}").matches(code)) {
                    throw IllegalStateException("邀请码解析失败")
                }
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

    /** Create a group room (server allows up to 12 members) and open it. */
    fun createGroup(name: String) {
        val clean = name.trim().ifBlank { "新群聊" }
        if (state.inviteBusy) return
        state = state.copy(inviteBusy = true)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val base = normalizeServer(state.serverUrl)
                val created = com.monet.chat.data.remote.ApiFactory.of(base).createRoom(
                    com.monet.chat.data.remote.CreateRoomRequestDto(kind = "group", name = clean)
                ).room ?: throw IllegalStateException("服务器未返回房间")
                created.code
            }.onSuccess { code ->
                Log.d("MonetGroup", "created room=$code name=$clean")
                val id = groupChatId(code)
                db.upsertChat(
                    (db.chat(id) ?: return@onSuccess).copy(
                        name = clean, room = code, type = "group",
                        lastTs = System.currentTimeMillis(), preview = "群聊已创建，分享邀请码加入"
                    )
                )
                runCatching { peers?.joinRoom(code) }
                withContext(Dispatchers.Main) {
                    state = state.copy(
                        inviteBusy = false, invite = null, inviteError = null, activeId = id,
                        chats = db.chats(), messages = db.messages(id),
                        toast = "群聊已创建：$code"
                    )
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    state = state.copy(
                        inviteBusy = false,
                        toast = "创建群聊失败：${err.message ?: "网络错误"}"
                    )
                }
            }
        }
    }

    /** Leave a group room and drop it from the local list. */
    fun leaveGroup(chat: Chat) {
        val code = chat.room ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { peers?.leaveRoom(code) }
            db.deleteChat(chat.id)
            val chats = db.chats()
            withContext(Dispatchers.Main) {
                state = state.copy(
                    chats = chats, infoOpen = false,
                    activeId = if (state.activeId == chat.id) null else state.activeId,
                    messages = if (state.activeId == chat.id) emptyList() else state.messages,
                    toast = "已退出群聊"
                )
            }
        }
    }

    fun renameGroup(chat: Chat, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            db.upsertChat(chat.copy(name = clean))
            val chats = db.chats()
            withContext(Dispatchers.Main) {
                state = state.copy(chats = chats, infoOpen = false, toast = "群名称已更新")
            }
        }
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
                    viewModelScope.launch(Dispatchers.IO) {
                        ensurePeerChat(peerId, name, room)
                        rememberPeer(peerId, name)
                        // A group member just came online: refresh the member list of that room.
                        if (db.chats().any { it.id == "room:$room" }) {
                            groupChatId(room)
                            val chats = db.chats()
                            withContext(Dispatchers.Main) { state = state.copy(chats = chats) }
                        }
                    }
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
                onFileServed = { _, msgId ->
                    viewModelScope.launch(Dispatchers.IO) {
                        db.message(msgId)?.let { db.setMessageStatus(it.id, "sent") }
                        val chats = db.chats()
                        withContext(Dispatchers.Main) {
                            state = state.copy(
                                chats = chats,
                                messages = state.activeId?.let { db.messages(it) } ?: state.messages
                            )
                        }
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
            (existing ?: Chat(id = id, type = "dm", name = name.ifBlank { "朋友" })).copy(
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

    /** Recipients for a chat: one peer for dm, every ready peer in the room for a group. */
    private fun targetsOf(chat: Chat?): List<String> {
        val pm = peers ?: return emptyList()
        if (chat == null) return emptyList()
        return if (chat.type == "group") pm.peersInRoom(chat.room.orEmpty())
        else listOfNotNull(pm.targetPeer(chat.peerId, chat.room))
    }

    private fun groupChatId(room: String): String {
        val id = "room:$room"
        Log.d("MonetGroup", "group chat id=$id")
        val existing = db.chats().firstOrNull { it.id == id }
        val pm = peers
        val self = state.identity?.let { Member(it.id, "${it.name}（我）") }
        val members = (listOfNotNull(self) + pm?.peersInRoom(room).orEmpty().map {
            Member(it, pm?.nameOf(it) ?: "群成员")
        }).distinctBy { it.id }
        if (existing == null) {
            db.upsertChat(
                Chat(
                    id = id, type = "group", name = "群聊 $room", room = room, peerId = null,
                    members = members
                )
            )
        } else {
            val merged = (existing.members + members).distinctBy { it.id }
            if (merged.size != existing.members.size) db.upsertChat(existing.copy(members = merged))
        }
        return id
    }

    private fun chatIdFor(peerId: String): String =
        db.chats().firstOrNull { it.peerId == peerId }?.id ?: "dm:$peerId"

    private fun refreshChat(chatId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val chats = db.chats()
            val messages = if (state.activeId == chatId) db.messages(chatId) else state.messages
            withContext(Dispatchers.Main) { state = state.copy(chats = chats, messages = messages) }
        }
    }

    private var typingClearJob: Job? = null

    /** Apply the Web 1.4.3 chat-scoped control frames (reaction/edit/delete/pin/read/typing). */
    private fun handleControlFrame(peerId: String, name: String, t: String, payload: JSONObject): Boolean {
        val chatId = chatIdFor(peerId)
        when (t) {
            "read" -> {
                val ids = payload.optJSONArray("ids") ?: return true
                val wanted = (0 until ids.length()).mapNotNull { runCatching { ids.getString(it) }.getOrNull() }.toSet()
                viewModelScope.launch(Dispatchers.IO) {
                    db.messages(chatId).filter { it.fromMe && it.id in wanted && it.status != "read" }
                        .forEach { db.setMessageStatus(it.id, "read") }
                    refreshChat(chatId)
                }
                return true
            }
            "reaction" -> {
                val msgId = payload.optString("msgId")
                val emoji = payload.optString("emoji")
                if (msgId.isBlank() || emoji.isBlank()) return true
                val add = payload.optString("op", "add") != "remove"
                viewModelScope.launch(Dispatchers.IO) {
                    val msg = db.message(msgId) ?: return@launch
                    val map = msg.reactions.toMutableMap()
                    val set = (map[emoji] ?: emptyList()).toMutableSet()
                    if (add) set.add(peerId) else set.remove(peerId)
                    if (set.isEmpty()) map.remove(emoji) else map[emoji] = set.toList()
                    db.setReactions(msgId, map)
                    refreshChat(msg.chatId)
                }
                return true
            }
            "edit" -> {
                val msgId = payload.optString("msgId")
                val text = payload.optString("text").take(4000)
                if (msgId.isBlank() || text.isBlank()) return true
                viewModelScope.launch(Dispatchers.IO) {
                    val msg = db.message(msgId) ?: return@launch
                    if (msg.fromMe) return@launch
                    db.editMessage(msgId, text)
                    refreshChat(msg.chatId)
                }
                return true
            }
            "delete" -> {
                val msgId = payload.optString("msgId")
                if (msgId.isBlank()) return true
                viewModelScope.launch(Dispatchers.IO) {
                    val msg = db.message(msgId) ?: return@launch
                    if (msg.fromMe) return@launch
                    db.deleteMessage(msgId)
                    refreshChat(msg.chatId)
                }
                return true
            }
            "pin" -> {
                val msgId = payload.optString("msgId")
                val pinned = payload.optBoolean("pinned")
                if (msgId.isBlank()) return true
                viewModelScope.launch(Dispatchers.IO) {
                    val msg = db.message(msgId) ?: return@launch
                    db.setPinnedMessage(msg.chatId, msgId, pinned)
                    refreshChat(msg.chatId)
                }
                return true
            }
            "typing" -> {
                val until = payload.optLong("until", System.currentTimeMillis() + 3000)
                val wait = (until - System.currentTimeMillis()).coerceIn(600L, 8000L)
                typingClearJob?.cancel()
                viewModelScope.launch(Dispatchers.Main) {
                    state = state.copy(typingName = name)
                    typingClearJob = launch {
                        delay(wait)
                        state = state.copy(typingName = null)
                    }
                }
                return true
            }
            "profile" -> return true
        }
        return false
    }

    private fun receiveMessage(peerId: String, name: String, room: String, payload: JSONObject) {
        val t = payload.optString("t")
        if (t == "call") {
            // The engine is created lazily; an incoming call may be the first call of this process.
            runCatching { engine().handleMessage(peerId, name, payload) }
                .onFailure { Log.w("MonetCall", "call frame ignored from $name: ${it.message}") }
            return
        }
        val dmChatId = "dm:$peerId"
        if (t == "file-error" || t == "file-cancel") {
            val msgId = payload.optString("msgId")
            val old = db.messages(dmChatId).firstOrNull { it.id == msgId }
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
                        messages = if (state.activeId == dmChatId) db.messages(dmChatId) else state.messages,
                        chats = db.chats()
                    )
                }
            }
            return
        }
        if (handleControlFrame(peerId, name, t, payload)) return
        if (t != "msg") return
        val msg = payload.optJSONObject("msg") ?: return
        // Group frames carry chatType "group" and fan in from any member; they belong to room:<code>.
        val incomingGroup = payload.optString("chatType") == "group"
        val chatId: String
        if (incomingGroup) {
            chatId = groupChatId(room)
        } else {
            ensurePeerChat(peerId, name, room)
            chatId = "dm:$peerId"
        }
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
        val reply = msg.optJSONObject("replyTo")
        val local = Message(
            id = msg.optString("id", UUID.randomUUID().toString()),
            chatId = chatId,
            ts = msg.optLong("ts", System.currentTimeMillis()),
            fromMe = false,
            type = type,
            text = text,
            sender = msg.optString("fromName", name),
            status = status,
            senderId = msg.optString("from").ifBlank { peerId },
            replyToId = reply?.optString("id"),
            replyName = reply?.optString("name").orEmpty()
                .ifBlank { reply?.optString("fromName").orEmpty() },
            replyPreview = reply?.optString("preview").orEmpty()
                .ifBlank { reply?.optString("text").orEmpty() }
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
        if (state.activeId == chatId) sendReadReceipts(chatId)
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

    fun openServerless() {
        state = state.copy(serverlessOpen = true, serverlessCode = null, serverlessBusy = false, joinOpen = false)
    }

    fun closeServerless() {
        state = state.copy(serverlessOpen = false, serverlessBusy = false)
    }

    private fun ensurePeers(onReady: (PeerManager) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            if (peers == null) {
                val identity = state.identity
                if (identity == null) {
                    withContext(Dispatchers.Main) { state = state.copy(toast = "请先创建身份", serverlessBusy = false) }
                    return@launch
                }
                launchNetwork(identity, state.serverUrl)
                var waits = 0
                while (peers == null && waits++ < 100) Thread.sleep(100)
            }
            val pm = peers
            if (pm == null) {
                withContext(Dispatchers.Main) { state = state.copy(toast = "网络尚未就绪", serverlessBusy = false) }
            } else {
                onReady(pm)
            }
        }
    }

    fun serverlessOffer() {
        state = state.copy(serverlessBusy = true, serverlessCode = null)
        ensurePeers { pm ->
            pm.createServerlessOffer(
                onCode = { code ->
                    viewModelScope.launch(Dispatchers.Main) {
                        state = state.copy(serverlessCode = code, serverlessBusy = false)
                    }
                },
                onError = { err ->
                    viewModelScope.launch(Dispatchers.Main) {
                        state = state.copy(toast = err, serverlessBusy = false)
                    }
                }
            )
        }
    }

    fun serverlessAcceptAnswer(code: String) {
        if (code.isBlank()) return
        ensurePeers { pm ->
            pm.acceptServerlessAnswer(code.trim()) { err ->
                viewModelScope.launch(Dispatchers.Main) { state = state.copy(toast = err) }
            }
            viewModelScope.launch(Dispatchers.Main) {
                state = state.copy(serverlessOpen = false, toast = "无服务器直连建立中")
            }
        }
    }

    fun serverlessJoin(code: String) {
        if (code.isBlank()) return
        state = state.copy(serverlessBusy = true, serverlessCode = null)
        ensurePeers { pm ->
            pm.createServerlessAnswer(
                code.trim(),
                onCode = { answer ->
                    viewModelScope.launch(Dispatchers.Main) {
                        state = state.copy(serverlessCode = answer, serverlessBusy = false)
                    }
                },
                onError = { err ->
                    viewModelScope.launch(Dispatchers.Main) {
                        state = state.copy(toast = err, serverlessBusy = false)
                    }
                }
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
        if (!Regex("[DG]-[A-Z0-9]{4,6}-[A-Z0-9]{4,6}").matches(code)) {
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
                val target = existing ?: chats.firstOrNull { it.room == code }
                viewModelScope.launch(Dispatchers.Main) {
                    state = state.copy(
                        chats = chats,
                        toast = "已加入对话",
                        activeId = target?.id,
                        messages = target?.let { db.messages(it.id) } ?: emptyList(),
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

