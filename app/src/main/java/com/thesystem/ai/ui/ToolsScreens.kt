@file:OptIn(ExperimentalMaterial3Api::class)

package com.thesystem.ai.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.thesystem.ai.ai.WebsiteChecker
import com.thesystem.ai.data.db.*
import com.thesystem.ai.data.repo.MemoryRepository
import com.thesystem.ai.data.repo.ReminderRepository
import com.thesystem.ai.domain.BackupManager
import com.thesystem.ai.domain.Dates
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

// ───────────── Reminders ─────────────
@HiltViewModel
class RemindersViewModel @Inject constructor(private val repo: ReminderRepository) : ViewModel() {
    val items = repo.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun create(title: String, at: Long, repeat: Boolean) { viewModelScope.launch { repo.create(title, at, repeat) } }
    fun cancel(id: Long) { viewModelScope.launch { repo.cancel(id) } }
}

@Composable
fun RemindersScreen(onBack: () -> Unit, vm: RemindersViewModel = hiltViewModel()) {
    val list by vm.items.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    AppScaffold(stringResource(R.string.nav_reminders), onBack, fab = {
        FloatingActionButton(onClick = { adding = true }) { Icon(Icons.Default.Add, stringResource(R.string.add)) }
    }) { pad ->
        ScreenList(pad) {
            item { Text(stringResource(R.string.reminders_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (list.isEmpty()) item { EmptyHint(stringResource(R.string.reminders_empty)) }
            items(list, key = { it.id }) { r ->
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(r.title, style = MaterialTheme.typography.titleSmall)
                            Text(fmtDateTime(r.triggerAt) + (if (r.repeatDaily) " • " + stringResource(R.string.repeat_daily) else "") + (if (!r.active) " • " + stringResource(R.string.rem_fired) else ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { vm.cancel(r.id) }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                }
            }
        }
    }
    if (adding) {
        var title by remember { mutableStateOf("") }
        var date by remember { mutableStateOf<LocalDate?>(Dates.today()) }
        var h by remember { mutableIntStateOf(9) }; var m by remember { mutableIntStateOf(0) }
        var repeat by remember { mutableStateOf(false) }
        var timeDialog by remember { mutableStateOf(false) }
        FormDialog(stringResource(R.string.reminder_new), saveEnabled = title.isNotBlank() && date != null, onDismiss = { adding = false }, onSave = {
            vm.create(title.trim(), Dates.startOfDay(date!!) + h * 3600_000L + m * 60_000L, repeat); adding = false
        }) {
            Field(title, { title = it }, stringResource(R.string.f_title))
            DateField(stringResource(R.string.f_date), date) { date = it }
            OutlinedButton(onClick = { timeDialog = true }) { Text("%02d:%02d".format(h, m)) }
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(repeat, { repeat = it }); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.repeat_daily)) }
        }
        if (timeDialog) TimeDialog(h, m, { a, b -> h = a; m = b }) { timeDialog = false }
    }
}

// ───────────── Website monitors ─────────────
@HiltViewModel
class WebsitesViewModel @Inject constructor(private val dao: MonitorDao, private val checker: WebsiteChecker) : ViewModel() {
    val items = dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val checking = MutableStateFlow(false)
    val invalid = MutableStateFlow(false)
    fun save(m: WebsiteMonitorEntity, url: String, interval: Int) {
        val u = WebsiteChecker.validate(url)
        if (u == null) { invalid.value = true; return }
        invalid.value = false
        viewModelScope.launch {
            val iv = interval.coerceAtLeast(WebsiteChecker.MIN_INTERVAL_MINUTES)
            if (m.id == 0L) dao.insert(m.copy(url = u, intervalMinutes = iv))
            else dao.update(m.copy(url = u, intervalMinutes = iv, etag = if (u != m.url) null else m.etag, lastHash = if (u != m.url) null else m.lastHash))
        }
    }
    fun toggle(m: WebsiteMonitorEntity) { viewModelScope.launch { dao.update(m.copy(active = !m.active)) } }
    fun delete(id: Long) { viewModelScope.launch { dao.delete(id) } }
    fun checkNow(m: WebsiteMonitorEntity) { viewModelScope.launch { checking.value = true; try { checker.check(m) } finally { checking.value = false } } }
}

@Composable
fun WebsitesScreen(onBack: () -> Unit, vm: WebsitesViewModel = hiltViewModel()) {
    val list by vm.items.collectAsStateWithLifecycle()
    val checking by vm.checking.collectAsStateWithLifecycle()
    val invalid by vm.invalid.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<WebsiteMonitorEntity?>(null) }
    var deleting by remember { mutableStateOf<WebsiteMonitorEntity?>(null) }
    AppScaffold(stringResource(R.string.nav_websites), onBack, fab = {
        FloatingActionButton(onClick = { editing = WebsiteMonitorEntity() }) { Icon(Icons.Default.Add, stringResource(R.string.add)) }
    }) { pad ->
        ScreenList(pad) {
            item { Text(stringResource(R.string.web_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (checking) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (list.isEmpty()) item { EmptyHint(stringResource(R.string.web_empty)) }
            items(list, key = { it.id }) { m ->
                InfoCard {
                    Text(m.url, style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.web_status_fmt, m.lastStatus, fmtDateTime(m.lastCheckedAt).ifBlank { "—" }, m.intervalMinutes), style = MaterialTheme.typography.bodySmall)
                    m.lastChangedAt?.let { Text(stringResource(R.string.web_changed_fmt, fmtDateTime(it)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(m.active, { vm.toggle(m) }); Spacer(Modifier.width(8.dp))
                        TextButton(onClick = { vm.checkNow(m) }, enabled = !checking) { Text(stringResource(R.string.web_check_now)) }
                        TextButton(onClick = { editing = m }) { Text(stringResource(R.string.edit)) }
                        TextButton(onClick = { deleting = m }) { Text(stringResource(R.string.delete)) }
                    }
                }
            }
        }
    }
    editing?.let { m ->
        var url by remember(m) { mutableStateOf(m.url) }
        var iv by remember(m) { mutableIntStateOf(m.intervalMinutes) }
        FormDialog(stringResource(if (m.id == 0L) R.string.web_new else R.string.web_edit), saveEnabled = url.isNotBlank(), onDismiss = { editing = null }, onSave = {
            vm.save(m, url, iv); if (WebsiteChecker.validate(url) != null) editing = null
        }) {
            Field(url, { url = it }, stringResource(R.string.f_url))
            if (invalid) Text(stringResource(R.string.web_invalid), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            ChipChoice(listOf(60 to stringResource(R.string.every_1h), 360 to stringResource(R.string.every_6h), 1440 to stringResource(R.string.every_24h)), iv) { iv = it }
        }
    }
    deleting?.let { m -> ConfirmDialog(stringResource(R.string.confirm_delete, m.url), { vm.delete(m.id) }) { deleting = null } }
}

// ───────────── Memory ─────────────
@HiltViewModel
class MemoryViewModel @Inject constructor(private val repo: MemoryRepository, private val backup: BackupManager) : ViewModel() {
    val query = MutableStateFlow("")
    val all = repo.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val message = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    fun save(m: MemoryEntity, content: String, tag: String) { viewModelScope.launch { if (m.id == 0L) repo.save(content, tag) else repo.update(m.id, content, tag) } }
    fun delete(id: Long) { viewModelScope.launch { repo.delete(id) } }
    fun export(uri: android.net.Uri) { viewModelScope.launch { message.emit(if (backup.export(uri, true)) R.string.backup_ok else R.string.backup_fail) } }
    fun restore(uri: android.net.Uri) { viewModelScope.launch { message.emit(if (backup.restore(uri)) R.string.restore_ok else R.string.restore_fail) } }
}

@Composable
fun MemoryScreen(onBack: () -> Unit, vm: MemoryViewModel = hiltViewModel()) {
    val all by vm.all.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<MemoryEntity?>(null) }
    var deleting by remember { mutableStateOf<MemoryEntity?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(vm::export) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::restore) }
    LaunchedEffect(Unit) { vm.message.collect { android.widget.Toast.makeText(ctx, ctx.getString(it), android.widget.Toast.LENGTH_SHORT).show() } }
    val shown = if (q.isBlank()) all else all.filter { it.content.contains(q, true) || it.tag.contains(q, true) }
    AppScaffold(stringResource(R.string.nav_memory), onBack, actions = {
        IconButton(onClick = { exporter.launch("memory-backup.json") }) { Icon(Icons.Default.FileUpload, stringResource(R.string.export)) }
        IconButton(onClick = { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Icon(Icons.Default.FileDownload, stringResource(R.string.restore)) }
    }, fab = { FloatingActionButton(onClick = { editing = MemoryEntity() }) { Icon(Icons.Default.Add, stringResource(R.string.add)) } }) { pad ->
        ScreenList(pad) {
            item { OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.search)) }, leadingIcon = { Icon(Icons.Default.Search, null) }) }
            item { Text(stringResource(R.string.memory_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (shown.isEmpty()) item { EmptyHint(stringResource(R.string.memory_empty)) }
            items(shown, key = { it.id }) { m ->
                InfoCard {
                    Text(m.content)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (m.tag.isNotBlank()) AssistChip(onClick = {}, label = { Text(m.tag) })
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { editing = m }) { Icon(Icons.Default.Edit, stringResource(R.string.edit)) }
                        IconButton(onClick = { deleting = m }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                }
            }
        }
    }
    editing?.let { m ->
        var c by remember(m) { mutableStateOf(m.content) }
        var t by remember(m) { mutableStateOf(m.tag) }
        FormDialog(stringResource(if (m.id == 0L) R.string.memory_new else R.string.memory_edit), saveEnabled = c.isNotBlank(), onDismiss = { editing = null }, onSave = { vm.save(m, c, t); editing = null }) {
            Field(c, { c = it }, stringResource(R.string.f_content), singleLine = false)
            Field(t, { t = it }, stringResource(R.string.f_tag))
        }
    }
    deleting?.let { m -> ConfirmDialog(stringResource(R.string.confirm_delete, m.content.take(40)), { vm.delete(m.id) }) { deleting = null } }
}
