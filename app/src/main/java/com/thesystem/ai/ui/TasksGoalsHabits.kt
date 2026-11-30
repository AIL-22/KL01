package com.thesystem.ai.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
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
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

// ───────────── Tasks ─────────────
@HiltViewModel
class TasksViewModel @Inject constructor(private val repo: TaskRepository, goals: GoalRepository) : ViewModel() {
    val tasks = repo.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val goals = goals.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun save(t: TaskEntity) { viewModelScope.launch { repo.save(t) } }
    fun delete(id: Long) { viewModelScope.launch { repo.delete(id) } }
    fun toggle(t: TaskEntity) { viewModelScope.launch { repo.setDone(t.id, t.status != "DONE") } }
}

@Composable
fun TasksScreen(vm: TasksViewModel = hiltViewModel()) {
    val all by vm.tasks.collectAsStateWithLifecycle()
    val goals by vm.goals.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf("OPEN") }
    var category by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<TaskEntity?>(null) }
    var deleting by remember { mutableStateOf<TaskEntity?>(null) }
    val now = System.currentTimeMillis()
    val cats = all.map { it.category }.filter { it.isNotBlank() }.distinct()
    val list = all.filter { t ->
        when (filter) {
            "OPEN" -> t.status == "TODO"
            "TODAY" -> t.status == "TODO" && t.dueAt != null && t.dueAt in Dates.startOfDay()..Dates.endOfDay()
            "OVERDUE" -> t.status == "TODO" && t.dueAt != null && t.dueAt < now
            "DONE" -> t.status == "DONE"
            else -> true
        } && (category == null || t.category == category)
    }
    AppScaffold(stringResource(R.string.nav_tasks), fab = {
        FloatingActionButton(onClick = { editing = TaskEntity() }) { Icon(Icons.Default.Add, stringResource(R.string.add)) }
    }) { pad ->
        Column(Modifier.padding(pad)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("OPEN" to R.string.f_open, "TODAY" to R.string.f_today, "OVERDUE" to R.string.f_overdue, "DONE" to R.string.f_done, "ALL" to R.string.f_all).forEach { (k, r) ->
                    FilterChip(selected = filter == k, onClick = { filter = k }, label = { Text(stringResource(r)) })
                }
            }
            if (cats.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                cats.forEach { c -> FilterChip(selected = category == c, onClick = { category = if (category == c) null else c }, label = { Text(c) }) }
            }
            androidx.compose.foundation.lazy.LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (list.isEmpty()) item { EmptyHint(stringResource(R.string.tasks_empty)) }
                items(list, key = { it.id }) { t ->
                    InfoCard(Modifier.clickable { editing = t }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = t.status == "DONE", onCheckedChange = { vm.toggle(t) })
                            Column(Modifier.weight(1f)) {
                                Text(t.title, style = MaterialTheme.typography.titleSmall, textDecoration = if (t.status == "DONE") TextDecoration.LineThrough else null)
                                val meta = listOfNotNull(t.dueAt?.let { fmtDateTime(it) }, t.category.takeIf { it.isNotBlank() },
                                    stringResource(R.string.priority_fmt, t.priority), t.estimatedMinutes.takeIf { it > 0 }?.let { stringResource(R.string.minutes_fmt, it) })
                                Text(meta.joinToString(" • "), style = MaterialTheme.typography.bodySmall,
                                    color = if (t.status == "TODO" && t.dueAt != null && t.dueAt < now) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { deleting = t }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                        }
                    }
                }
            }
        }
    }
    editing?.let { t ->
        var title by remember(t) { mutableStateOf(t.title) }
        var desc by remember(t) { mutableStateOf(t.description) }
        var due by remember(t) { mutableStateOf(t.dueAt?.let { Dates.day(it) }) }
        var prio by remember(t) { mutableIntStateOf(t.priority) }
        var cat by remember(t) { mutableStateOf(t.category) }
        var est by remember(t) { mutableStateOf(if (t.estimatedMinutes > 0) t.estimatedMinutes.toString() else "") }
        var goalId by remember(t) { mutableStateOf(t.goalId) }
        FormDialog(stringResource(if (t.id == 0L) R.string.task_new else R.string.task_edit), saveEnabled = title.isNotBlank(), onDismiss = { editing = null }, onSave = {
            val keepDue = t.dueAt != null && due == Dates.day(t.dueAt)
            vm.save(t.copy(title = title.trim(), description = desc.trim(), priority = prio, category = cat.trim(),
                estimatedMinutes = est.toIntOrNull() ?: 0, goalId = goalId,
                dueAt = if (keepDue) t.dueAt else due?.let { Dates.endOfDay(it) }))
            editing = null
        }) {
            Field(title, { title = it }, stringResource(R.string.f_title))
            Field(desc, { desc = it }, stringResource(R.string.f_description), singleLine = false)
            DateField(stringResource(R.string.f_due), due) { due = it }
            Text(stringResource(R.string.f_priority), style = MaterialTheme.typography.labelMedium)
            ChipChoice((1..5).map { it to "$it" }, prio) { prio = it }
            Field(cat, { cat = it }, stringResource(R.string.f_category))
            Field(est, { est = it }, stringResource(R.string.f_estimate), numeric = true)
            if (goals.isNotEmpty()) {
                var open by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { open = true }) { Text(goals.firstOrNull { it.id == goalId }?.title ?: stringResource(R.string.f_goal_none)) }
                    DropdownMenu(open, { open = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.f_goal_none)) }, onClick = { goalId = null; open = false })
                        goals.forEach { g -> DropdownMenuItem(text = { Text(g.title) }, onClick = { goalId = g.id; open = false }) }
                    }
                }
            }
        }
    }
    deleting?.let { t -> ConfirmDialog(stringResource(R.string.confirm_delete, t.title), { vm.delete(t.id) }) { deleting = null } }
}

// ───────────── Goals ─────────────
@HiltViewModel
class GoalsViewModel @Inject constructor(private val repo: GoalRepository, tasks: TaskRepository) : ViewModel() {
    val goals = repo.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val tasks = tasks.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun save(g: GoalEntity) { viewModelScope.launch { repo.save(g) } }
    fun delete(id: Long) { viewModelScope.launch { repo.delete(id) } }
    fun progress(id: Long, p: Int) { viewModelScope.launch { repo.setProgress(id, p) } }
}

@Composable
fun GoalsScreen(onBack: () -> Unit, vm: GoalsViewModel = hiltViewModel()) {
    val goals by vm.goals.collectAsStateWithLifecycle()
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<GoalEntity?>(null) }
    var deleting by remember { mutableStateOf<GoalEntity?>(null) }
    val now = System.currentTimeMillis()
    AppScaffold(stringResource(R.string.nav_goals), onBack, fab = {
        FloatingActionButton(onClick = { editing = GoalEntity() }) { Icon(Icons.Default.Add, stringResource(R.string.add)) }
    }) { pad ->
        ScreenList(pad) {
            if (goals.isEmpty()) item { EmptyHint(stringResource(R.string.goals_empty)) }
            items(goals, key = { it.id }) { g ->
                val related = tasks.filter { it.goalId == g.id }
                var slider by remember(g.id, g.progress) { mutableFloatStateOf(g.progress.toFloat()) }
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(g.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = { editing = g }) { Icon(Icons.Default.Edit, stringResource(R.string.edit)) }
                        IconButton(onClick = { deleting = g }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                    if (g.description.isNotBlank()) Text(g.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ProgressRow(stringResource(R.string.goal_progress), slider.toInt())
                    Slider(value = slider, onValueChange = { slider = it }, onValueChangeFinished = { vm.progress(g.id, slider.toInt()) }, valueRange = 0f..100f)
                    g.targetDate?.let { td ->
                        val days = (td - now) / 86_400_000L
                        val elapsed = if (td > g.createdAt) ((now - g.createdAt) * 100 / (td - g.createdAt)).toInt() else 100
                        Text(stringResource(R.string.goal_target_fmt, fmtDate(td), days.toInt()), style = MaterialTheme.typography.bodySmall)
                        if (g.status == "ACTIVE") Text(stringResource(if (g.progress + 10 >= elapsed) R.string.goal_on_track else R.string.goal_behind),
                            color = if (g.progress + 10 >= elapsed) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary)
                    }
                    if (related.isNotEmpty()) Text(stringResource(R.string.goal_tasks_fmt, related.count { it.status == "DONE" }, related.size), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    editing?.let { g ->
        var title by remember(g) { mutableStateOf(g.title) }
        var desc by remember(g) { mutableStateOf(g.description) }
        var date by remember(g) { mutableStateOf(g.targetDate?.let { Dates.day(it) }) }
        FormDialog(stringResource(if (g.id == 0L) R.string.goal_new else R.string.goal_edit), saveEnabled = title.isNotBlank(), onDismiss = { editing = null }, onSave = {
            vm.save(g.copy(title = title.trim(), description = desc.trim(), targetDate = date?.let { Dates.endOfDay(it) })); editing = null
        }) {
            Field(title, { title = it }, stringResource(R.string.f_title))
            Field(desc, { desc = it }, stringResource(R.string.f_description), singleLine = false)
            DateField(stringResource(R.string.f_target_date), date) { date = it }
        }
    }
    deleting?.let { g -> ConfirmDialog(stringResource(R.string.confirm_delete, g.title), { vm.delete(g.id) }) { deleting = null } }
}

// ───────────── Habits ─────────────
data class HabitRow(val habit: HabitEntity, val stats: HabitStats, val last7: List<Boolean>)

@HiltViewModel
class HabitsViewModel @Inject constructor(private val repo: HabitRepository) : ViewModel() {
    val rows: StateFlow<List<HabitRow>> = combine(repo.observeAll(), repo.observeRecords()) { habits, recs ->
        val by = recs.groupBy { it.habitId }
        val today = Dates.today()
        habits.map { h ->
            val dates = by[h.id].orEmpty().mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }.toSet()
            HabitRow(h, HabitMath.stats(h, dates), (6 downTo 0).map { today.minusDays(it.toLong()) in dates })
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun save(h: HabitEntity) { viewModelScope.launch { repo.save(h) } }
    fun delete(id: Long) { viewModelScope.launch { repo.delete(id) } }
    fun toggle(id: Long) { viewModelScope.launch { repo.toggle(id) } }
}

@Composable
fun HabitsScreen(vm: HabitsViewModel = hiltViewModel()) {
    val rows by vm.rows.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<HabitEntity?>(null) }
    var deleting by remember { mutableStateOf<HabitEntity?>(null) }
    AppScaffold(stringResource(R.string.nav_habits), fab = {
        FloatingActionButton(onClick = { editing = HabitEntity() }) { Icon(Icons.Default.Add, stringResource(R.string.add)) }
    }) { pad ->
        ScreenList(pad) {
            if (rows.isEmpty()) item { EmptyHint(stringResource(R.string.habits_empty)) }
            items(rows, key = { it.habit.id }) { r ->
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(r.habit.name, style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(if (r.habit.frequency == "WEEKLY") R.string.freq_weekly else R.string.freq_daily), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        FilledTonalButton(onClick = { vm.toggle(r.habit.id) }) {
                            Icon(if (r.stats.doneThisPeriod) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp)); Text(stringResource(if (r.stats.doneThisPeriod) R.string.habit_done else R.string.habit_mark))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        r.last7.forEach { done ->
                            Surface(shape = MaterialTheme.shapes.small, color = if (done) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.size(18.dp)) {}
                        }
                    }
                    Text(stringResource(R.string.habit_stats_fmt, r.stats.streak, r.stats.longest, r.stats.ratePercent, r.stats.total), style = MaterialTheme.typography.bodySmall)
                    Row { TextButton(onClick = { editing = r.habit }) { Text(stringResource(R.string.edit)) }; TextButton(onClick = { deleting = r.habit }) { Text(stringResource(R.string.delete)) } }
                }
            }
        }
    }
    editing?.let { h ->
        var name by remember(h) { mutableStateOf(h.name) }
        var desc by remember(h) { mutableStateOf(h.description) }
        var freq by remember(h) { mutableStateOf(h.frequency) }
        FormDialog(stringResource(if (h.id == 0L) R.string.habit_new else R.string.habit_edit), saveEnabled = name.isNotBlank(), onDismiss = { editing = null }, onSave = {
            vm.save(h.copy(name = name.trim(), description = desc.trim(), frequency = freq)); editing = null
        }) {
            Field(name, { name = it }, stringResource(R.string.f_name))
            Field(desc, { desc = it }, stringResource(R.string.f_description), singleLine = false)
            ChipChoice(listOf("DAILY" to stringResource(R.string.freq_daily), "WEEKLY" to stringResource(R.string.freq_weekly)), freq) { freq = it }
        }
    }
    deleting?.let { h -> ConfirmDialog(stringResource(R.string.confirm_delete, h.name), { vm.delete(h.id) }) { deleting = null } }
}
