package com.thesystem.ai.data.repo

import com.thesystem.ai.automation.ReminderScheduler
import com.thesystem.ai.data.db.*
import com.thesystem.ai.domain.Dates
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TaskRepository @Inject constructor(private val dao: TaskDao) {
    fun observeAll(): Flow<List<TaskEntity>> = dao.observeAll()
    suspend fun get(id: Long) = dao.get(id)
    suspend fun open() = dao.open()
    suspend fun all() = dao.all()
    suspend fun save(t: TaskEntity): Long = if (t.id == 0L) dao.insert(t) else { dao.update(t); t.id }
    suspend fun delete(id: Long) = dao.delete(id)
    suspend fun setDone(id: Long, done: Boolean): TaskEntity? {
        val t = dao.get(id) ?: return null
        val n = t.copy(status = if (done) "DONE" else "TODO", completedAt = if (done) System.currentTimeMillis() else null)
        dao.update(n); return n
    }
}

@Singleton
class GoalRepository @Inject constructor(private val dao: GoalDao, private val taskDao: TaskDao) {
    fun observeAll(): Flow<List<GoalEntity>> = dao.observeAll()
    suspend fun get(id: Long) = dao.get(id)
    suspend fun all() = dao.all()
    suspend fun save(g: GoalEntity): Long = if (g.id == 0L) dao.insert(g) else { dao.update(g); g.id }
    suspend fun delete(id: Long) { taskDao.clearGoal(id); dao.delete(id) }
    suspend fun setProgress(id: Long, p: Int): GoalEntity? {
        val g = dao.get(id) ?: return null
        val v = p.coerceIn(0, 100)
        val n = g.copy(progress = v, status = if (v >= 100) "DONE" else "ACTIVE")
        dao.update(n); return n
    }
}

@Singleton
class HabitRepository @Inject constructor(private val habits: HabitDao, private val records: HabitRecordDao) {
    fun observeAll(): Flow<List<HabitEntity>> = habits.observeAll()
    fun observeRecords(): Flow<List<HabitRecordEntity>> = records.observeAll()
    suspend fun get(id: Long) = habits.get(id)
    suspend fun all() = habits.all()
    suspend fun save(h: HabitEntity): Long = if (h.id == 0L) habits.insert(h) else { habits.update(h); h.id }
    suspend fun delete(id: Long) = habits.delete(id)
    suspend fun record(habitId: Long, date: LocalDate = Dates.today()): Boolean =
        records.insert(HabitRecordEntity(habitId = habitId, date = date.toString())) != -1L
    suspend fun toggle(habitId: Long, date: LocalDate = Dates.today()) {
        if (records.exists(habitId, date.toString()) > 0) records.delete(habitId, date.toString()) else record(habitId, date)
    }
    suspend fun dates(habitId: Long): Set<LocalDate> =
        records.dates(habitId).mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()
}

@Singleton
class StudyRepository @Inject constructor(val dao: StudyDao) {
    fun observeSubjects() = dao.observeSubjects()
    fun observeChapters() = dao.observeChapters()
    fun observeSessions() = dao.observeSessions()
}

@Singleton
class MemoryRepository @Inject constructor(private val dao: MemoryDao) {
    fun observeAll(): Flow<List<MemoryEntity>> = dao.observeAll()
    suspend fun get(id: Long) = dao.get(id)

    suspend fun search(query: String, limit: Int = 8): List<MemoryEntity> {
        val words = query.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }.take(8)
        if (words.isEmpty()) return emptyList()
        val fts = words.joinToString(" OR ") { "$it*" }
        val hits = try { dao.ftsSearch(fts, limit) } catch (e: Exception) { emptyList() }
        if (hits.isNotEmpty()) return hits
        val out = LinkedHashMap<Long, MemoryEntity>()
        for (w in words) { dao.like(w, limit).forEach { out[it.id] = it }; if (out.size >= limit) break }
        return out.values.take(limit)
    }

    suspend fun save(content: String, tag: String = ""): Long = dao.insert(MemoryEntity(content = content.trim(), tag = tag.trim()))
    suspend fun update(id: Long, content: String, tag: String? = null): Boolean {
        val m = dao.get(id) ?: return false
        dao.update(m.copy(content = content.trim(), tag = tag ?: m.tag, updatedAt = System.currentTimeMillis())); return true
    }
    suspend fun delete(id: Long) = dao.delete(id)
}

@Singleton
class ReminderRepository @Inject constructor(private val dao: ReminderDao, private val scheduler: ReminderScheduler) {
    fun observeAll(): Flow<List<ReminderEntity>> = dao.observeAll()
    suspend fun get(id: Long) = dao.get(id)
    suspend fun create(title: String, at: Long, repeatDaily: Boolean): Long {
        val id = dao.insert(ReminderEntity(title = title, triggerAt = at, repeatDaily = repeatDaily))
        scheduler.schedule(dao.get(id)!!); return id
    }
    suspend fun update(r: ReminderEntity) { dao.update(r); if (r.active) scheduler.schedule(r) else scheduler.cancel(r.id) }
    suspend fun cancel(id: Long) { scheduler.cancel(id); dao.delete(id) }
}
