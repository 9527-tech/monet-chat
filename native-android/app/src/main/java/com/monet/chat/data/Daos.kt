package com.monet.chat.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    @Query("SELECT * FROM chats ORDER BY pinned DESC, lastTs DESC")
    fun observeChats(): Flow<List<ChatEntity>>

    @Query("SELECT * FROM chats ORDER BY pinned DESC, lastTs DESC")
    fun chats(): List<ChatEntity>

    @Query("SELECT * FROM chats WHERE id = :id")
    fun chat(id: String): ChatEntity?

    @Query("SELECT * FROM chats WHERE id = :id")
    fun observeChat(id: String): Flow<ChatEntity?>

    @Upsert
    fun upsert(chat: ChatEntity)

    @Upsert
    fun upsertAll(chats: List<ChatEntity>)

    @Query("UPDATE chats SET unread = 0, lastReadTs = :ts WHERE id = :id")
    fun markerRead(id: String, ts: Long)

    @Query("UPDATE chats SET lastTs = :ts, preview = :preview WHERE id = :id")
    fun updatePreview(id: String, ts: Long, preview: String)

    @Query("UPDATE chats SET unread = unread + 1 WHERE id = :id")
    fun bumpUnread(id: String)

    @Query("UPDATE chats SET online = :online WHERE peerId = :peerId OR id = :peerId")
    fun setOnline(peerId: String, online: Boolean)

    @Query("UPDATE chats SET typing = :name WHERE id = :id")
    fun setTyping(id: String, name: String?)

    @Query("UPDATE chats SET draft = :draft WHERE id = :id")
    fun setDraft(id: String, draft: String)

    @Query("UPDATE chats SET pinned = :pinned WHERE id = :id")
    fun setPinned(id: String, pinned: Boolean)

    @Query("UPDATE chats SET muted = :muted WHERE id = :id")
    fun setMuted(id: String, muted: Boolean)

    @Query("UPDATE chats SET name = :name WHERE id = :id")
    fun rename(id: String, name: String)

    @Query("UPDATE chats SET members = :members WHERE id = :id")
    fun setMembers(id: String, members: String)

    @Query("UPDATE chats SET pinnedMsgId = :msgId WHERE id = :id")
    fun setPinnedMsg(id: String, msgId: String?)

    @Query("UPDATE messages SET chatId = :newId WHERE chatId = :oldId")
    fun remapMessages(oldId: String, newId: String)

    @Query("DELETE FROM chats WHERE id = :id")
    fun delete(id: String)

    @Transaction
    fun remap(oldId: String, newId: String) {
        remapMessages(oldId, newId)
        delete(oldId)
    }

    @Query("DELETE FROM messages WHERE chatId = :chatId")
    fun deleteMessages(chatId: String)

    @Transaction
    fun deleteChat(chatId: String) {
        deleteMessages(chatId)
        delete(chatId)
    }

    @Query("SELECT COUNT(*) FROM chats")
    fun count(): Int
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY ts ASC LIMIT :limit")
    fun observeMessages(chatId: String, limit: Int): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY ts ASC, rowid ASC LIMIT :limit")
    fun messages(chatId: String, limit: Int): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :id")
    fun byId(id: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY ts ASC, rowid ASC LIMIT 1")
    fun first(chatId: String): MessageEntity?

    @Upsert
    fun upsert(message: MessageEntity)

    @Query("UPDATE messages SET status = :status WHERE id = :id")
    fun setStatus(id: String, status: String)

    @Query("UPDATE messages SET text = :text, edited = 1 WHERE id = :id")
    fun edit(id: String, text: String)

    @Query("UPDATE messages SET deleted = 1, text = '' WHERE id = :id")
    fun markDeleted(id: String)

    @Query("UPDATE messages SET reactions = :reactions WHERE id = :id")
    fun setReactions(id: String, reactions: String)

    @Query("UPDATE messages SET pinned = :pinned WHERE id = :id")
    fun setPinned(id: String, pinned: Boolean)

    @Query("SELECT * FROM messages WHERE chatId = :chatId AND deleted = 0 AND (text LIKE '%' || :q || '%' OR replyPreview LIKE '%' || :q || '%') ORDER BY ts DESC LIMIT 200")
    fun search(chatId: String, q: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE deleted = 0 AND (text LIKE '%' || :q || '%' OR replyPreview LIKE '%' || :q || '%') ORDER BY ts DESC LIMIT 200")
    fun searchAll(q: String): List<MessageEntity>

    @Query("DELETE FROM messages WHERE chatId = :chatId")
    fun deleteForChat(chatId: String)

    @Query("SELECT COUNT(*) FROM messages")
    fun count(): Int
}

@Dao
interface PeerDao {
    @Query("SELECT * FROM peers ORDER BY name COLLATE NOCASE")
    fun observePeers(): Flow<List<PeerEntity>>

    @Query("SELECT * FROM peers ORDER BY name COLLATE NOCASE")
    fun peers(): List<PeerEntity>

    @Query("SELECT * FROM peers WHERE friend = 1 ORDER BY name COLLATE NOCASE")
    fun observeFriends(): Flow<List<PeerEntity>>

    @Query("SELECT * FROM peers WHERE id = :id")
    fun byId(id: String): PeerEntity?

    @Upsert
    fun upsert(peer: PeerEntity)

    @Query("UPDATE peers SET friend = :friend WHERE id = :id")
    fun setFriend(id: String, friend: Boolean)

    @Query("UPDATE peers SET avatar = :avatar WHERE id = :id")
    fun setAvatar(id: String, avatar: String?)

    @Query("DELETE FROM peers WHERE id = :id")
    fun delete(id: String)
}
