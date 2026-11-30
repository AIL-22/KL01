@file:OptIn(ExperimentalMaterial3Api::class)

package com.thesystem.ai.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import com.thesystem.ai.data.repo.StudyRepository
import com.thesystem.ai.domain.Dates
import com.thesystem.ai.domain.Productivity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

// ───────────── Study planner ─────────────
@HiltViewModel
class StudyViewModel @Inject constructor(private val repo: StudyRepository) : ViewModel() {
    private val dao = repo.dao
    val subjects = repo.observeSubjects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val chapters = repo.observeChapters().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val sessions = repo.observeSessions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun saveSubject(s: StudySubjectEntity) { viewModelScope.launch { if (s.id == 0L) dao.insertSubject(s) else dao.updateSubject(s) } }
    fun deleteSubject(id: Long) { viewModelScope.launch { dao.deleteSubject(id) } }
    fun addChapter(subjectId: Long, title: String) { viewModelScope.launch { dao.insertChapter(StudyChapterEntity(subjectId = subjectId, title = title, orderIndex = dao.chapters().count { it.subjectId == subjectId })) } }
    fun toggleChapter(c: StudyChapterEntity) { viewModelScope.launch { dao.updateChapter(c.copy(done = !c.done)) } }
    fun deleteChapter(id: Long) { viewModelScope.launch { dao.deleteChapter(id) } }
    fun addSession(subjectId: Long, chapterId: Long?, minutes: Int, at: Long) { viewModelScope.launch { dao.insertSession(StudySessionEntity(subjectId = subjectId, chapterId = chapterId, plannedMinutes = minutes, scheduledAt = at)) } }
    fun toggleSession(s: StudySessionEntity) { viewModelScope.launch { dao.updateSession(if (s.done) s.copy(done = false, completedMinutes = 0) else s.copy(done = true, completedMinutes = s.plannedMinutes)) } }
    fun deleteSession(id: Long) { viewModelScope.launch { dao.deleteSession(id) } }
}

@Composable
fun StudyScreen(onBack: () -> Unit, vm: StudyViewModel = hiltViewModel()) {
    val subjects by vm.subjects.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<StudySubjectEntity?>(null) }
    var deleting by remember { mutableStateOf<StudySubjectEntity?>(null) }
    var addChapterFor by remember { mutableStateOf<Long?>(null) }
    var addSessionFor by remember { mutableStateOf<StudySubjectEntity?>(null) }
    var expanded by remember { mutableStateOf<Long?>(null) }
    AppScaffold(stringResource(R.string.nav_study), onBack, fab = {
        FloatingActionButton(onClick = { editing = StudySubjectEntity() }) { Icon(Icons.Default.Add, stringResource(R.string.add)) }
    }) { pad ->
        ScreenList(pad) {
            if (subjects.isEmpty()) item { EmptyHint(stringResource(R.string.study_empty)) }
            items(subjects, key = { it.id }) { s ->
                val ch = chapters.filter { it.subjectId == s.id }
                val se = sessions.filter { it.subjectId == s.id }
                val planned = se.sumOf { it.plannedMinutes }; val done = se.sumOf { it.completedMinutes }
                val pct = if (planned > 0) done * 100 / planned else if (ch.isNotEmpty()) ch.count { it.done } * 100 / ch.size else 0
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { expanded = if (expanded == s.id) null else s.id }) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, style = MaterialTheme.typography.titleMedium)
                            s.deadline?.let { Text(stringResource(R.string.study_deadline_fmt, fmtDate(it)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        IconButton(onClick = { editing = s }) { Icon(Icons.Default.Edit, stringResource(R.string.edit)) }
                        IconButton(onClick = { deleting = s }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                    ProgressRow(stringResource(R.string.study_progress), pct)
                    Text(stringResource(R.string.study_minutes_fmt, done, planned), style = MaterialTheme.typography.bodySmall)
                    if (expanded == s.id) {
                        Text(stringResource(R.string.study_chapters), style = MaterialTheme.typography.labelLarge)
                        ch.forEach { c ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(c.done, { vm.toggleChapter(c) }); Text(c.title, Modifier.weight(1f))
                                IconButton(onClick = { vm.deleteChapter(c.id) }) { Icon(Icons.Default.Close, stringResource(R.string.delete)) }
                            }
                        }
                        TextButton(onClick = { addChapterFor = s.id }) { Text(stringResource(R.string.study_add_chapter)) }
                        Text(stringResource(R.string.study_sessions), style = MaterialTheme.typography.labelLarge)
                        se.forEach { x ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(x.done, { vm.toggleSession(x) })
                                Text("${fmtDateTime(x.scheduledAt)} • " + stringResource(R.string.minutes_fmt, x.plannedMinutes), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                IconButton(onClick = { vm.deleteSession(x.id) }) { Icon(Icons.Default.Close, stringResource(R.string.delete)) }
                            }
                        }
                        TextButton(onClick = { addSessionFor = s }) { Text(stringResource(R.string.study_add_session)) }
                    }
                }
            }
        }
    }
    editing?.let { s ->
        var name by remember(s) { mutableStateOf(s.name) }
        var date by remember(s) { mutableStateOf(s.deadline?.let { Dates.day(it) }) }
        var prio by remember(s) { mutableIntStateOf(s.priority) }
        FormDialog(stringResource(if (s.id == 0L) R.string.study_new else R.string.study_edit), saveEnabled = name.isNotBlank(), onDismiss = { editing = null }, onSave = {
            vm.saveSubject(s.copy(name = name.trim(), deadline = date?.let { Dates.endOfDay(it) }, priority = prio)); editing = null
        }) {
            Field(name, { name = it }, stringResource(R.string.f_name))
            DateField(stringResource(R.string.f_deadline), date) { date = it }
            ChipChoice((1..5).map { it to "$it" }, prio) { prio = it }
        }
    }
    addChapterFor?.let { sid ->
        var t by remember { mutableStateOf("") }
        FormDialog(stringResource(R.string.study_add_chapter), saveEnabled = t.isNotBlank(), onDismiss = { addChapterFor = null }, onSave = { vm.addChapter(sid, t.trim()); addChapterFor = null }) {
            Field(t, { t = it }, stringResource(R.string.f_title))
        }
    }
    addSessionFor?.let { s ->
        var min by remember { mutableStateOf("45") }
        var date by remember { mutableStateOf<java.time.LocalDate?>(Dates.today()) }
        FormDialog(stringResource(R.string.study_add_session), saveEnabled = date != null && (min.toIntOrNull() ?: 0) > 0, onDismiss = { addSessionFor = null }, onSave = {
            vm.addSession(s.id, null, min.toInt(), Dates.startOfDay(date!!) + 18 * 3600_000L); addSessionFor = null
        }) {
            Field(min, { min = it }, stringResource(R.string.f_planned_minutes), numeric = true)
            DateField(stringResource(R.string.f_date), date) { date = it }
        }
    }
    deleting?.let { s -> ConfirmDialog(stringResource(R.string.confirm_delete, s.name), { vm.deleteSubject(s.id) }) { deleting = null } }
}

// ───────────── Reports ─────────────
@HiltViewModel
class ReportsViewModel @Inject constructor(private val productivity: Productivity, private val dao: ReportDao) : ViewModel() {
    val reports = dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun generate(weekly: Boolean) { viewModelScope.launch { productivity.report(weekly) } }
    fun delete(id: Long) { viewModelScope.launch { dao.delete(id) } }
}

@Composable
fun ReportsScreen(onBack: () -> Unit, vm: ReportsViewModel = hiltViewModel()) {
    val reports by vm.reports.collectAsStateWithLifecycle()
    AppScaffold(stringResource(R.string.nav_reports), onBack) { pad ->
        ScreenList(pad) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.generate(false) }) { Text(stringResource(R.string.rep_gen_daily)) }
                    Button(onClick = { vm.generate(true) }) { Text(stringResource(R.string.rep_gen_weekly)) }
                }
            }
            if (reports.isEmpty()) item { EmptyHint(stringResource(R.string.rep_empty)) }
            items(reports, key = { it.id }) { r ->
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(if (r.type == "WEEKLY") R.string.rep_weekly else R.string.rep_daily) + " • " + fmtDateTime(r.createdAt), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        IconButton(onClick = { vm.delete(r.id) }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                    androidx.compose.foundation.text.selection.SelectionContainer { Text(r.content) }
                }
            }
        }
    }
}
