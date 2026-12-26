package com.example.bluetoothchattingsystem.ui

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.local.AttachmentEntity
import com.example.bluetoothchattingsystem.data.local.MediaState
import com.example.bluetoothchattingsystem.data.local.MessageEntity
import com.example.bluetoothchattingsystem.data.local.MessageKind
import com.example.bluetoothchattingsystem.data.local.MessageStatus
import com.example.bluetoothchattingsystem.data.local.MessageWithAttachment
import com.example.bluetoothchattingsystem.media.MediaProblem
import com.example.bluetoothchattingsystem.media.VoicePlayer
import com.example.bluetoothchattingsystem.media.VoiceRecorder
import com.example.bluetoothchattingsystem.util.Locator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadViewModel(val repository: ChatRepository, val peerId: String, context: Context) : ViewModel() {
    private val limit = MutableStateFlow(PAGE)
    val messages = limit.flatMapLatest { repository.thread(peerId, it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val person = repository.person(peerId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val recorder = VoiceRecorder(context.applicationContext, viewModelScope)
    val player = VoicePlayer(context.applicationContext, viewModelScope)
    private val _problems = Channel<String>(Channel.BUFFERED)
    val problems = _problems.receiveAsFlow()

    fun older() {
        if ((messages.value?.size ?: 0) >= limit.value) limit.value += PAGE
    }

    /** Goes on when the chat is closed meanwhile, unless [untilClosed]. */
    fun run(failure: String, untilClosed: Boolean = false, action: suspend () -> Any?) {
        viewModelScope.launch {
            try {
                if ((if (untilClosed) action() else withContext(NonCancellable) { action() }) == false) _problems.send(failure)
            } catch (e: MediaProblem) {
                _problems.send(e.message ?: failure)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Thread", failure, e)
                _problems.send(failure)
            }
        }
    }

    fun tell(text: String) { _problems.trySend(text) }

    fun finishVoice() {
        val take = recorder.stop()
        if (take == null) tell("Hold on a little longer to record a voice note.")
        else run("The voice note could not be sent.") { repository.sendVoice(peerId, take) }
    }

    override fun onCleared() {
        recorder.cancel()
        player.stop()
    }

    private companion object { const val PAGE = 80 }
}

@Composable
fun ThreadScreen(repository: ChatRepository, peerId: String, onBack: () -> Unit, onPerson: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val model = viewModel(key = peerId) { ThreadViewModel(repository, peerId, context) }
    val rows by model.messages.collectAsStateWithLifecycle()
    val person by model.person.collectAsStateWithLifecycle()
    val peers by repository.peers.collectAsStateWithLifecycle()
    val call by repository.call.collectAsStateWithLifecycle()
    val recording by model.recorder.state.collectAsStateWithLifecycle()
    val playing by model.player.state.collectAsStateWithLifecycle()
    val peer = peers[peerId]
    val name = person?.name ?: peer?.profile?.name ?: "Chat"
    val archived = person != null && person?.publicKey == null && peer == null

    var draft by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<MessageWithAttachment?>(null) }
    var info by remember { mutableStateOf<MessageWithAttachment?>(null) }
    var photo by remember { mutableStateOf<String?>(null) }
    var attaching by remember { mutableStateOf(false) }
    var radioSheet by remember { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf<String?>(null) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }

    DisposableEffect(peerId) {
        repository.openThread(peerId)
        onDispose { repository.closeThread(peerId) }
    }
    LaunchedEffect(model) { model.problems.collect { snackbar.currentSnackbarData?.dismiss(); launch { snackbar.showSnackbar(it) } } }
    LaunchedEffect(call) { if (call?.peerId == peerId) radioSheet = true }

    val gone = "This person can't be reached from this chat."
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.run("The photo could not be sent.") { repository.sendPhoto(peerId, uri) }
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = shot?.let(::File)
        shot = null
        if (ok && file != null) model.run("The photo could not be sent.") {
            try { repository.sendPhoto(peerId, Uri.fromFile(file)) } finally { file.delete() }
        }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.run("The file could not be sent.") { repository.sendFile(peerId, uri) }
    }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val path = saving
        saving = null
        if (uri != null && path != null) model.run("The file could not be saved.") { repository.files.export(path, uri); model.tell("Saved") }
    }
    val camera = rememberPermission(listOf(Manifest.permission.CAMERA)) { ok ->
        if (ok) {
            val file = File(context.cacheDir, "camera/shot-${System.currentTimeMillis()}.jpg").apply { parentFile?.mkdirs() }
            shot = file.path
            runCatching { takePhoto.launch(context.share(file)) }.onFailure { model.tell("No camera app was found.") }
        }
    }
    val location = rememberPermission(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) {
        if (Locator.allowed(context)) model.run("Your location could not be found. Check that Location is on.", untilClosed = true) {
            model.tell("Finding your location")
            Locator.current(context)?.let { repository.sendText(peerId, String.format(Locale.US, "geo:%.5f,%.5f", it.latitude, it.longitude)) } ?: false
        }
    }
    val microphone = rememberPermission(listOf(Manifest.permission.RECORD_AUDIO)) { ok ->
        if (ok) {
            model.player.stop()
            if (!model.recorder.start()) model.tell("The microphone is busy.")
        }
    }

    Scaffold(
        Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbar, Modifier.imePadding()) },
        containerColor = if (MaterialTheme.tones.dark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                Row(Modifier.padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Row(
                        Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "Contact details", onClick = onPerson).padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Avatar(name, person?.avatarId ?: peer?.profile?.avatarId ?: 1, 40.dp, inReach = peer != null)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (person?.isVerified == true) Icon(Icons.Rounded.Verified, "Verified", Modifier.padding(start = 4.dp).width(16.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                            Text(
                                when {
                                    archived -> "Chat from an older version"
                                    peer != null -> reachText(peer)
                                    else -> lastSeen(person?.lastSeen ?: 0)?.let { "Out of range, seen $it" } ?: "Out of range"
                                },
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (peer != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (peer != null && person?.isBlocked != true) IconButton({ radioSheet = true }) { Icon(Icons.Rounded.RecordVoiceOver, "Talk live") }
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).imePadding()) {
            MessageList(
                rows, Modifier.weight(1f), waitingHint = peer == null && !archived, playing = playing, onOlder = model::older,
                onLongPress = { selected = it },
                onTap = { row ->
                    val a = row.attachment
                    when {
                        row.message.status == MessageStatus.FAILED && row.message.outgoing ->
                            if (archived) model.tell(gone) else model.run("The message could not be sent.") { repository.retry(row.message) }
                        a == null -> ChatRepository.geoOf(row.message.body)?.let { (lat, lon) -> context.openMap(lat, lon, name, model::tell) }
                        a.state == MediaState.OFFERED && !row.message.outgoing || a.state == MediaState.FAILED && !row.message.outgoing ->
                            model.run("The download could not start.") { repository.download(row.message.id) }
                        a.state == MediaState.TRANSFERRING && !row.message.outgoing ->
                            model.run("The download could not be stopped.") { repository.cancelDownload(row.message.id) }
                        row.message.kind == MessageKind.IMAGE -> photo = a.path
                        row.message.kind == MessageKind.VOICE -> if (!model.player.toggle(row.message.id, a.path)) model.tell("This voice note can't be played.")
                        else -> context.openFile(a, model::tell)
                    }
                },
                onSeek = model.player::seek
            )
            when {
                archived -> Text(
                    "This chat was made before people had lasting identities, so it can only be read. New messages start a new chat.",
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                person?.isBlocked == true -> Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("You blocked $name.", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    TextButton({ scope.launch { repository.setBlocked(peerId, false) } }) { Text("Unblock") }
                }
                recording != null -> RecordingBar(recording!!, onCancel = model.recorder::cancel, onSend = model::finishVoice, Modifier.navigationBarsPadding())
                else -> Composer(
                    draft, { draft = it }, "Message", Modifier.navigationBarsPadding(), editing = editing?.let { id -> rows?.firstOrNull { it.message.id == id }?.message?.body.orEmpty() },
                    onCancelEdit = { editing = null; draft = "" }, onAttach = { attaching = true }, onRecord = microphone,
                    onSend = {
                        val text = draft
                        val target = editing
                        draft = ""
                        editing = null
                        model.run(gone) { if (target != null) repository.edit(target, text) else repository.sendText(peerId, text) }
                    }
                )
            }
        }
    }

    if (attaching) AttachSheet(
        onDismiss = { attaching = false },
        onPhoto = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onCamera = camera, onFile = { pickFile.launch(arrayOf("*/*")) }, onLocation = location
    )
    selected?.let { row ->
        MessageSheet(
            row, onDismiss = { selected = null },
            onCopy = { context.copy(row.message.body) },
            onEdit = { editing = row.message.id; draft = row.message.body },
            onSave = { row.attachment?.let { saving = it.path; saveAs.launch(it.name) } },
            onInfo = { info = row },
            onDelete = { everyone ->
                if (playing?.id == row.message.id) model.player.stop()
                model.run("The message could not be deleted.") {
                    if (everyone) repository.deleteForEveryone(row.message) else repository.deleteForMe(row.message)
                }
            }
        )
    }
    info?.let { MessageInfo(it) { info = null } }
    photo?.let { PhotoViewer(it) { photo = null } }
    if (radioSheet) TalkSheet(repository, peerId, name, peer != null, call) { radioSheet = false }
}

@Composable
private fun MessageList(
    rows: List<MessageWithAttachment>?, modifier: Modifier, waitingHint: Boolean, playing: VoicePlayer.State?, onOlder: () -> Unit,
    onLongPress: (MessageWithAttachment) -> Unit, onTap: (MessageWithAttachment) -> Unit, onSeek: (String, Float) -> Unit
) {
    val context = LocalContext.current
    val list = rememberLazyListState()
    val newest = rows?.firstOrNull()?.message
    var seen by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(newest?.id) {
        // Follow new messages only for someone already at the bottom, or for their own.
        if (newest != null && seen != null && (newest.outgoing || list.firstVisibleItemIndex <= 2)) list.animateScrollToItem(0)
        seen = newest?.id ?: ""
    }
    val nearEnd by remember { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 10 } }
    LaunchedEffect(nearEnd, rows?.size) { if (nearEnd && rows != null) onOlder() }

    if (rows == null) return Box(modifier.fillMaxWidth())
    if (rows.isEmpty()) return Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        EmptyState(
            Icons.Rounded.Lock, "Only the two of you",
            "Messages are encrypted on this phone and opened on theirs. Phones that pass them along can't read them."
        )
    }
    LazyColumn(modifier.fillMaxWidth(), list, reverseLayout = true, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
        if (waitingHint && newest?.outgoing == true && newest.status == MessageStatus.WAITING) item(key = "hint") {
            Text(
                "Waiting until they're in reach. Phones you pass may carry it to them.",
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.tones.waiting
            )
        }
        itemsIndexed(rows, key = { _, r -> r.message.id }, contentType = { _, r -> r.message.kind }) { i, row ->
            val older = rows.getOrNull(i + 1)?.message
            val newer = rows.getOrNull(i - 1)?.message
            val newDay = older == null || daysAgo(older.sortAt) != daysAgo(row.message.sortAt)
            // Not animated: when the keyboard resizes the list meanwhile, animateItem can leave a message drawn off screen.
            Column(Modifier.fillMaxWidth()) {
                if (newDay) Text(
                    dayTitle(context, row.message.sortAt), Modifier.fillMaxWidth().padding(vertical = 14.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Bubble(
                    row, joinsOlder = !newDay && joined(older, row.message), joinsNewer = newer != null && joined(row.message, newer),
                    playing = playing?.takeIf { it.id == row.message.id }, onLongPress = { onLongPress(row) }, onTap = { onTap(row) },
                    onSeek = { onSeek(row.message.id, it) }
                )
            }
        }
    }
}

/** Messages by one person in quick succession read as one block. */
private fun joined(a: MessageEntity, b: MessageEntity) = a.outgoing == b.outgoing && b.sortAt - a.sortAt < 4 * 60_000

fun Context.share(file: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", file)

private fun Context.openFile(a: AttachmentEntity, onProblem: (String) -> Unit) {
    val file = File(a.path)
    if (!file.exists()) return onProblem("The file is no longer on this phone.")
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(share(file), a.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { startActivity(Intent.createChooser(view, a.name)) }.onFailure { onProblem("No app on this phone opens that kind of file.") }
}

private fun Context.openMap(lat: Double, lon: Double, name: String, onProblem: (String) -> Unit) {
    val place = Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(name)})")
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, place)) }.onFailure {
        copy("$lat, $lon")
        onProblem("No map app found. The coordinates were copied.")
    }
}

fun Context.copy(text: String) {
    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("B-Chat", text))
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
}
