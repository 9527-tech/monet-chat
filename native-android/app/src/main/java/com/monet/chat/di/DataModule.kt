package com.monet.chat.di

import android.content.Context
import androidx.room.Room
import com.monet.chat.data.AppDatabase
import com.monet.chat.data.ChatDao
import com.monet.chat.data.MessageDao
import com.monet.chat.data.PeerDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.NAME)
            // Transitional: the 2.0.0 view model still performs a few reads on the main thread.
            // Removed once the remaining call sites move to coroutines/Flow.
            .allowMainThreadQueries()
            .build()

    @Provides fun provideChatDao(db: AppDatabase): ChatDao = db.chatDao()
    @Provides fun provideMessageDao(db: AppDatabase): MessageDao = db.messageDao()
    @Provides fun providePeerDao(db: AppDatabase): PeerDao = db.peerDao()
}
