package com.monet.chat

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.UUID

data class Chat(
    val id: String,
    val type: String, // dm | group | system
    val name: String,
    val peerId: String? = null,
    val room: String? = null,
    val lastTs: Long = 0,
    val preview: String = "",
    val online: Boolean = false,
    val unread: Int = 0
)

data class Message(
    val id: String,
    val chatId: String,
    val ts: Long,
    val fromMe: Boolean,
    val type: String, // text | system | call | image | file | voice
    val text: String,
    val sender: String = "",
    val status: String = "sent"
)

class ChatDb(context: Context) : SQLiteOpenHelper(context, "monet-native.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE chats(
                id TEXT PRIMARY KEY, type TEXT NOT NULL, name TEXT NOT NULL,
                peerId TEXT, room TEXT, lastTs INTEGER NOT NULL DEFAULT 0,
                preview TEXT NOT NULL DEFAULT '', online INTEGER NOT NULL DEFAULT 0,
                unread INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL(
            """CREATE TABLE messages(
                id TEXT PRIMARY KEY, chatId TEXT NOT NULL, ts INTEGER NOT NULL,
                fromMe INTEGER NOT NULL, type TEXT NOT NULL, text TEXT NOT NULL,
                sender TEXT NOT NULL DEFAULT '', status TEXT NOT NULL DEFAULT 'sent'
            )"""
        )
        db.execSQL("CREATE INDEX idx_messages_chat ON messages(chatId, ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun onOpen(db: SQLiteDatabase) {
        // Legacy placeholder title for rooms nobody has joined yet → show the room code instead.
        db.execSQL("UPDATE chats SET name = '对话 ' || room WHERE name = '新对话' AND room IS NOT NULL AND room != ''")
    }

    fun chats(): List<Chat> {
        val out = mutableListOf<Chat>()
        readableDatabase.rawQuery(
            "SELECT id,type,name,peerId,room,lastTs,preview,online,unread FROM chats ORDER BY lastTs DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += Chat(
                    c.getString(0), c.getString(1), c.getString(2),
                    c.getStringOrNull(3), c.getStringOrNull(4), c.getLong(5),
                    c.getString(6), c.getInt(7) == 1, c.getInt(8)
                )
            }
        }
        return out
    }

    fun chat(id: String): Chat? {
        readableDatabase.rawQuery(
            "SELECT id,type,name,peerId,room,lastTs,preview,online,unread FROM chats WHERE id=?",
            arrayOf(id)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return Chat(
                c.getString(0), c.getString(1), c.getString(2),
                c.getStringOrNull(3), c.getStringOrNull(4), c.getLong(5),
                c.getString(6), c.getInt(7) == 1, c.getInt(8)
            )
        }
    }

    fun messages(chatId: String, limit: Int = 200): List<Message> {
        val out = mutableListOf<Message>()
        readableDatabase.rawQuery(
            "SELECT id,chatId,ts,fromMe,type,text,sender,status FROM messages WHERE chatId=? ORDER BY ts ASC LIMIT ?",
            arrayOf(chatId, limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out += Message(
                    c.getString(0), c.getString(1), c.getLong(2),
                    c.getInt(3) == 1, c.getString(4), c.getString(5),
                    c.getString(6), c.getString(7)
                )
            }
        }
        return out
    }

    fun insertMessage(message: Message) {
        val v = ContentValues().apply {
            put("id", message.id)
            put("chatId", message.chatId)
            put("ts", message.ts)
            put("fromMe", if (message.fromMe) 1 else 0)
            put("type", message.type)
            put("text", message.text)
            put("sender", message.sender)
            put("status", message.status)
        }
        writableDatabase.insertWithOnConflict("messages", null, v, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL(
            "UPDATE chats SET lastTs=?, preview=? WHERE id=?",
            arrayOf(message.ts, previewFor(message), message.chatId)
        )
    }

    fun upsertChat(chat: Chat) {
        val v = ContentValues().apply {
            put("id", chat.id)
            put("type", chat.type)
            put("name", chat.name)
            put("peerId", chat.peerId)
            put("room", chat.room)
            put("lastTs", chat.lastTs)
            put("preview", chat.preview)
            put("online", if (chat.online) 1 else 0)
            put("unread", chat.unread)
        }
        writableDatabase.insertWithOnConflict("chats", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun markerRead(chatId: String) {
        writableDatabase.execSQL("UPDATE chats SET unread=0 WHERE id=?", arrayOf(chatId))
    }

    fun remapChat(oldId: String, newId: String) {
        writableDatabase.execSQL("UPDATE messages SET chatId=? WHERE chatId=?", arrayOf(newId, oldId))
        writableDatabase.delete("chats", "id=?", arrayOf(oldId))
    }

    fun deleteChat(chatId: String) {
        writableDatabase.delete("messages", "chatId=?", arrayOf(chatId))
        writableDatabase.delete("chats", "id=?", arrayOf(chatId))
    }

    fun seedWelcome(identity: Identity) {
        if (chat("welcome") != null) return
        val ts = System.currentTimeMillis()
        upsertChat(Chat("welcome", "system", "Monet Chat", lastTs = ts, preview = "原生客户端已就绪"))
        insertMessage(
            Message(
                id = UUID.randomUUID().toString(),
                chatId = "welcome",
                ts = ts,
                fromMe = false,
                type = "system",
                text = "你好，${identity.name}。这是原生 Material 3 客户端，颜色会自动跟随系统壁纸。"
            )
        )
    }

    private fun previewFor(message: Message): String = when (message.type) {
        "text" -> message.text.take(80)
        "image" -> "[图片]"
        "file" -> "[文件] " + (message.fileCard()?.name ?: "")
        "voice" -> "[语音] " + (message.fileCard()?.let { formatDuration(it.duration) } ?: "")
        "call" -> "[通话] " + (message.callCard()?.label ?: "")
        else -> message.text.take(80)
    }
}

private fun android.database.Cursor.getStringOrNull(index: Int): String? =
    if (isNull(index)) null else getString(index)
