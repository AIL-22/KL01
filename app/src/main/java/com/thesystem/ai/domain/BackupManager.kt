package com.thesystem.ai.domain

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.thesystem.ai.automation.ReminderScheduler
import com.thesystem.ai.data.db.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Local backup file. API keys and chat history are intentionally NOT included. */
data class BackupFile(
    val version: Int = 1,
    val exportedAt: Long = 0,
    val tasks: List<TaskEntity>? = null,
    val goals: List<GoalEntity>? = null,
    val habits: List<HabitEntity>? = null,
    val habitRecords: List<HabitRecordEntity>? = null,
    val subjects: List<StudySubjectEntity>? = null,
    val chapters: List<StudyChapterEntity>? = null,
    val plans: List<StudyPlanEntity>? = null,
    val sessions: List<StudySessionEntity>? = null,
    val memories: List<MemoryEntity>? = null,
    val reminders: List<ReminderEntity>? = null,
    val monitors: List<WebsiteMonitorEntity>? = null
)

@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val tasks: TaskDao, private val goals: GoalDao, private val habits: HabitDao, private val records: HabitRecordDao,
    private val study: StudyDao, private val memories: MemoryDao, private val reminders: ReminderDao, private val monitors: MonitorDao,
    private val scheduler: ReminderScheduler
) {
    private val gson = Gson()

    suspend fun export(uri: Uri, memoryOnly: Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            val b = if (memoryOnly) BackupFile(exportedAt = System.currentTimeMillis(), memories = memories.all())
            else BackupFile(
                exportedAt = System.currentTimeMillis(), tasks = tasks.all(), goals = goals.all(), habits = habits.all(),
                habitRecords = records.all(), subjects = study.subjects(), chapters = study.chapters(), plans = study.plans(),
                sessions = study.sessions(), memories = memories.all(), reminders = reminders.all(), monitors = monitors.all()
            )
            ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(gson.toJson(b).toByteArray(Charsets.UTF_8)) } != null
        } catch (e: Exception) { false }
    }

    /** Merges by id (existing rows with the same id are replaced). Returns false if the file is invalid. */
    suspend fun restore(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return@withContext false
            val b = gson.fromJson(text, BackupFile::class.java) ?: return@withContext false
            if (b.version != 1) return@withContext false
            b.tasks?.let { tasks.upsertAll(it) }
            b.goals?.let { goals.upsertAll(it) }
            b.habits?.let { habits.upsertAll(it) }
            b.habitRecords?.let { records.upsertAll(it) }
            b.subjects?.let { study.upsertSubjects(it) }
            b.chapters?.let { study.upsertChapters(it) }
            b.plans?.let { study.upsertPlans(it) }
            b.sessions?.let { study.upsertSessions(it) }
            b.memories?.let { memories.upsertAll(it) }
            b.reminders?.let { reminders.upsertAll(it); scheduler.rescheduleAll() }
            b.monitors?.let { monitors.upsertAll(it) }
            true
        } catch (e: Exception) { false }
    }
}
