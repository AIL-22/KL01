package com.thesystem.ai.domain

import android.content.Context
import com.thesystem.ai.R
import com.thesystem.ai.data.db.*
import com.thesystem.ai.data.repo.HabitRepository
import com.thesystem.ai.security.AppSettings
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Local-only analytics. Works fully offline. */
@Singleton
class Productivity @Inject constructor(
    private val taskDao: TaskDao,
    private val goalDao: GoalDao,
    private val habitRepo: HabitRepository,
    private val studyDao: StudyDao,
    private val reportDao: ReportDao,
    private val settings: AppSettings
) {
    suspend fun scored(): List<ScoredTask> {
        val tasks = taskDao.open()
        val goals = goalDao.all().associateBy { it.id }
        val byId = tasks.associateBy { it.id }
        val blocking = tasks.mapNotNull { it.dependsOnTaskId }.groupingBy { it }.eachCount()
        val ar = settings.now().language == "ar"
        val now = System.currentTimeMillis()
        return tasks.map { PriorityCalculator.score(it, now, goals, byId, blocking[it.id] ?: 0, ar) }
            .sortedByDescending { it.score }
    }

    suspend fun habitStats(h: HabitEntity): HabitStats = HabitMath.stats(h, habitRepo.dates(h.id))

    /** Structured numbers for the AI (it writes the narrative). */
    suspend fun analyze(days: Int): JSONObject {
        val d = days.coerceIn(1, 90)
        val since = Dates.startOfDay(Dates.today().minusDays((d - 1).toLong()))
        val tasks = taskDao.all()
        val now = System.currentTimeMillis()
        val completed = tasks.count { it.completedAt != null && it.completedAt >= since }
        val created = tasks.count { it.createdAt >= since }
        val overdue = tasks.count { it.status == "TODO" && it.dueAt != null && it.dueAt < now }
        val open = tasks.count { it.status == "TODO" }
        val sessions = studyDao.sessions().filter { it.scheduledAt >= since && it.scheduledAt <= now }
        val habits = JSONArray()
        for (h in habitRepo.all()) {
            val s = habitStats(h)
            habits.put(JSONObject().put("id", h.id).put("name", h.name).put("rate_percent", s.ratePercent).put("streak", s.streak))
        }
        val goals = JSONArray()
        goalDao.all().filter { it.status != "DONE" }.forEach {
            goals.put(JSONObject().put("id", it.id).put("title", it.title).put("progress", it.progress).put("target", Dates.iso(it.targetDate)))
        }
        return JSONObject()
            .put("days", d).put("tasks_completed", completed).put("tasks_created", created)
            .put("open_tasks", open).put("overdue_open_tasks", overdue)
            .put("completion_vs_created_percent", if (created == 0) JSONObject.NULL else completed * 100 / created)
            .put("study_planned_minutes", sessions.sumOf { it.plannedMinutes })
            .put("study_completed_minutes", sessions.sumOf { it.completedMinutes })
            .put("habits", habits).put("active_goals", goals)
    }

    suspend fun report(weekly: Boolean): String {
        val c = settings.localizedContext()
        val lang = settings.now().language
        val today = Dates.today()
        val from = if (weekly) today.minusDays(6) else today
        val since = Dates.startOfDay(from)
        val now = System.currentTimeMillis()
        val fmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.forLanguageTag(lang))
        val tasks = taskDao.all()
        val done = tasks.count { it.completedAt != null && it.completedAt >= since }
        val created = tasks.count { it.createdAt >= since }
        val overdue = tasks.count { it.status == "TODO" && it.dueAt != null && it.dueAt < now }
        val dueToday = tasks.count { it.status == "TODO" && it.dueAt != null && it.dueAt in now..Dates.endOfDay(today) }
        val sessions = studyDao.sessions().filter { it.scheduledAt in since..Dates.endOfDay(today) }
        val studyDone = sessions.sumOf { it.completedMinutes }
        val studyPlanned = sessions.sumOf { it.plannedMinutes }
        val habits = habitRepo.all()
        val sb = StringBuilder()
        if (weekly) sb.appendLine(c.getString(R.string.rep_weekly_title, from.format(fmt) + " – " + today.format(fmt)))
        else sb.appendLine(c.getString(R.string.rep_daily_title, today.format(fmt)))
        sb.appendLine()
        sb.appendLine(c.getString(R.string.rep_tasks_done, done))
        if (weekly) {
            sb.appendLine(c.getString(R.string.rep_week_created, created))
            if (created > 0) sb.appendLine(c.getString(R.string.rep_completion_rate, (done * 100 / created).coerceAtMost(100)))
        } else sb.appendLine(c.getString(R.string.rep_tasks_due_today, dueToday))
        sb.appendLine(c.getString(R.string.rep_overdue, overdue))
        if (weekly) sb.appendLine(c.getString(R.string.rep_study_planned_done, studyDone, studyPlanned))
        else sb.appendLine(c.getString(R.string.rep_study_min, studyDone))

        val lowHabits = mutableListOf<String>()
        if (habits.isNotEmpty()) {
            sb.appendLine().appendLine(c.getString(R.string.rep_habits_header))
            var doneToday = 0
            for (h in habits) {
                val s = habitStats(h)
                if (s.doneThisPeriod) doneToday++
                sb.appendLine("• " + c.getString(R.string.rep_habit_line, h.name, s.ratePercent, s.streak))
                if (s.ratePercent < 50) lowHabits += h.name
            }
            if (!weekly) sb.appendLine(c.getString(R.string.rep_habits_today, doneToday, habits.size))
        }
        val goals = goalDao.all().filter { it.status != "DONE" }
        if (goals.isNotEmpty() && weekly) {
            sb.appendLine().appendLine(c.getString(R.string.rep_goals_header))
            goals.forEach { sb.appendLine("• " + c.getString(R.string.rep_goal_line, it.title, it.progress)) }
        }
        val top = scored().take(3)
        if (top.isNotEmpty()) {
            sb.appendLine().appendLine(c.getString(R.string.rep_top_header))
            top.forEach { sb.appendLine("• ${it.task.title} (${it.score}) — ${it.reasons.joinToString("، ".takeIf { lang == "ar" } ?: ", ")}") }
        }
        // Simple, transparent insights about consistency
        val insights = mutableListOf<String>()
        val openCount = tasks.count { it.status == "TODO" }
        if (openCount > 0 && overdue * 100 / openCount >= 30) insights += c.getString(R.string.rep_ins_overdue)
        lowHabits.forEach { insights += c.getString(R.string.rep_ins_habit_low, it) }
        if (studyPlanned > 0 && studyDone * 100 / studyPlanned < 50) insights += c.getString(R.string.rep_ins_study_low)
        if (insights.isEmpty() && (done > 0 || habits.isNotEmpty())) insights += c.getString(R.string.rep_ins_good)
        if (insights.isNotEmpty()) {
            sb.appendLine().appendLine(c.getString(R.string.rep_insights_header))
            insights.forEach { sb.appendLine("• $it") }
        }
        val text = sb.toString().trim()
        reportDao.insert(ReportEntity(type = if (weekly) "WEEKLY" else "DAILY", content = text))
        return text
    }

    fun isoWeekKey(d: LocalDate = Dates.today()): String {
        val monday = d.with(DayOfWeek.MONDAY)
        return monday.toString()
    }
}
