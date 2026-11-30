package com.thesystem.ai.data.db

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides @Singleton fun db(@ApplicationContext c: Context): AppDatabase = AppDatabase.build(c)
    @Provides fun tasks(d: AppDatabase) = d.taskDao()
    @Provides fun goals(d: AppDatabase) = d.goalDao()
    @Provides fun habits(d: AppDatabase) = d.habitDao()
    @Provides fun habitRecords(d: AppDatabase) = d.habitRecordDao()
    @Provides fun study(d: AppDatabase) = d.studyDao()
    @Provides fun conversations(d: AppDatabase) = d.conversationDao()
    @Provides fun messages(d: AppDatabase) = d.messageDao()
    @Provides fun memories(d: AppDatabase) = d.memoryDao()
    @Provides fun reminders(d: AppDatabase) = d.reminderDao()
    @Provides fun reports(d: AppDatabase) = d.reportDao()
    @Provides fun attachments(d: AppDatabase) = d.attachmentDao()
    @Provides fun apiKeys(d: AppDatabase) = d.apiKeyDao()
    @Provides fun monitors(d: AppDatabase) = d.monitorDao()
    @Provides fun actions(d: AppDatabase) = d.actionDao()
}
