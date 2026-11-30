@file:OptIn(ExperimentalMaterial3Api::class)

package com.thesystem.ai.ui

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thesystem.ai.R
import com.thesystem.ai.ai.*
import com.thesystem.ai.automation.Schedulers
import com.thesystem.ai.data.db.*
import com.thesystem.ai.security.AppSettings
import com.thesystem.ai.security.Pref
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.inject.Inject

data class ChatUi(val loading: Boolean = false, @StringRes val error: Int? = null, val errorDetail: String = "", val notice: Int? = null)

fun Kind.res(): Int = when (this) {
    Kind.NO_KEY -> R.string.err_no_key
    Kind.INVALID_KEY -> R.string.err_invalid_key
    Kind.RATE_LIMIT -> R.string.err_rate_limit
    Kind.QUOTA -> R.string.err_quota
    Kind.NETWORK -> R.string.err_network
    Kind.MODEL -> R.string.err_model
    Kind.BLOCKED -> R.string.err_blocked
    Kind.API -> R.string.err_api
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val app: Application, private val convDao: ConversationDao, private val msgDao: MessageDao,
    private val attDao: AttachmentDao, private val actionDao: ActionDao, private val processor: AttachmentProcessor,
    private val engine: AgentEngine, private val tools: AgentTools, private val settings: AppSettings
) : AndroidViewModel(app) {
    val conversationId = MutableStateFlow(0L)
    val conversations = convDao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val messages = conversationId.flatMapLatest { msgDao.observe(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val drafts = conversationId.flatMapLatest { attDao.observeDrafts(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val pendingActions = conversationId.flatMapLatest { actionDao.observePending(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val consent = settings.flow.map { it.aiConsent }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val ui = MutableStateFlow(ChatUi())
    private var job: Job? = null

    init {
        viewModelScope.launch { conversationId.value = convDao.latest()?.id ?: convDao.insert(ConversationEntity()) }
        viewModelScope.launch(Dispatchers.IO) { engine.warmUp() }
    }

    fun acceptConsent() { viewModelScope.launch { settings.set(Pref.CONSENT, true) } }

    fun newChat() { viewModelScope.launch { conversationId.value = convDao.insert(ConversationEntity()) } }
    fun open(id: Long) { conversationId.value = id }
    fun deleteConversation(id: Long) {
        viewModelScope.launch {
            convDao.delete(id)
            if (conversationId.value == id) conversationId.value = convDao.latest()?.id ?: convDao.insert(ConversationEntity())
        }
    }

    fun attach(uris: List<Uri>) {
        val cid = conversationId.value; if (cid == 0L) return
        viewModelScope.launch {
            for (u in uris) {
                val r = processor.import(cid, u)
                if (r is AttachmentProcessor.Outcome.Rejected) {
                    ui.update { it.copy(notice = when (r.reason) {
                        AttachmentProcessor.Reason.TOO_LARGE -> R.string.att_too_large
                        AttachmentProcessor.Reason.UNSUPPORTED -> R.string.att_unsupported
                        AttachmentProcessor.Reason.READ_ERROR -> R.string.att_read_error }) }
                }
            }
        }
    }
    fun removeDraft(a: AttachmentEntity) { viewModelScope.launch { processor.remove(a) } }
    fun clearNotice() { ui.update { it.copy(notice = null) } }

    fun send(text: String) {
        val cid = conversationId.value
        if (cid == 0L || ui.value.loading) return
        viewModelScope.launch {
            val ds = attDao.drafts(cid)
            val t = text.trim()
            if (t.isEmpty() && ds.isEmpty()) return@launch
            val mid = msgDao.insert(MessageEntity(conversationId = cid, role = "user", text = t, status = "PENDING_AI",
                attachmentNames = ds.joinToString(", ") { it.name }.ifEmpty { null }))
            ds.forEach { attDao.update(it.copy(messageId = mid)) }
            convDao.get(cid)?.takeIf { it.title.isBlank() }?.let { convDao.update(it.copy(title = (t.ifEmpty { ds.first().name }).take(40))) }
            run(mid)
        }
    }

    fun retry(m: MessageEntity) {
        if (ui.value.loading) return
        viewModelScope.launch { msgDao.setStatus(m.id, "PENDING_AI", null); run(m.id) }
    }

    fun stop() { job?.cancel() }

    private fun online(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val c = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)   // VALIDATED can be false on networks that block Google's connectivity check, which wrongly queued messages as offline
    }

    private fun run(mid: Long) {
        val cid = conversationId.value
        job = viewModelScope.launch {
            ui.value = ChatUi(loading = true)
            try {
                if (!online()) { Schedulers.enqueuePendingChat(app); ui.value = ChatUi(error = R.string.chat_offline_queued); return@launch }
                engine.respond(cid, mid)
                ui.value = ChatUi()
            } catch (e: CancellationException) {
                withContext(NonCancellable) { msgDao.setStatus(mid, "ERROR", "STOPPED") }
                throw e
            } catch (e: GeminiException) {
                if (e.kind == Kind.NETWORK) { Schedulers.enqueuePendingChat(app); ui.value = ChatUi(error = R.string.chat_offline_queued) }
                else { msgDao.setStatus(mid, "ERROR", e.kind.name); ui.value = ChatUi(error = e.kind.res(), errorDetail = e.detail) }
            } catch (e: Exception) {
                msgDao.setStatus(mid, "ERROR", "UNKNOWN"); ui.value = ChatUi(error = R.string.err_unknown)
            } finally {
                ui.update { it.copy(loading = false) }
            }
        }
    }

    fun accept(a: AgentActionEntity) {
        viewModelScope.launch {
            val c = settings.localizedContext()
            val res = try { tools.execute(a.toolName, JSONObject(a.argsJson)); true } catch (e: Exception) { false }
            actionDao.update(a.copy(status = if (res) "DONE" else "FAILED"))
            msgDao.insert(MessageEntity(conversationId = a.conversationId, role = "model",
                text = c.getString(if (res) R.string.action_done else R.string.action_failed, a.summary)))
        }
    }
    fun reject(a: AgentActionEntity) {
        viewModelScope.launch {
            val c = settings.localizedContext()
            actionDao.update(a.copy(status = "REJECTED"))
            msgDao.insert(MessageEntity(conversationId = a.conversationId, role = "model", text = c.getString(R.string.action_rejected, a.summary)))
        }
    }
}

@Composable
fun ChatScreen(vm: ChatViewModel = hiltViewModel()) {
    val messages by vm.messages.collectAsStateWithLifecycle()
    val drafts by vm.drafts.collectAsStateWithLifecycle()
    val actions by vm.pendingActions.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val consent by vm.consent.collectAsStateWithLifecycle()
    val convs by vm.conversations.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    var consentFor by remember { mutableStateOf<(() -> Unit)?>(null) }
    val list = rememberLazyListState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.attach(it) }

    fun guarded(action: () -> Unit) { if (consent) action() else consentFor = action }
    LaunchedEffect(messages.size, actions.size) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.size - 1) }
    LaunchedEffect(ui.notice) { ui.notice?.let { android.widget.Toast.makeText(ctx, ctx.getString(it), android.widget.Toast.LENGTH_LONG).show(); vm.clearNotice() } }

    AppScaffold(stringResource(R.string.nav_chat), actions = {
        IconButton(onClick = { showHistory = true }) { Icon(Icons.Default.History, stringResource(R.string.chat_history)) }
        IconButton(onClick = { vm.newChat() }) { Icon(Icons.Default.AddComment, stringResource(R.string.chat_new)) }
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding()).imePadding()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (messages.isEmpty()) item { EmptyHint(stringResource(R.string.chat_empty)) }
                items(messages, key = { it.id }) { m -> Bubble(m, onRetry = { vm.retry(m) }) }
                if (ui.loading) item { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.chat_thinking)) } }
            }
            actions.forEach { a ->
                InfoCard(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(stringResource(R.string.action_confirm_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
                    Text(stringResource(actionLabel(a.toolName), a.summary))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.accept(a) }) { Text(stringResource(R.string.accept)) }
                        OutlinedButton(onClick = { vm.reject(a) }) { Text(stringResource(R.string.reject)) }
                    }
                }
            }
            ui.error?.let {
                Text(stringResource(it) + if (ui.errorDetail.isNotBlank()) "\n${ui.errorDetail}" else "", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            if (drafts.isNotEmpty()) {
                androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(drafts, key = { it.id }) { d -> DraftChip(d) { vm.removeDraft(d) } }
                }
                Text(stringResource(R.string.att_disclosure), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                IconButton(onClick = { guarded { picker.launch(arrayOf("*/*")) } }) { Icon(Icons.Default.AttachFile, stringResource(R.string.attach)) }
                OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text(stringResource(R.string.chat_hint)) }, maxLines = 5, shape = RoundedCornerShape(20.dp))
                if (ui.loading) IconButton(onClick = { vm.stop() }) { Icon(Icons.Default.Stop, stringResource(R.string.stop)) }
                else IconButton(onClick = { guarded { vm.send(input); input = "" } }, enabled = input.isNotBlank() || drafts.isNotEmpty()) {
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send))
                }
            }
        }
    }

    if (showHistory) AlertDialog(
        onDismissRequest = { showHistory = false },
        title = { Text(stringResource(R.string.chat_history)) },
        text = {
            LazyColumn {
                items(convs, key = { it.id }) { c ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.open(c.id); showHistory = false }, modifier = Modifier.weight(1f)) {
                            Text(c.title.ifBlank { stringResource(R.string.chat_untitled) }, maxLines = 1)
                        }
                        IconButton(onClick = { vm.deleteConversation(c.id) }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showHistory = false }) { Text(stringResource(R.string.close)) } }
    )
    consentFor?.let { act ->
        AlertDialog(
            onDismissRequest = { consentFor = null },
            title = { Text(stringResource(R.string.consent_title)) },
            text = { Text(stringResource(R.string.consent_text)) },
            confirmButton = { TextButton(onClick = { vm.acceptConsent(); consentFor = null; act() }) { Text(stringResource(R.string.consent_accept)) } },
            dismissButton = { TextButton(onClick = { consentFor = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

@StringRes
private fun actionLabel(tool: String): Int = when (tool) {
    "delete_task" -> R.string.act_delete_task
    "delete_memory" -> R.string.act_delete_memory
    "cancel_reminder" -> R.string.act_cancel_reminder
    "add_website_monitor" -> R.string.act_add_website_monitor
    else -> R.string.act_generic
}

@Composable
private fun Bubble(m: MessageEntity, onRetry: () -> Unit) {
    val mine = m.role == "user"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.widthIn(max = 320.dp)
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                m.attachmentNames?.let { Text("📎 $it", style = MaterialTheme.typography.labelSmall) }
                if (m.text.isNotBlank()) SelectionContainer { Text(m.text) }
                if (m.status == "PENDING_AI") Text(stringResource(R.string.msg_pending), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                if (m.status == "ERROR") {
                    Text(stringResource(if (m.errorKind == "STOPPED") R.string.msg_stopped else R.string.msg_failed), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                }
            }
        }
    }
}

@Composable
private fun DraftChip(a: AttachmentEntity, onRemove: () -> Unit) {
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, a.path) {
        if (a.mime.startsWith("image/")) value = withContext(Dispatchers.IO) {
            try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(a.path, o)
                val o2 = BitmapFactory.Options().apply { inSampleSize = (o.outWidth / 160).coerceAtLeast(1) }
                BitmapFactory.decodeFile(a.path, o2)?.asImageBitmap()
            } catch (e: Throwable) { null }
        }
    }
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.padding(6.dp).widthIn(max = 240.dp), verticalAlignment = Alignment.CenterVertically) {
            if (bmp != null) Image(bmp!!, null, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
            else Icon(Icons.Default.Description, null, Modifier.size(32.dp))
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f, fill = false)) {
                Text(a.name, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                Text(a.extractedText?.replace("\n", " ")?.take(60) ?: stringResource(R.string.att_binary_fmt, a.sizeBytes / 1024),
                    maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Close, stringResource(R.string.remove)) }
        }
    }
}
