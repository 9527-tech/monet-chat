package com.monet.chat.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File

/** One-time import of the 2.0.0 `monet-native.db` (SQLiteOpenHelper, version 1) into Room. */
object LegacyImport {
    private const val TAG = "MonetDb"

    fun run(context: Context, db: AppDatabase): Int {
        val legacy = context.getDatabasePath(AppDatabase.LEGACY_NAME)
        if (!legacy.exists()) return 0
        val chatDao = db.chatDao()
        val msgDao = db.messageDao()
        if (chatDao.count() > 0 || msgDao.count() > 0) {
            legacy.renameTo(File(legacy.parentFile, legacy.name + ".migrated"))
            return 0
        }
        var imported = 0
        runCatching {
            SQLiteDatabase.openDatabase(legacy.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
                old.rawQuery("SELECT id,type,name,peerId,room,lastTs,preview,online,unread FROM chats", null).use { c ->
                    while (c.moveToNext()) {
                        chatDao.upsert(
                            ChatEntity(
                                id = c.getString(0), type = c.getString(1), name = c.getString(2),
                                peerId = c.getStringOrNull(3), room = c.getStringOrNull(4), lastTs = c.getLong(5),
                                preview = c.getString(6), online = c.getInt(7) == 1, unread = c.getInt(8)
                            )
                        )
                        imported++
                    }
                }
                old.rawQuery("SELECT id,chatId,ts,fromMe,type,text,sender,status FROM messages", null).use { c ->
                    while (c.moveToNext()) {
                        msgDao.upsert(
                            MessageEntity(
                                id = c.getString(0), chatId = c.getString(1), ts = c.getLong(2), fromMe = c.getInt(3) == 1,
                                type = c.getString(4), text = c.getString(5), sender = c.getString(6), status = c.getString(7)
                            )
                        )
                        imported++
                    }
                }
            }
            legacy.renameTo(File(legacy.parentFile, legacy.name + ".migrated"))
        }.onFailure { Log.w(TAG, "legacy import failed: ${it.message}") }
        Log.i(TAG, "legacy import: $imported rows")
        return imported
    }

    private fun android.database.Cursor.getStringOrNull(index: Int): String? =
        if (isNull(index)) null else getString(index)
}
