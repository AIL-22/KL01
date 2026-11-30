package com.thesystem.ai.ai

import com.thesystem.ai.data.db.*
import com.thesystem.ai.data.repo.*
import com.thesystem.ai.domain.Dates
import com.thesystem.ai.domain.Productivity
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton

private class P(val n: String, val t: String, val d: String, val req: Boolean = false, val items: String? = null)
private class Spec(val name: String, val desc: String, val params: List<P>, val confirm: Boolean = false)
private fun s(name: String, desc: String, vararg p: P, confirm: Boolean = false) = Spec(name, desc, p.toList(), confirm)
private fun str(n: String, d: String, req: Boolean = false) = P(n, "STRING", d, req)
private fun num(n: String, d: String, req: Boolean = false) = P(n, "INTEGER", d, req)
private fun bool(n: String, d: String) = P(n, "BOOLEAN", d)

/**
 * Controlled tool layer. Gemini can only call these named, validated functions.
 * It never touches SQL. Destructive / sensitive tools require explicit user confirmation in the UI.
 */
@Singleton
class AgentTools @Inject constructor(
    private val tasks: TaskRepository, private val goals: GoalRepository, private val habits: HabitRepository,
    private val study: StudyRepository, private val memory: MemoryRepository, private val reminders: ReminderRepository,
    private val attachmentDao: AttachmentDao, private val monitorDao: MonitorDao, private val checker: WebsiteChecker,
    private val productivity: Productivity
) {
    private val dt = "ISO date or date-time, e.g. 2026-12-01 or 2026-12-01T18:30 (device local time)"
    private val specs: List<Spec> = listOf(
        s("create_task", "Create a task.", str("title", "Task title", true), str("description", "Details"), str("due", dt), num("priority", "Importance 1 (low) to 5 (critical)"), str("category", "Category"), num("estimated_minutes", "Estimated duration in minutes"), num("goal_id", "Related goal id"), num("depends_on_task_id", "Task that must be done first")),
        s("update_task", "Update fields of a task.", num("id", "Task id", true), str("title", "New title"), str("description", "New description"), str("due", dt), num("priority", "1-5"), str("category", "Category"), num("estimated_minutes", "Minutes"), num("goal_id", "Goal id")),
        s("delete_task", "Delete a task (user must confirm).", num("id", "Task id", true), confirm = true),
        s("complete_task", "Mark a task as done.", num("id", "Task id", true)),
        s("get_today_tasks", "List open tasks due today."),
        s("get_overdue_tasks", "List open overdue tasks."),
        s("create_goal", "Create a goal.", str("title", "Goal title", true), str("description", "Details"), str("target_date", dt)),
        s("update_goal", "Update a goal.", num("id", "Goal id", true), str("title", "Title"), str("description", "Description"), str("target_date", dt), str("status", "ACTIVE or DONE")),
        s("get_goals", "List goals with progress."),
        s("update_goal_progress", "Set goal progress 0-100.", num("id", "Goal id", true), num("progress", "0-100", true)),
        s("create_habit", "Create a habit.", str("name", "Habit name", true), str("description", "Description"), str("frequency", "DAILY or WEEKLY")),
        s("record_habit_completion", "Record that a habit was done.", num("habit_id", "Habit id", true), str("date", "yyyy-MM-dd, default today")),
        s("get_habit_statistics", "Habit streaks and completion rates.", num("habit_id", "Habit id; omit for all habits")),
        s("create_study_plan", "Create a study subject with chapters and scheduled sessions.", str("subject", "Subject name", true), str("deadline", dt), P("chapters", "ARRAY", "Chapter titles", false, "STRING"), num("minutes_per_session", "Minutes per session"), num("sessions_per_week", "Sessions per week when no chapters are given"), str("start", dt), num("priority", "1-5")),
        s("update_study_plan", "Update a study subject or one of its sessions.", num("subject_id", "Subject id", true), str("name", "New name"), str("deadline", dt), num("priority", "1-5"), num("session_id", "Session to update"), num("completed_minutes", "Minutes studied in that session"), bool("done", "Mark session done"), str("scheduled_at", dt)),
        s("get_study_schedule", "Upcoming unfinished study sessions.", num("days_ahead", "Default 14")),
        s("calculate_priorities", "Rank open tasks with transparent scores and reasons.", num("limit", "Default 10")),
        s("analyze_productivity", "Productivity statistics for the last N days.", num("days", "Default 7")),
        s("generate_daily_report", "Generate and save today's report."),
        s("generate_weekly_report", "Generate and save the last-7-days report."),
        s("search_memory", "Search saved memories.", str("query", "Keywords", true)),
        s("save_memory", "Save a fact the user explicitly asked to remember.", str("content", "Fact to remember", true), str("tag", "Short tag")),
        s("update_memory", "Update a saved memory.", num("id", "Memory id", true), str("content", "New content", true)),
        s("delete_memory", "Delete a memory (user must confirm).", num("id", "Memory id", true), confirm = true),
        s("schedule_reminder", "Schedule a local reminder notification.", str("title", "Reminder text", true), str("time", dt, true), bool("repeat_daily", "Repeat every day")),
        s("update_reminder", "Change a reminder.", num("id", "Reminder id", true), str("title", "Text"), str("time", dt), bool("repeat_daily", "Repeat every day")),
        s("cancel_reminder", "Cancel a reminder (user must confirm).", num("id", "Reminder id", true), confirm = true),
        s("search_attached_files", "Search text of files the user attached earlier.", str("query", "Keywords", true)),
        s("analyze_attachment", "Get the extracted text of an attached file by id or name.", num("attachment_id", "Attachment id"), str("name", "File name")),
        s("compare_attachments", "Get extracted text of several attachments to compare.", P("attachment_ids", "ARRAY", "Attachment ids", true, "INTEGER")),
        s("add_website_monitor", "Monitor a public https website for changes (user must confirm).", str("url", "https URL", true), num("interval_minutes", "At least 60"), confirm = true),
        s("check_website_changes", "Check monitored websites now.", num("monitor_id", "Monitor id; omit for all"))
    )
    private val byName = specs.associateBy { it.name }

    fun needsConfirmation(name: String) = byName[name]?.confirm == true

    fun declarations(): JSONArray = JSONArray().also { arr ->
        specs.forEach { sp ->
            val o = JSONObject().put("name", sp.name).put("description", sp.desc)
            if (sp.params.isNotEmpty()) {
                val props = JSONObject(); val req = JSONArray()
                sp.params.forEach { p ->
                    val po = JSONObject().put("type", p.t).put("description", p.d)
                    if (p.items != null) po.put("items", JSONObject().put("type", p.items))
                    props.put(p.n, po); if (p.req) req.put(p.n)
                }
                val schema = JSONObject().put("type", "OBJECT").put("properties", props)
                if (req.length() > 0) schema.put("required", req)
                o.put("parameters", schema)
            }
            arr.put(o)
        }
    }

    /** Strict argument validation before anything runs. */
    fun validate(name: String, a: JSONObject) {
        val sp = byName[name] ?: throw ToolException("unknown tool")
        for (p in sp.params) {
            val present = a.has(p.n) && !a.isNull(p.n)
            if (p.req && !present) throw ToolException("missing argument: ${p.n}")
            if (!present) continue
            val v = a.get(p.n)
            val ok = when (p.t) {
                "STRING" -> v is String || v is Number
                "INTEGER" -> v is Number || (v is String && v.toDoubleOrNull() != null)
                "BOOLEAN" -> v is Boolean
                "ARRAY" -> v is JSONArray
                else -> true
            }
            if (!ok) throw ToolException("wrong type for ${p.n}")
        }
    }

    suspend fun describe(name: String, a: JSONObject): String = when (name) {
        "delete_task" -> a.lng("id")?.let { tasks.get(it)?.title } ?: "#${a.lng("id")}"
        "delete_memory" -> a.lng("id")?.let { memory.get(it)?.content?.take(60) } ?: "#${a.lng("id")}"
        "cancel_reminder" -> a.lng("id")?.let { reminders.get(it)?.title } ?: "#${a.lng("id")}"
        "add_website_monitor" -> a.str("url") ?: ""
        else -> name
    }

    private fun ok(vararg kv: Pair<String, Any?>): JSONObject = JSONObject().put("ok", true).also { o -> kv.forEach { o.put(it.first, it.second ?: JSONObject.NULL) } }
    private fun date(a: JSONObject, k: String, h: Int = 23, m: Int = 59): Long? {
        val s = a.str(k) ?: return null
        return Dates.parse(s, h, m) ?: throw ToolException("$k must be an ISO date or date-time")
    }

    suspend fun execute(name: String, a: JSONObject): JSONObject {
        validate(name, a)
        val now = System.currentTimeMillis()
        return when (name) {
            "create_task" -> {
                val goalId = a.lng("goal_id")?.also { if (goals.get(it) == null) throw ToolException("goal not found") }
                val dep = a.lng("depends_on_task_id")?.also { if (tasks.get(it) == null) throw ToolException("dependency task not found") }
                val t = TaskEntity(title = a.need("title"), description = a.str("description") ?: "", dueAt = date(a, "due"),
                    priority = (a.int("priority") ?: 3).coerceIn(1, 5), category = a.str("category") ?: "",
                    estimatedMinutes = (a.int("estimated_minutes") ?: 0).coerceAtLeast(0), goalId = goalId, dependsOnTaskId = dep)
                ok("task" to tasks.save(t).let { t.copy(id = it).json() })
            }
            "update_task" -> {
                val t = tasks.get(a.lng("id")!!) ?: throw ToolException("task not found")
                val n = t.copy(title = a.str("title") ?: t.title, description = a.str("description") ?: t.description,
                    dueAt = if (a.has("due")) date(a, "due") else t.dueAt, priority = a.int("priority")?.coerceIn(1, 5) ?: t.priority,
                    category = a.str("category") ?: t.category, estimatedMinutes = a.int("estimated_minutes")?.coerceAtLeast(0) ?: t.estimatedMinutes,
                    goalId = a.lng("goal_id")?.takeIf { goals.get(it) != null } ?: t.goalId)
                tasks.save(n); ok("task" to n.json())
            }
            "delete_task" -> { val id = a.lng("id")!!; if (tasks.get(id) == null) throw ToolException("task not found"); tasks.delete(id); ok("deleted" to id) }
            "complete_task" -> ok("task" to (tasks.setDone(a.lng("id")!!, true) ?: throw ToolException("task not found")).json())
            "get_today_tasks" -> {
                val end = Dates.endOfDay()
                ok("tasks" to tasks.open().filter { it.dueAt != null && it.dueAt <= end && it.dueAt >= Dates.startOfDay() }.toJsonArray { it.json() })
            }
            "get_overdue_tasks" -> ok("tasks" to tasks.open().filter { it.dueAt != null && it.dueAt < now }.toJsonArray { it.json() })
            "create_goal" -> {
                val g = GoalEntity(title = a.need("title"), description = a.str("description") ?: "", targetDate = date(a, "target_date"))
                ok("goal" to g.copy(id = goals.save(g)).json())
            }
            "update_goal" -> {
                val g = goals.get(a.lng("id")!!) ?: throw ToolException("goal not found")
                val st = a.str("status")?.uppercase()?.also { if (it != "ACTIVE" && it != "DONE") throw ToolException("status must be ACTIVE or DONE") }
                val n = g.copy(title = a.str("title") ?: g.title, description = a.str("description") ?: g.description,
                    targetDate = if (a.has("target_date")) date(a, "target_date") else g.targetDate, status = st ?: g.status)
                goals.save(n); ok("goal" to n.json())
            }
            "get_goals" -> ok("goals" to goals.all().toJsonArray { it.json() })
            "update_goal_progress" -> {
                val p = a.int("progress")!!; if (p !in 0..100) throw ToolException("progress must be 0..100")
                ok("goal" to (goals.setProgress(a.lng("id")!!, p) ?: throw ToolException("goal not found")).json())
            }
            "create_habit" -> {
                val f = (a.str("frequency") ?: "DAILY").uppercase(); if (f != "DAILY" && f != "WEEKLY") throw ToolException("frequency must be DAILY or WEEKLY")
                val h = HabitEntity(name = a.need("name"), description = a.str("description") ?: "", frequency = f)
                ok("habit_id" to habits.save(h), "name" to h.name)
            }
            "record_habit_completion" -> {
                val id = a.lng("habit_id")!!; if (habits.get(id) == null) throw ToolException("habit not found")
                val d = a.str("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: throw ToolException("date must be yyyy-MM-dd") } ?: Dates.today()
                if (d.isAfter(Dates.today())) throw ToolException("cannot record a future date")
                ok("recorded" to habits.record(id, d), "date" to d.toString())
            }
            "get_habit_statistics" -> {
                val list = a.lng("habit_id")?.let { listOf(habits.get(it) ?: throw ToolException("habit not found")) } ?: habits.all()
                ok("habits" to list.toJsonArray { h -> productivity.habitStats(h).let { st ->
                    JSONObject().put("id", h.id).put("name", h.name).put("frequency", h.frequency).put("streak", st.streak)
                        .put("longest_streak", st.longest).put("rate_percent", st.ratePercent).put("total_completions", st.total).put("done_this_period", st.doneThisPeriod) } })
            }
            "create_study_plan" -> createStudyPlan(a)
            "update_study_plan" -> updateStudyPlan(a)
            "get_study_schedule" -> {
                val to = now + (a.int("days_ahead") ?: 14).coerceIn(1, 120) * 86_400_000L
                val names = study.dao.subjects().associate { it.id to it.name }
                ok("sessions" to study.dao.sessions().filter { !it.done && it.scheduledAt <= to }.toJsonArray {
                    JSONObject().put("id", it.id).put("subject", names[it.subjectId] ?: "").put("at", Dates.iso(it.scheduledAt)).put("planned_minutes", it.plannedMinutes) })
            }
            "calculate_priorities" -> ok("ranking" to productivity.scored().take((a.int("limit") ?: 10).coerceIn(1, 30)).toJsonArray {
                JSONObject().put("task", it.task.json()).put("score", it.score).put("reasons", JSONArray(it.reasons)) },
                "formula" to "35% importance + 30% urgency + 20% deadline proximity + 15% goal alignment, plus rules")
            "analyze_productivity" -> ok("analysis" to productivity.analyze(a.int("days") ?: 7))
            "generate_daily_report" -> ok("report" to productivity.report(false))
            "generate_weekly_report" -> ok("report" to productivity.report(true))
            "search_memory" -> ok("memories" to memory.search(a.need("query")).toJsonArray { it.json() })
            "save_memory" -> ok("memory_id" to memory.save(a.need("content"), a.str("tag") ?: ""))
            "update_memory" -> { if (!memory.update(a.lng("id")!!, a.need("content"))) throw ToolException("memory not found"); ok() }
            "delete_memory" -> { val id = a.lng("id")!!; if (memory.get(id) == null) throw ToolException("memory not found"); memory.delete(id); ok("deleted" to id) }
            "schedule_reminder" -> {
                val at = date(a, "time", 9, 0) ?: throw ToolException("time is required")
                if (at < now - 60_000) throw ToolException("time is in the past")
                val id = reminders.create(a.need("title"), at, a.bool("repeat_daily") ?: false)
                ok("reminder_id" to id, "time" to Dates.iso(at), "note" to "Delivery time is approximate on Android")
            }
            "update_reminder" -> {
                val r = reminders.get(a.lng("id")!!) ?: throw ToolException("reminder not found")
                val n = r.copy(title = a.str("title") ?: r.title, triggerAt = date(a, "time", 9, 0) ?: r.triggerAt, repeatDaily = a.bool("repeat_daily") ?: r.repeatDaily, active = true)
                reminders.update(n); ok("reminder" to n.json())
            }
            "cancel_reminder" -> { val id = a.lng("id")!!; if (reminders.get(id) == null) throw ToolException("reminder not found"); reminders.cancel(id); ok("cancelled" to id) }
            "search_attached_files" -> {
                val words = a.need("query").lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
                val hits = JSONArray()
                for (att in attachmentDao.withText()) {
                    val text = att.extractedText ?: continue
                    val low = text.lowercase()
                    for (w in words) {
                        var from = 0; var found = 0
                        while (found < 2 && hits.length() < 10) {
                            val i = low.indexOf(w, from); if (i < 0) break
                            hits.put(JSONObject().put("attachment_id", att.id).put("file", att.name).put("snippet", text.substring((i - 150).coerceAtLeast(0), (i + 250).coerceAtMost(text.length))))
                            from = i + w.length + 250; found++
                        }
                    }
                }
                ok("matches" to hits)
            }
            "analyze_attachment" -> {
                val att = a.lng("attachment_id")?.let { attachmentDao.get(it) } ?: a.str("name")?.let { n -> attachmentDao.withText().lastOrNull { it.name.contains(n, true) } }
                    ?: throw ToolException("attachment not found (images and scanned PDFs are only visible in the message they were attached to)")
                ok("id" to att.id, "name" to att.name, "text" to (att.extractedText ?: throw ToolException("no extracted text for this file")).take(20_000))
            }
            "compare_attachments" -> {
                val ids = a.getJSONArray("attachment_ids"); if (ids.length() < 2 || ids.length() > 5) throw ToolException("provide 2 to 5 attachment ids")
                val out = JSONArray()
                for (i in 0 until ids.length()) {
                    val att = attachmentDao.get(ids.optLong(i)) ?: throw ToolException("attachment ${ids.opt(i)} not found")
                    out.put(JSONObject().put("id", att.id).put("name", att.name).put("text", (att.extractedText ?: "").take(12_000)))
                }
                ok("documents" to out)
            }
            "add_website_monitor" -> {
                val url = WebsiteChecker.validate(a.need("url")) ?: throw ToolException("URL must be a public https address")
                val iv = (a.int("interval_minutes") ?: 360).coerceAtLeast(WebsiteChecker.MIN_INTERVAL_MINUTES)
                val m = WebsiteMonitorEntity(url = url, intervalMinutes = iv)
                ok("monitor" to m.copy(id = monitorDao.insert(m)).json())
            }
            "check_website_changes" -> {
                val list = a.lng("monitor_id")?.let { listOf(monitorDao.get(it) ?: throw ToolException("monitor not found")) } ?: monitorDao.all().filter { it.active }
                val out = JSONArray()
                for (m in list.take(10)) { val r = checker.check(m); out.put(JSONObject().put("url", m.url).put("result", r.outcome.name).put("detail", r.detail ?: JSONObject.NULL)) }
                ok("results" to out)
            }
            else -> throw ToolException("unknown tool")
        }
    }

    private suspend fun createStudyPlan(a: JSONObject): JSONObject {
        val deadline = date(a, "deadline")
        val start = date(a, "start", 18, 0) ?: (Dates.startOfDay(Dates.today().plusDays(1)) + 18 * 3600_000L)
        val minutes = (a.int("minutes_per_session") ?: 45).coerceIn(10, 480)
        val subjectId = study.dao.insertSubject(StudySubjectEntity(name = a.need("subject"), deadline = deadline, priority = (a.int("priority") ?: 3).coerceIn(1, 5)))
        val chapters = a.optJSONArray("chapters")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf { s -> s.isNotEmpty() } } } ?: emptyList()
        val chapterIds = chapters.mapIndexed { i, t -> study.dao.insertChapter(StudyChapterEntity(subjectId = subjectId, title = t, orderIndex = i)) }
        val planId = study.dao.insertPlan(StudyPlanEntity(subjectId = subjectId, title = a.need("subject"), startDate = start, endDate = deadline, minutesPerSession = minutes))
        val spw = (a.int("sessions_per_week") ?: 3).coerceIn(1, 7)
        val count = if (chapterIds.isNotEmpty()) chapterIds.size.coerceAtMost(60) else {
            val weeks = deadline?.let { ((it - start) / (7 * 86_400_000L)).toInt().coerceAtLeast(1) } ?: 4
            (spw * weeks).coerceIn(1, 40)
        }
        val gapDays = if (deadline != null && deadline > start) ((deadline - start) / 86_400_000L / count).coerceAtLeast(1) else (7 / spw).coerceAtLeast(1).toLong()
        for (i in 0 until count) {
            study.dao.insertSession(StudySessionEntity(subjectId = subjectId, chapterId = chapterIds.getOrNull(i), planId = planId,
                plannedMinutes = minutes, scheduledAt = start + i * gapDays * 86_400_000L))
        }
        return ok("subject_id" to subjectId, "chapters" to chapters.size, "sessions_created" to count, "first_session" to Dates.iso(start))
    }

    private suspend fun updateStudyPlan(a: JSONObject): JSONObject {
        val sub = study.dao.getSubject(a.lng("subject_id")!!) ?: throw ToolException("subject not found")
        study.dao.updateSubject(sub.copy(name = a.str("name") ?: sub.name, deadline = if (a.has("deadline")) date(a, "deadline") else sub.deadline, priority = a.int("priority")?.coerceIn(1, 5) ?: sub.priority))
        a.lng("session_id")?.let { sid ->
            val se = study.dao.getSession(sid)?.takeIf { it.subjectId == sub.id } ?: throw ToolException("session not found for this subject")
            val done = a.bool("done") ?: se.done
            val mins = a.int("completed_minutes")?.coerceAtLeast(0) ?: if (done && se.completedMinutes == 0) se.plannedMinutes else se.completedMinutes
            study.dao.updateSession(se.copy(done = done, completedMinutes = mins, scheduledAt = if (a.has("scheduled_at")) date(a, "scheduled_at", 18, 0) ?: se.scheduledAt else se.scheduledAt))
        }
        return ok("subject_id" to sub.id)
    }
}
