package com.monet.chat.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A conversation: `dm:<peerId>`, `room:<CODE>` (2-person room), `group:<CODE>`, or `system`. */
@Entity(tableName = "chats", indices = [Index("lastTs"), Index("room")])
data class ChatEntity(
    @PrimaryKey val id: String,
    val type: String, // dm | group | system
    val name: String,
    val peerId: String? = null,
    val room: String? = null,
    val lastTs: Long = 0,
    val preview: String = "",
    val online: Boolean = false,
    val unread: Int = 0,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val draft: String = "",
    val lastReadTs: Long = 0,
    val typing: String? = null,
    val members: String = "[]", // JSON array of {id,name}
    val pinnedMsgId: String? = null
)

@Entity(tableName = "messages", indices = [Index("chatId", "ts"), Index("ts")])
data class MessageEntity(
    @PrimaryKey val id: String,
    val chatId: String,
    val ts: Long,
    val fromMe: Boolean,
    val type: String, // text | system | call | image | file | voice
    val text: String,
    val sender: String = "",
    val status: String = "sent", // queued | sent | delivered | read | received | waiting | downloading | failed
    val senderId: String? = null,
    val replyToId: String? = null,
    val replyName: String? = null,
    val replyPreview: String? = null,
    val edited: Boolean = false,
    val deleted: Boolean = false,
    val reactions: String = "", // JSON: {"👍":["idA"],"😀":["idB"]}
    val pinned: Boolean = false
)

/** Known peer profiles from the hello handshake; backs profile cards and the friends list. */
@Entity(tableName = "peers")
data class PeerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val bio: String = "",
    val ecdhPub: String = "",
    val sigPub: String = "",
    val sig: String = "",
    val createdAt: Long = 0,
    val firstSeen: Long = 0,
    val lastSeen: Long = 0,
    val friend: Boolean = false,
    val avatar: String? = null // file path
)
