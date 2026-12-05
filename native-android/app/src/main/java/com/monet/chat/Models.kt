package com.monet.chat

/** Domain model of a conversation row (mapped from [com.monet.chat.data.ChatEntity]). */
data class Chat(
    val id: String,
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
    val members: List<Member> = emptyList(),
    val pinnedMsgId: String? = null
)

data class Member(val id: String, val name: String)

/** A global message-search result row: which chat it belongs to plus the message itself. */
data class SearchHit(val chatId: String, val chatName: String, val message: Message)

/** Domain model of a message (mapped from [com.monet.chat.data.MessageEntity]). */
data class Message(
    val id: String,
    val chatId: String,
    val ts: Long,
    val fromMe: Boolean,
    val type: String, // text | system | call | image | file | voice
    val text: String,
    val sender: String = "",
    val status: String = "sent",
    val senderId: String? = null,
    val replyToId: String? = null,
    val replyName: String? = null,
    val replyPreview: String? = null,
    val edited: Boolean = false,
    val deleted: Boolean = false,
    val reactions: Map<String, List<String>> = emptyMap(), // emoji -> peer ids
    val pinned: Boolean = false
)

val Message.statusText: String
    get() = when (status) {
        "queued" -> "待发送"
        "sending" -> "发送中"
        "delivered" -> "已送达"
        "read" -> "已读"
        "failed" -> "发送失败"
        else -> ""
    }
