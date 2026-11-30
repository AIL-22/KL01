package com.thesystem.ai.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

@Database(
    entities = [
        TaskEntity::class, GoalEntity::class, HabitEntity::class, HabitRecordEntity::class,
        StudySubjectEntity::class, StudyChapterEntity::class, StudyPlanEntity::class, StudySessionEntity::class,
        ConversationEntity::class, MessageEntity::class, MemoryEntity::class, MemoryFts::class,
        ReminderEntity::class, ReportEntity::class, AttachmentEntity::class, ApiKeyEntity::class,
        WebsiteMonitorEntity::class, AgentActionEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao
    abstract fun goalDao(): GoalDao
    abstract fun habitDao(): HabitDao
    abstract fun habitRecordDao(): HabitRecordDao
    abstract fun studyDao(): StudyDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun memoryDao(): MemoryDao
    abstract fun reminderDao(): ReminderDao
    abstract fun reportDao(): ReportDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun apiKeyDao(): ApiKeyDao
    abstract fun monitorDao(): MonitorDao
    abstract fun actionDao(): ActionDao

    companion object {
        fun build(ctx: Context): AppDatabase =
            Room.databaseBuilder(ctx, AppDatabase::class.java, "system_ai.db")
                .addMigrations(*Migrations.ALL)   // never destructive: user data must survive updates
                .build()
    }
}

/**
 * Add a Migration here whenever the schema version is increased, e.g.:
 * val M_1_2 = object : Migration(1, 2) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE ...") } }
 */
object Migrations {
    val ALL: Array<Migration> = arrayOf()
}
