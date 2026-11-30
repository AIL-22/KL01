package com.thesystem.ai.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thesystem.ai.R
import com.thesystem.ai.data.db.*
import com.thesystem.ai.data.repo.*
import com.thesystem.ai.domain.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

data class HabitToday(val habit: HabitEntity, val done: Boolean, val streak: Int)
data class StudyProgress(val subject: StudySubjectEntity, val chapters: Int, val chaptersDone: Int, val minutesPlanned: Int, val minutesDone: Int)
data class Suggestion(@StringRes val res: Int, val arg: String)
data class HomeState(
    val top: List<ScoredTask> = emptyList(), val today: List<TaskEntity> = emptyList(), val overdue: List<TaskEntity> = emptyList(),
    val upcoming: List<TaskEntity> = emptyList(), val habits: List<HabitToday> = emptyList(), val goals: List<GoalEntity> = emptyList(),
    val study: List<StudyProgress> = emptyList(), val suggestions: List<Suggestion> = emptyList()
)
private class Extra(val records: List<HabitRecordEntity>, val subjects: List<StudySubjectEntity>, val chapters: List<StudyChapterEntity>, val sessions: List<StudySessionEntity>)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val tasks: TaskRepository, goals: GoalRepository, private val habits: HabitRepository, study: StudyRepository
) : ViewModel() {
    val state: StateFlow<HomeState> = combine(
        combine(tasks.observeAll(), goals.observeAll(), habits.observeAll()) { t, g, h -> Triple(t, g, h) },
        combine(habits.observeRecords(), study.observeSubjects(), study.observeChapters(), study.observeSessions()) { r, s, c, se -> Extra(r, s, c, se) }
    ) { a, b -> compute(a.first, a.second, a.third, b) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeState())

    private fun compute(all: List<TaskEntity>, goals: List<GoalEntity>, habits: List<HabitEntity>, x: Extra): HomeState {
        val now = System.currentTimeMillis()
        val open = all.filter { it.status == "TODO" }
        val startToday = Dates.startOfDay(); val endToday = Dates.endOfDay()
        val goalMap = goals.associateBy { it.id }; val byId = open.associateBy { it.id }
        val blocking = open.mapNotNull { it.dependsOnTaskId }.groupingBy { it }.eachCount()
        val top = open.map { PriorityCalculator.score(it, now, goalMap, byId, blocking[it.id] ?: 0, isArabic()) }.sortedByDescending { it.score }.take(5)
        val overdue = open.filter { it.dueAt != null && it.dueAt < now }
        val today = open.filter { it.dueAt != null && it.dueAt in startToday..endToday }
        val upcoming = open.filter { it.dueAt != null && it.dueAt > endToday && it.dueAt <= endToday + 7 * 86_400_000L }
        val byHabit = x.records.groupBy { it.habitId }
        val ht = habits.map { h ->
            val dates = byHabit[h.id].orEmpty().mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }.toSet()
            val st = HabitMath.stats(h, dates)
            HabitToday(h, st.doneThisPeriod, st.streak)
        }
        val sp = x.subjects.map { s ->
            val ch = x.chapters.filter { it.subjectId == s.id }
            val se = x.sessions.filter { it.subjectId == s.id }
            StudyProgress(s, ch.size, ch.count { it.done }, se.sumOf { it.plannedMinutes }, se.sumOf { it.completedMinutes })
        }
        val sug = mutableListOf<Suggestion>()
        if (overdue.isNotEmpty()) sug += Suggestion(R.string.sug_overdue, "${overdue.size}|${(top.firstOrNull { t -> overdue.any { it.id == t.task.id } }?.task ?: overdue.first()).title}")
        if (today.isEmpty() && open.isNotEmpty()) top.firstOrNull()?.let { sug += Suggestion(R.string.sug_nothing_today, it.task.title) }
        if (open.isEmpty()) sug += Suggestion(R.string.sug_plan_day, "")
        ht.firstOrNull { !it.done }?.let { sug += Suggestion(R.string.sug_habit, it.habit.name) }
        goals.firstOrNull { g -> g.status == "ACTIVE" && g.targetDate != null && g.targetDate > g.createdAt && (now - g.createdAt) * 100 / (g.targetDate - g.createdAt) - g.progress > 25 }
            ?.let { sug += Suggestion(R.string.sug_goal_behind, it.title) }
        x.sessions.count { !it.done && it.scheduledAt in startToday..endToday }.takeIf { it > 0 }?.let { sug += Suggestion(R.string.sug_study_today, it.toString()) }
        return HomeState(top, today, overdue, upcoming, ht, goals.filter { it.status == "ACTIVE" }.take(4), sp.take(4), sug.take(4))
    }

    fun complete(id: Long) { viewModelScope.launch { tasks.setDone(id, true) } }
    fun toggleHabit(id: Long) { viewModelScope.launch { habits.toggle(id) } }
}

@Composable
fun HomeScreen(onOpen: (String) -> Unit, vm: HomeViewModel = hiltViewModel()) {
    val s = vm.state.collectAsStateWithLifecycle().value
    AppScaffold(stringResource(R.string.app_name)) { pad ->
        ScreenList(pad) {
            if (s.suggestions.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.home_suggestions)) }
                items(s.suggestions.size) { i ->
                    val g = s.suggestions[i]
                    val args = g.arg.split("|")
                    InfoCard { Text(stringResource(g.res, *args.toTypedArray())) }
                }
            }
            item { SectionTitle(stringResource(R.string.home_priorities)) }
            if (s.top.isEmpty()) item { EmptyHint(stringResource(R.string.home_no_tasks)) }
            items(s.top.size) { i ->
                val t = s.top[i]
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { vm.complete(t.task.id) }) { Icon(Icons.Default.RadioButtonUnchecked, stringResource(R.string.complete)) }
                        Column(Modifier.weight(1f)) {
                            Text(t.task.title, style = MaterialTheme.typography.titleSmall)
                            if (t.reasons.isNotEmpty()) Text(t.reasons.joinToString(" • "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        AssistChip(onClick = {}, label = { Text("${t.score}") })
                    }
                }
            }
            item { SectionTitle(stringResource(R.string.home_today)) }
            if (s.today.isEmpty()) item { EmptyHint(stringResource(R.string.home_none_today)) }
            items(s.today.size) { i -> TaskLine(s.today[i]) { vm.complete(s.today[i].id) } }
            if (s.overdue.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.home_overdue)) }
                items(s.overdue.size) { i -> TaskLine(s.overdue[i], overdue = true) { vm.complete(s.overdue[i].id) } }
            }
            if (s.upcoming.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.home_upcoming)) }
                items(s.upcoming.size) { i -> TaskLine(s.upcoming[i]) { vm.complete(s.upcoming[i].id) } }
            }
            item { SectionTitle(stringResource(R.string.home_habits)) }
            if (s.habits.isEmpty()) item { EmptyHint(stringResource(R.string.habits_empty)) }
            items(s.habits.size) { i ->
                val h = s.habits[i]
                InfoCard(Modifier.clickable { vm.toggleHabit(h.habit.id) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (h.done) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null, tint = if (h.done) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.width(10.dp))
                        Text(h.habit.name, Modifier.weight(1f))
                        Text(stringResource(R.string.streak_fmt, h.streak), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { SectionTitle(stringResource(R.string.home_goals)) }
            if (s.goals.isEmpty()) item { EmptyHint(stringResource(R.string.goals_empty)) }
            items(s.goals.size) { i -> InfoCard { ProgressRow(s.goals[i].title, s.goals[i].progress) } }
            item { SectionTitle(stringResource(R.string.home_study)) }
            if (s.study.isEmpty()) item { EmptyHint(stringResource(R.string.study_empty)) }
            items(s.study.size) { i ->
                val p = s.study[i]
                val pct = if (p.minutesPlanned > 0) p.minutesDone * 100 / p.minutesPlanned else if (p.chapters > 0) p.chaptersDone * 100 / p.chapters else 0
                InfoCard { ProgressRow(p.subject.name, pct) }
            }
        }
    }
}

@Composable
fun TaskLine(t: TaskEntity, overdue: Boolean = false, onDone: () -> Unit) {
    InfoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDone) { Icon(Icons.Default.RadioButtonUnchecked, stringResource(R.string.complete)) }
            Column(Modifier.weight(1f)) {
                Text(t.title, style = MaterialTheme.typography.titleSmall)
                if (t.dueAt != null) Text(fmtDateTime(t.dueAt), style = MaterialTheme.typography.bodySmall,
                    color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
