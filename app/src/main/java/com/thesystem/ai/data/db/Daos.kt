package com.thesystem.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao interface TaskDao {
    @Insert suspend fun insert(t: TaskEntity): Long
    @Update suspend fun update(t: TaskEntity)
    @Query("DELETE FROM tasks WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM tasks ORDER BY CASE status WHEN 'TODO' THEN 0 ELSE 1 END, dueAt IS NULL, dueAt, priority DESC")
    fun observeAll(): Flow<List<TaskEntity>>
    @Query("SELECT * FROM tasks WHERE id = :id") suspend fun get(id: Long): TaskEntity?
    @Query("SELECT * FROM tasks WHERE status = 'TODO'") suspend fun open(): List<TaskEntity>
    @Query("SELECT * FROM tasks") suspend fun all(): List<TaskEntity>
    @Query("UPDATE tasks SET goalId = NULL WHERE goalId = :goalId") suspend fun clearGoal(goalId: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(l: List<TaskEntity>)
}

@Dao interface GoalDao {
    @Insert suspend fun insert(g: GoalEntity): Long
    @Update suspend fun update(g: GoalEntity)
    @Query("DELETE FROM goals WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM goals ORDER BY CASE status WHEN 'ACTIVE' THEN 0 ELSE 1 END, targetDate IS NULL, targetDate")
    fun observeAll(): Flow<List<GoalEntity>>
    @Query("SELECT * FROM goals WHERE id = :id") suspend fun get(id: Long): GoalEntity?
    @Query("SELECT * FROM goals") suspend fun all(): List<GoalEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(l: List<GoalEntity>)
}

@Dao interface HabitDao {
    @Insert suspend fun insert(h: HabitEntity): Long
    @Update suspend fun update(h: HabitEntity)
    @Query("DELETE FROM habits WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM habits ORDER BY id") fun observeAll(): Flow<List<HabitEntity>>
    @Query("SELECT * FROM habits WHERE id = :id") suspend fun get(id: Long): HabitEntity?
    @Query("SELECT * FROM habits") suspend fun all(): List<HabitEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(l: List<HabitEntity>)
}

@Dao interface HabitRecordDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(r: HabitRecordEntity): Long
    @Query("DELETE FROM habit_records WHERE habitId = :habitId AND date = :date") suspend fun delete(habitId: Long, date: String)
    @Query("SELECT * FROM habit_records") fun observeAll(): Flow<List<HabitRecordEntity>>
    @Query("SELECT * FROM habit_records") suspend fun all(): List<HabitRecordEntity>
    @Query("SELECT date FROM habit_records WHERE habitId = :habitId") suspend fun dates(habitId: Long): List<String>
    @Query("SELECT COUNT(*) FROM habit_records WHERE habitId = :habitId AND date = :date") suspend fun exists(habitId: Long, date: String): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(l: List<HabitRecordEntity>)
}

@Dao interface StudyDao {
    @Insert suspend fun insertSubject(s: StudySubjectEntity): Long
    @Update suspend fun updateSubject(s: StudySubjectEntity)
    @Query("DELETE FROM study_subjects WHERE id = :id") suspend fun deleteSubject(id: Long)
    @Query("SELECT * FROM study_subjects ORDER BY deadline IS NULL, deadline") fun observeSubjects(): Flow<List<StudySubjectEntity>>
    @Query("SELECT * FROM study_subjects WHERE id = :id") suspend fun getSubject(id: Long): StudySubjectEntity?
    @Query("SELECT * FROM study_subjects") suspend fun subjects(): List<StudySubjectEntity>

    @Insert suspend fun insertChapter(c: StudyChapterEntity): Long
    @Update suspend fun updateChapter(c: StudyChapterEntity)
    @Query("DELETE FROM study_chapters WHERE id = :id") suspend fun deleteChapter(id: Long)
    @Query("SELECT * FROM study_chapters ORDER BY subjectId, orderIndex, id") fun observeChapters(): Flow<List<StudyChapterEntity>>
    @Query("SELECT * FROM study_chapters ORDER BY subjectId, orderIndex, id") suspend fun chapters(): List<StudyChapterEntity>
    @Query("SELECT * FROM study_chapters WHERE id = :id") suspend fun getChapter(id: Long): StudyChapterEntity?

    @Insert suspend fun insertPlan(p: StudyPlanEntity): Long
    @Query("SELECT * FROM study_plans") suspend fun plans(): List<StudyPlanEntity>

    @Insert suspend fun insertSession(s: StudySessionEntity): Long
    @Update suspend fun updateSession(s: StudySessionEntity)
    @Query("DELETE FROM study_sessions WHERE id = :id") suspend fun deleteSession(id: Long)
    @Query("SELECT * FROM study_sessions ORDER BY scheduledAt") fun observeSessions(): Flow<List<StudySessionEntity>>
    @Query("SELECT * FROM study_sessions ORDER BY scheduledAt") suspend fun sessions(): List<StudySessionEntity>
    @Query("SELECT * FROM study_sessions WHERE id = :id") suspend fun getSession(id: Long): StudySessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertSubjects(l: List<StudySubjectEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertChapters(l: List<StudyChapterEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertPlans(l: List<StudyPlanEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertSessions(l: List<StudySessionEntity>)
}

@Dao interface ConversationDao {
    @Insert suspend fun insert(c: ConversationEntity): Long
    @Update suspend fun update(c: ConversationEntity)
    @Query("DELETE FROM conversations WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM conversations ORDER BY id DESC") fun observeAll(): Flow<List<ConversationEntity>>
    @Query("SELECT * FROM conversations WHERE id = :id") suspend fun get(id: Long): ConversationEntity?
    @Query("SELECT * FROM conversations ORDER BY id DESC LIMIT 1") suspend fun latest(): ConversationEntity?
}

@Dao interface MessageDao {
    @Insert suspend fun insert(m: MessageEntity): Long
    @Update suspend fun update(m: MessageEntity)
    @Query("SELECT * FROM messages WHERE conversationId = :c ORDER BY id") fun observe(c: Long): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages WHERE conversationId = :c ORDER BY id") suspend fun history(c: Long): List<MessageEntity>
    @Query("SELECT * FROM messages WHERE id = :id") suspend fun get(id: Long): MessageEntity?
    @Query("SELECT * FROM messages WHERE status = 'PENDING_AI' AND role = 'user' ORDER BY id") suspend fun pending(): List<MessageEntity>
    @Query("UPDATE messages SET status = :status, errorKind = :kind WHERE id = :id") suspend fun setStatus(id: Long, status: String, kind: String?)
}

@Dao interface MemoryDao {
    @Insert suspend fun insert(m: MemoryEntity): Long
    @Update suspend fun update(m: MemoryEntity)
    @Query("DELETE FROM memories WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM memories ORDER BY updatedAt DESC") fun observeAll(): Flow<List<MemoryEntity>>
    @Query("SELECT * FROM memories") suspend fun all(): List<MemoryEntity>
    @Query("SELECT * FROM memories WHERE id = :id") suspend fun get(id: Long): MemoryEntity?
    @Query("SELECT memories.* FROM memories JOIN memory_fts ON memories.id = memory_fts.rowid WHERE memory_fts MATCH :q LIMIT :limit")
    suspend fun ftsSearch(q: String, limit: Int): List<MemoryEntity>
    @Query("SELECT * FROM memories WHERE content LIKE '%' || :q || '%' OR tag LIKE '%' || :q || '%' ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun like(q: String, limit: Int): List<MemoryEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(l: List<MemoryEntity>)
}

@Dao interface ReminderDao {
    @Insert suspend fun insert(r: ReminderEntity): Long
    @Update suspend fun update(r: ReminderEntity)
    @Query("DELETE FROM reminders WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM reminders ORDER BY triggerAt") fun observeAll(): Flow<List<ReminderEntity>>
    @Query("SELECT * FROM reminders WHERE id = :id") suspend fun get(id: Long): ReminderEntity?
    @Query("SELECT * FROM reminders WHERE active = 1") suspend fun active(): List<ReminderEntity>
    @Query("SELECT * FROM reminders") suspend fun all(): List<ReminderEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(l: List<ReminderEntity>)
}

@Dao interface ReportDao {
    @Insert suspend fun insert(r: ReportEntity): Long
    @Query("SELECT * FROM reports ORDER BY id DESC LIMIT 60") fun observeAll(): Flow<List<ReportEntity>>
    @Query("DELETE FROM reports WHERE id = :id") suspend fun delete(id: Long)
}

@Dao interface AttachmentDao {
    @Insert suspend fun insert(a: AttachmentEntity): Long
    @Update suspend fun update(a: AttachmentEntity)
    @Query("DELETE FROM attachments WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM attachments WHERE conversationId = :c AND messageId IS NULL ORDER BY id") fun observeDrafts(c: Long): Flow<List<AttachmentEntity>>
    @Query("SELECT * FROM attachments WHERE conversationId = :c AND messageId IS NULL ORDER BY id") suspend fun drafts(c: Long): List<AttachmentEntity>
    @Query("SELECT * FROM attachments WHERE messageId = :m ORDER BY id") suspend fun byMessage(m: Long): List<AttachmentEntity>
    @Query("SELECT * FROM attachments WHERE id = :id") suspend fun get(id: Long): AttachmentEntity?
    @Query("SELECT * FROM attachments WHERE extractedText IS NOT NULL") suspend fun withText(): List<AttachmentEntity>
}

@Dao interface ApiKeyDao {
    @Insert suspend fun insert(k: ApiKeyEntity): Long
    @Update suspend fun update(k: ApiKeyEntity)
    @Query("DELETE FROM api_keys WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM api_keys ORDER BY isDefault DESC, priority, id") fun observeAll(): Flow<List<ApiKeyEntity>>
    @Query("SELECT * FROM api_keys WHERE enabled = 1 ORDER BY isDefault DESC, priority, id") suspend fun enabledOrdered(): List<ApiKeyEntity>
    @Query("SELECT * FROM api_keys ORDER BY isDefault DESC, priority, id") suspend fun all(): List<ApiKeyEntity>
    @Query("SELECT * FROM api_keys WHERE id = :id") suspend fun get(id: Long): ApiKeyEntity?
    @Query("UPDATE api_keys SET status = :status, lastCheckedAt = :at, lastError = :err WHERE id = :id")
    suspend fun setStatus(id: Long, status: String, at: Long, err: String?)
    @Query("UPDATE api_keys SET isDefault = (id = :id)") suspend fun setDefault(id: Long)
}

@Dao interface MonitorDao {
    @Insert suspend fun insert(m: WebsiteMonitorEntity): Long
    @Update suspend fun update(m: WebsiteMonitorEntity)
    @Query("DELETE FROM website_monitors WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM website_monitors ORDER BY id") fun observeAll(): Flow<List<WebsiteMonitorEntity>>
    @Query("SELECT * FROM website_monitors ORDER BY id") suspend fun all(): List<WebsiteMonitorEntity>
    @Query("SELECT * FROM website_monitors WHERE id = :id") suspend fun get(id: Long): WebsiteMonitorEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(l: List<WebsiteMonitorEntity>)
}

@Dao interface ActionDao {
    @Insert suspend fun insert(a: AgentActionEntity): Long
    @Update suspend fun update(a: AgentActionEntity)
    @Query("SELECT * FROM agent_actions WHERE id = :id") suspend fun get(id: Long): AgentActionEntity?
    @Query("SELECT * FROM agent_actions WHERE conversationId = :c AND status = 'PENDING' ORDER BY id") fun observePending(c: Long): Flow<List<AgentActionEntity>>
}
