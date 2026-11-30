@file:OptIn(ExperimentalMaterial3Api::class)

package com.thesystem.ai.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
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
import androidx.core.os.LocaleListCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thesystem.ai.R
import com.thesystem.ai.ai.GeminiClient
import com.thesystem.ai.ai.GeminiException
import com.thesystem.ai.data.db.ApiKeyDao
import com.thesystem.ai.data.db.ApiKeyEntity
import com.thesystem.ai.domain.BackupManager
import com.thesystem.ai.security.AppSettings
import com.thesystem.ai.security.KeyVault
import com.thesystem.ai.security.Pref
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: AppSettings, private val keyDao: ApiKeyDao, private val vault: KeyVault,
    private val gemini: GeminiClient, private val backup: BackupManager
) : ViewModel() {
    val values = settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, com.thesystem.ai.security.SettingsValues())
    val models = MutableStateFlow<List<String>>(emptyList())
    val modelsError = MutableStateFlow<Int?>(null)
    val message = MutableSharedFlow<Int>(extraBufferCapacity = 1)

    fun <T> set(k: androidx.datastore.preferences.core.Preferences.Key<T>, v: T) { viewModelScope.launch { settings.set(k, v) } }
    fun setLanguage(l: String) {
        viewModelScope.launch { settings.set(Pref.LANG, l); AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(l)) }
    }
    fun loadModels() {
        viewModelScope.launch {
            modelsError.value = null
            val secret = keyDao.enabledOrdered().firstNotNullOfOrNull { vault.get(it.id) }
            if (secret == null) { modelsError.value = R.string.err_no_key; return@launch }
            try { models.value = gemini.listModels(secret) }
            catch (e: GeminiException) { modelsError.value = e.kind.res() }
        }
    }
    fun exportAll(uri: android.net.Uri) { viewModelScope.launch { message.emit(if (backup.export(uri, false)) R.string.backup_ok else R.string.backup_fail) } }
    fun restoreAll(uri: android.net.Uri) { viewModelScope.launch { message.emit(if (backup.restore(uri)) R.string.restore_ok else R.string.restore_fail) } }
}

@Composable
private fun HourStepper(label: String, hour: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        IconButton(onClick = { onChange((hour + 23) % 24) }) { Icon(Icons.Default.Remove, null) }
        Text("%02d:00".format(hour))
        IconButton(onClick = { onChange((hour + 1) % 24) }) { Icon(Icons.Default.Add, null) }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(checked, onChange) }
}

@Composable
fun SettingsScreen(onBack: () -> Unit, onOpen: (String) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.values.collectAsStateWithLifecycle()
    val models by vm.models.collectAsStateWithLifecycle()
    val modelsErr by vm.modelsError.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(vm::exportAll) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::restoreAll) }
    var modelMenu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.message.collect { android.widget.Toast.makeText(ctx, ctx.getString(it), android.widget.Toast.LENGTH_SHORT).show() } }

    AppScaffold(stringResource(R.string.nav_settings), onBack) { pad ->
        ScreenList(pad) {
            item { SectionTitle(stringResource(R.string.set_ai)) }
            item {
                InfoCard {
                    OutlinedButton(onClick = { onOpen("keys") }) { Icon(Icons.Default.Key, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.set_keys)) }
                    Text(stringResource(R.string.set_model) + ": " + s.model.ifBlank { stringResource(R.string.set_model_auto) }, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.loadModels(); modelMenu = true }) { Text(stringResource(R.string.set_choose_model)) }
                        if (s.model.isNotBlank()) TextButton(onClick = { vm.set(Pref.MODEL, "") }) { Text(stringResource(R.string.set_model_auto)) }
                    }
                    modelsErr?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Text(stringResource(R.string.set_api_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item { SectionTitle(stringResource(R.string.set_language)) }
            item { InfoCard { ChipChoice(listOf("ar" to "العربية", "en" to "English"), s.language) { vm.setLanguage(it) } } }
            item { SectionTitle(stringResource(R.string.set_theme)) }
            item { InfoCard { ChipChoice(listOf("dark" to stringResource(R.string.theme_dark), "light" to stringResource(R.string.theme_light), "system" to stringResource(R.string.theme_system)), s.theme) { vm.set(Pref.THEME, it) } } }
            item { SectionTitle(stringResource(R.string.set_notifications)) }
            item {
                InfoCard {
                    SwitchRow(stringResource(R.string.set_notif_enable), s.notifications) { vm.set(Pref.NOTIF, it) }
                    if (Build.VERSION.SDK_INT >= 33) OutlinedButton(onClick = { notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text(stringResource(R.string.set_notif_permission)) }
                    SwitchRow(stringResource(R.string.set_proactive), s.proactive) { vm.set(Pref.PROACTIVE, it) }
                    HourStepper(stringResource(R.string.set_daily_hour), s.dailyHour) { vm.set(Pref.DAILY_HOUR, it) }
                    HourStepper(stringResource(R.string.set_quiet_start), s.quietStart) { vm.set(Pref.QUIET_START, it) }
                    HourStepper(stringResource(R.string.set_quiet_end), s.quietEnd) { vm.set(Pref.QUIET_END, it) }
                    Text(stringResource(R.string.set_bg_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item { SectionTitle(stringResource(R.string.set_privacy)) }
            item {
                InfoCard {
                    SwitchRow(stringResource(R.string.set_memory_use), s.memoryEnabled) { vm.set(Pref.MEMORY_ON, it) }
                    SwitchRow(stringResource(R.string.set_consent), s.aiConsent) { vm.set(Pref.CONSENT, it) }
                    Text(stringResource(R.string.privacy_text), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.keys_security_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    OutlinedButton(onClick = { onOpen("memory") }) { Text(stringResource(R.string.nav_memory)) }
                }
            }
            item { SectionTitle(stringResource(R.string.set_backup)) }
            item {
                InfoCard {
                    Text(stringResource(R.string.backup_note), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { exporter.launch("thesystemai-backup.json") }) { Text(stringResource(R.string.export)) }
                        OutlinedButton(onClick = { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text(stringResource(R.string.restore)) }
                    }
                }
            }
        }
    }
    if (modelMenu) AlertDialog(
        onDismissRequest = { modelMenu = false },
        title = { Text(stringResource(R.string.set_choose_model)) },
        text = {
            if (models.isEmpty() && modelsErr == null) CircularProgressIndicator()
            else androidx.compose.foundation.lazy.LazyColumn {
                items(models) { m -> TextButton(onClick = { vm.set(Pref.MODEL, m); modelMenu = false }) { Text(m) } }
            }
        },
        confirmButton = { TextButton(onClick = { modelMenu = false }) { Text(stringResource(R.string.close)) } }
    )
}

// ───────────── API keys ─────────────
@HiltViewModel
class ApiKeysViewModel @Inject constructor(
    private val dao: ApiKeyDao, private val vault: KeyVault, private val gemini: GeminiClient
) : ViewModel() {
    val keys = dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val testing = MutableStateFlow<Long?>(null)

    fun save(k: ApiKeyEntity, name: String, secret: String) {
        viewModelScope.launch {
            if (k.id == 0L) {
                val first = dao.all().isEmpty()
                val id = dao.insert(k.copy(name = name.trim(), priority = dao.all().size, isDefault = first))
                vault.put(id, secret)
            } else {
                dao.update(k.copy(name = name.trim()))
                if (secret.isNotBlank()) { vault.put(k.id, secret); dao.setStatus(k.id, "UNKNOWN", System.currentTimeMillis(), null) }
            }
        }
    }
    fun delete(k: ApiKeyEntity) { viewModelScope.launch { vault.remove(k.id); dao.delete(k.id) } }
    fun toggle(k: ApiKeyEntity) { viewModelScope.launch { dao.update(k.copy(enabled = !k.enabled)) } }
    fun makeDefault(k: ApiKeyEntity) { viewModelScope.launch { dao.setDefault(k.id) } }
    fun move(k: ApiKeyEntity, delta: Int) {
        viewModelScope.launch {
            val list = dao.all().toMutableList()
            val i = list.indexOfFirst { it.id == k.id }; val j = i + delta
            if (i < 0 || j !in list.indices) return@launch
            val t = list[i]; list[i] = list[j]; list[j] = t
            list.forEachIndexed { idx, e -> dao.update(e.copy(priority = idx)) }
        }
    }
    fun test(k: ApiKeyEntity) {
        viewModelScope.launch {
            testing.value = k.id
            val secret = vault.get(k.id)
            try {
                if (secret == null) throw GeminiException(com.thesystem.ai.ai.Kind.INVALID_KEY)
                gemini.listModels(secret)
                dao.setStatus(k.id, "OK", System.currentTimeMillis(), null)
            } catch (e: GeminiException) {
                dao.setStatus(k.id, gemini.statusOf(e.kind), System.currentTimeMillis(), e.kind.name)
            } finally { testing.value = null }
        }
    }
}

@Composable
fun ApiKeysScreen(onBack: () -> Unit, vm: ApiKeysViewModel = hiltViewModel()) {
    val keys by vm.keys.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<ApiKeyEntity?>(null) }
    var deleting by remember { mutableStateOf<ApiKeyEntity?>(null) }
    AppScaffold(stringResource(R.string.set_keys), onBack, fab = {
        FloatingActionButton(onClick = { editing = ApiKeyEntity() }) { Icon(Icons.Default.Add, stringResource(R.string.add)) }
    }) { pad ->
        ScreenList(pad) {
            item { InfoCard { Text(stringResource(R.string.keys_security_note), style = MaterialTheme.typography.bodySmall); Text(stringResource(R.string.keys_quota_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) } }
            if (keys.isEmpty()) item { EmptyHint(stringResource(R.string.keys_empty)) }
            items(keys, key = { it.id }) { k ->
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(k.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = { vm.makeDefault(k) }) { Icon(if (k.isDefault) Icons.Default.Star else Icons.Default.StarBorder, stringResource(R.string.keys_default)) }
                    }
                    val st = when (k.status) { "OK" -> R.string.ks_ok; "INVALID" -> R.string.ks_invalid; "RATE_LIMITED" -> R.string.ks_rate; "QUOTA" -> R.string.ks_quota; "NETWORK" -> R.string.ks_network; "ERROR" -> R.string.ks_error; else -> R.string.ks_unknown }
                    Text(stringResource(R.string.keys_status) + ": " + stringResource(st) + (k.lastCheckedAt?.let { " • " + fmtDateTime(it) } ?: ""), style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(k.enabled, { vm.toggle(k) })
                        IconButton(onClick = { vm.move(k, -1) }) { Icon(Icons.Default.ArrowUpward, stringResource(R.string.keys_up)) }
                        IconButton(onClick = { vm.move(k, 1) }) { Icon(Icons.Default.ArrowDownward, stringResource(R.string.keys_down)) }
                        if (testing == k.id) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else TextButton(onClick = { vm.test(k) }) { Text(stringResource(R.string.keys_test)) }
                        IconButton(onClick = { editing = k }) { Icon(Icons.Default.Edit, stringResource(R.string.edit)) }
                        IconButton(onClick = { deleting = k }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                }
            }
        }
    }
    editing?.let { k ->
        var name by remember(k) { mutableStateOf(k.name) }
        var secret by remember(k) { mutableStateOf("") }
        FormDialog(stringResource(if (k.id == 0L) R.string.keys_new else R.string.keys_edit),
            saveEnabled = name.isNotBlank() && (k.id != 0L || secret.length >= 20), onDismiss = { editing = null },
            onSave = { vm.save(k, name, secret.trim()); editing = null }) {
            Field(name, { name = it }, stringResource(R.string.f_name))
            Field(secret, { secret = it }, stringResource(if (k.id == 0L) R.string.keys_secret else R.string.keys_secret_replace), secret = true)
        }
    }
    deleting?.let { k -> ConfirmDialog(stringResource(R.string.confirm_delete, k.name), { vm.delete(k) }) { deleting = null } }
}
