package com.monet.chat.data

import com.monet.chat.Chat
import com.monet.chat.Member
import com.monet.chat.Message
import com.monet.chat.callCard
import com.monet.chat.fileCard
import com.monet.chat.formatDuration
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** Single entry point for persisted conversations/messages/peers. Replaces the 2.0.0 `ChatDb`. */
@Singleton
class ChatRepository @Inject constructor(private val db: AppDatabase) {
    private val chats get() = db.chatDao()
    private val msgs get() = db.messageDao()
    val peers get() = db.peerDao()

    fun importLegacy(context: android.content.Context): Int = LegacyImport.run(context, db)

    // ---- mapping -------------------------------------------------------------------------

    private fun ChatEntity.toModel() = Chat(
        id, type, name, peerId, room, lastTs, preview, online, unread, pinned, muted, draft, lastReadTs, typing,
        decodeMembers(members), pinnedMsgId
    )

    private fun Chat.toEntity() = ChatEntity(
        id, type, name, peerId, room, lastTs, preview, online, unread, pinned, muted, draft, lastReadTs, typing,
        encodeMembers(members), pinnedMsgId
    )

    private fun MessageEntity.toModel() = Message(
        id, chatId, ts, fromMe, type, text, sender, status, senderId, replyToId, replyName, replyPreview,
        edited, deleted, decodeReactions(reactions), pinned
    )

    private fun Message.toEntity() = MessageEntity(
        id, chatId, ts, fromMe, type, text, sender, status, senderId, replyToId, replyName, replyPreview,
        edited, deleted, encodeReactions(reactions), pinned
    )

    // ---- chats -----------------------------------------------------------------------------

    fun observeChats() = chats.observeChats().let { flow -> flow.map { list -> list.map { it.toModel() } } }
    fun chats(): List<Chat> = chats.chats().map { it.toModel() }
    fun chat(id: String): Chat? = chats.chat(id)?.toModel()
    fun upsertChat(chat: Chat) = chats.upsert(chat.toEntity())
    fun markerRead(chatId: String) = chats.markerRead(chatId, System.currentTimeMillis())
    fun remapChat(oldId: String, newId: String) = chats.remap(oldId, newId)
    fun deleteChat(chatId: String) = chats.deleteChat(chatId)
    fun setPinned(chatId: String, pinned: Boolean) = chats.setPinned(chatId, pinned)
    fun setMuted(chatId: String, muted: Boolean) = chats.setMuted(chatId, muted)
    fun deleteMessages(chatId: String) = chats.deleteMessages(chatId)
    fun rename(chatId: String, name: String) = chats.rename(chatId, name)
    fun setMembers(chatId: String, members: List<Member>) = chats.setMembers(chatId, encodeMembers(members))
    fun setDraft(chatId: String, draft: String) = chats.setDraft(chatId, draft)
    fun setOnline(peerId: String, online: Boolean) = chats.setOnline(peerId, online)
    fun setTyping(chatId: String, name: String?) = chats.setTyping(chatId, name)

    // ---- messages --------------------------------------------------------------------------

    fun observeMessages(chatId: String, limit: Int = 500) =
        msgs.observeMessages(chatId, limit).let { f -> f.map { l -> l.map { it.toModel() } } }
    fun messages(chatId: String, limit: Int = 200): List<Message> = msgs.messages(chatId, limit).map { it.toModel() }
    fun message(id: String): Message? = msgs.byId(id)?.toModel()
    fun upsertMessage(message: Message) {
        msgs.upsert(message.toEntity())
        chats.updatePreview(message.chatId, message.ts, previewFor(message))
    }
    fun insertMessage(message: Message) = upsertMessage(message)
    fun setMessageStatus(id: String, status: String) = msgs.setStatus(id, status)
    fun searchMessages(chatId: String, q: String) = msgs.search(chatId, q).map { it.toModel() }
    fun searchAllMessages(q: String) = msgs.searchAll(q).map { it.toModel() }

    fun editMessage(id: String, text: String) {
        msgs.edit(id, text)
        refreshPreview(id)
    }

    fun deleteMessage(id: String) {
        msgs.markDeleted(id)
        refreshPreview(id)
    }

    private fun refreshPreview(id: String) {
        msgs.byId(id)?.let { entity ->
            chats.updatePreview(entity.chatId, entity.ts, previewFor(entity.toModel()))
        }
    }
    fun setReactions(id: String, reactions: Map<String, List<String>>) = msgs.setReactions(id, encodeReactions(reactions))
    fun setPinnedMessage(chatId: String, msgId: String?, pinned: Boolean) {
        msgs.setPinned(msgId ?: return, pinned)
        chats.setPinnedMsg(chatId, if (pinned) msgId else null)
    }

    /** Toggle `peerId` in the reaction set of `emoji`. Returns the new map. */
    fun toggleReaction(msgId: String, emoji: String, peerId: String): Map<String, List<String>>? {
        val current = msgs.byId(msgId)?.let { decodeReactions(it.reactions) } ?: return null
        val set = current[emoji]?.toMutableSet() ?: mutableSetOf()
        if (!set.add(peerId)) set.remove(peerId)
        val next = current.toMutableMap()
        if (set.isEmpty()) next.remove(emoji) else next[emoji] = set.toList()
        msgs.setReactions(msgId, encodeReactions(next))
        return next
    }

    fun seedWelcome(identity: com.monet.chat.Identity) {
        if (chat("welcome") != null) return
        val ts = System.currentTimeMillis()
        upsertChat(Chat("welcome", "system", "Monet Chat", lastTs = ts, preview = "原生客户端已就绪"))
        upsertMessage(
            Message(
                id = java.util.UUID.randomUUID().toString(), chatId = "welcome", ts = ts, fromMe = false,
                type = "system",
                text = "你好，${identity.name}。这是原生 Material 3 客户端，颜色会自动跟随系统壁纸。"
            )
        )
    }

    // ---- peers -----------------------------------------------------------------------------

    fun observePeers() = peers.observePeers()
    fun observeFriends() = peers.observeFriends()
    fun peer(id: String) = peers.byId(id)
    fun peerList(): List<PeerEntity> = peers.peers()
    fun upsertPeer(peer: PeerEntity) = peers.upsert(peer)
    fun setFriend(id: String, friend: Boolean) = peers.setFriend(id, friend)

    // ---- helpers ---------------------------------------------------------------------------

    fun previewFor(message: Message): String = when (message.type) {
        "text" -> if (message.deleted) "此消息已删除" else message.text.take(80)
        "image" -> "[图片]"
        "file" -> "[文件] " + (message.fileCard()?.name ?: "")
        "voice" -> "[语音] " + (message.fileCard()?.let { formatDuration(it.duration) } ?: "")
        "call" -> "[通话] " + (message.callCard()?.label ?: "")
        else -> message.text.take(80)
    }

    companion object {
        fun encodeMembers(list: List<Member>): String =
            JSONArray().apply { list.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) } }.toString()

        fun decodeMembers(json: String?): List<Member> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).map { Member(arr.getJSONObject(it).optString("id"), arr.getJSONObject(it).optString("name")) }
            }.getOrDefault(emptyList())
        }

        fun encodeReactions(map: Map<String, List<String>>): String =
            JSONObject().apply { map.forEach { (k, v) -> put(k, JSONArray(v)) } }.toString()

        fun decodeReactions(json: String?): Map<String, List<String>> {
            if (json.isNullOrBlank()) return emptyMap()
            return runCatching {
                val o = JSONObject(json)
                o.keys().asSequence().associateWith { k -> o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList() }
            }.getOrDefault(emptyMap())
        }
    }
}

