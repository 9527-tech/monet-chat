package com.monet.chat.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [ChatEntity::class, MessageEntity::class, PeerEntity::class],
    version = 2,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun messageDao(): MessageDao
    abstract fun peerDao(): PeerDao

    companion object {
        const val NAME = "monet-room.db"
        const val LEGACY_NAME = "monet-native.db" // 2.0.0 hand-rolled SQLiteOpenHelper database
    }
}
