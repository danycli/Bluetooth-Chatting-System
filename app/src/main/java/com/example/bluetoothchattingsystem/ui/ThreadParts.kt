package com.example.bluetoothchattingsystem.ui

import android.Manifest
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.bluetoothchattingsystem.ble.has
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.LiveCall
import com.example.bluetoothchattingsystem.data.local.MediaState
import com.example.bluetoothchattingsystem.data.local.MessageKind
import com.example.bluetoothchattingsystem.data.local.MessageStatus
import com.example.bluetoothchattingsystem.data.local.MessageWithAttachment
import com.example.bluetoothchattingsystem.media.VoiceRecorder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun Composer(
    text: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, editing: String? = null,
    onCancelEdit: () -> Unit = {}, onAttach: (() -> Unit)? = null, onRecord: (() -> Unit)? = null, onSend: () -> Unit
) {
    // Text that is put in from outside, such as a message to edit, starts with the cursor behind it.
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(editing) {
        if (editing == null) return@LaunchedEffect
        delay(350) // The menu that started the edit has to close before the keyboard may open.
        focus.requestFocus()
        keyboard?.show()
    }
    Column(modifier.fillMaxWidth()) {
        if (editing != null) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text("Editing", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(editing, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onCancelEdit) { Icon(Icons.Rounded.Close, "Stop editing") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
            if (onAttach != null && editing == null) IconButton(onAttach, Modifier.padding(bottom = 4.dp)) { Icon(Icons.Rounded.Add, "Attach") }
            TextField(
                field, { field = it; if (it.text != text) onChange(it.text) },
                Modifier.weight(1f).heightIn(min = 52.dp).focusRequester(focus), placeholder = { Text(hint) }, maxLines = 6, shape = RoundedCornerShape(26.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            )
            Spacer(Modifier.width(8.dp))
            val canSend = text.isNotBlank()
            if (canSend || onRecord == null) FilledIconButton(onSend, Modifier.size(52.dp), enabled = canSend) {
                Icon(if (editing != null) Icons.Rounded.Done else Icons.AutoMirrored.Rounded.Send, if (editing != null) "Save edit" else "Send")
            } else FilledIconButton(onRecord, Modifier.size(52.dp)) { Icon(Icons.Rounded.Mic, "Record a voice note") }
        }
    }
}

@Composable
fun RecordingBar(state: VoiceRecorder.State, onCancel: () -> Unit, onSend: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onCancel) { Icon(Icons.Rounded.DeleteOutline, "Discard recording") }
        Row(
            Modifier.weight(1f).height(52.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(MaterialTheme.tones.live))
            Text(lengthText(state.elapsedMs.toInt()), style = MaterialTheme.typography.titleSmall)
            val recent = state.levels.takeLast(VoiceRecorder.BARS)
            val bars = ByteArray(VoiceRecorder.BARS) { i -> recent.getOrElse(i - (VoiceRecorder.BARS - recent.size)) { 0 }.toByte() }
            Waveform(bars, 1f, MaterialTheme.colorScheme.primary, Modifier.weight(1f).height(28.dp))
        }
        Spacer(Modifier.width(8.dp))
        FilledIconButton(onSend, Modifier.size(52.dp)) { Icon(Icons.AutoMirrored.Rounded.Send, "Send voice note") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachSheet(onDismiss: () -> Unit, onPhoto: () -> Unit, onCamera: () -> Unit, onFile: () -> Unit, onLocation: () -> Unit) {
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 28.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            for ((label, icon, action) in listOf(
                Triple("Photo", Icons.Rounded.PhotoLibrary, onPhoto), Triple("Camera", Icons.Rounded.PhotoCamera, onCamera),
                Triple("File", Icons.AutoMirrored.Rounded.InsertDriveFile, onFile), Triple("Location", Icons.Rounded.LocationOn, onLocation)
            )) Column(
                Modifier.clip(RoundedCornerShape(16.dp)).clickable { onDismiss(); action() }.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Text(label, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
fun SheetAction(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color)
        Text(label, Modifier.padding(start = 18.dp), style = MaterialTheme.typography.bodyLarge, color = color)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageSheet(
    row: MessageWithAttachment, onDismiss: () -> Unit, onCopy: () -> Unit, onEdit: () -> Unit, onSave: () -> Unit, onInfo: () -> Unit, onDelete: (Boolean) -> Unit
) {
    val m = row.message
    val a = row.attachment
    val legacy = m.id.startsWith(ChatRepository.LEGACY)
    fun then(action: () -> Unit): () -> Unit = { onDismiss(); action() }
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(bottom = 20.dp)) {
            if (!m.deleted) {
                if (m.kind == MessageKind.TEXT) SheetAction(Icons.Rounded.ContentCopy, "Copy", onClick = then(onCopy))
                if (m.kind == MessageKind.TEXT && m.outgoing && !legacy && ChatRepository.geoOf(m.body) == null) {
                    SheetAction(Icons.Rounded.Edit, "Edit", onClick = then(onEdit))
                }
                if (a != null && (m.outgoing || a.state == MediaState.READY)) SheetAction(Icons.Rounded.SaveAlt, "Save to phone", onClick = then(onSave))
                SheetAction(Icons.Rounded.Info, "Details", onClick = then(onInfo))
                if (m.outgoing && !legacy) SheetAction(Icons.Rounded.DeleteOutline, "Delete for everyone", true, then { onDelete(true) })
            }
            SheetAction(Icons.Rounded.DeleteOutline, "Delete for me", true, then { onDelete(false) })
        }
    }
}

@Composable
fun MessageInfo(row: MessageWithAttachment, onDismiss: () -> Unit) {
    val m = row.message
    val stamp = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    AlertDialog(
        onDismissRequest = onDismiss, confirmButton = { TextButton(onDismiss) { Text("Close") } }, title = { Text("Details") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Fact("Written", stamp.format(Date(m.sentAt)))
                if (!m.outgoing) Fact("Arrived", stamp.format(Date(m.sortAt)))
                if (m.editedAt > 0) Fact("Edited", stamp.format(Date(m.editedAt)))
                if (m.outgoing) Fact("Status", when (m.status) {
                    MessageStatus.WAITING -> "Waiting to be delivered"
                    MessageStatus.DELIVERED -> "Delivered to their phone"
                    MessageStatus.READ -> "Read"
                    MessageStatus.FAILED -> "Not delivered"
                    MessageStatus.RECEIVED -> "Received"
                })
                row.attachment?.let { Fact("File", "${it.name}, ${sizeText(it.size)}") }
            }
        }
    )
}

@Composable
private fun Fact(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
fun PhotoViewer(path: String, onDismiss: () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val image by rememberPhoto(path, 2400)
        var scale by remember { mutableFloatStateOf(1f) }
        var shift by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 6f)
                val room = Offset(size.width * (scale - 1) / 2, size.height * (scale - 1) / 2)
                val next = shift + pan
                shift = Offset(next.x.coerceIn(-room.x, room.x), next.y.coerceIn(-room.y, room.y))
            }
        }) {
            image?.let {
                Image(it, "Photo", Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift.x; translationY = shift.y }, contentScale = ContentScale.Fit)
            }
            IconButton(onDismiss, Modifier.statusBarsPadding().padding(8.dp)) { Icon(Icons.Rounded.Close, "Close photo", tint = Color.White) }
        }
    }
}

/** Push-to-talk. Audio goes out while the button is held and is never stored. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TalkSheet(repository: ChatRepository, peerId: String, name: String, inReach: Boolean, call: LiveCall?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val talking = call?.peerId == peerId && call.outgoing
    val hearing = call?.peerId == peerId && !call.outgoing
    var refused by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(call) { while (call != null) { now = System.currentTimeMillis(); delay(200) } }
    val askMic by rememberUpdatedState(rememberPermission(listOf(Manifest.permission.RECORD_AUDIO)) { })
    val reach by rememberUpdatedState(inReach)

    suspend fun begin() {
        refused = !repository.startTalking(peerId)
        if (!refused) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    DisposableEffect(Unit) {
        onDispose {
            repository.stopTalking()
            repository.endIncomingCall()
        }
    }

    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (hearing) "$name is talking" else "Talk to $name", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                when {
                    !inReach -> "$name went out of range."
                    hearing -> "Wait for them to finish."
                    talking -> "They hear you now."
                    refused -> "That didn't work. The microphone may be in use."
                    else -> "Hold the button and speak. They hear you if they have this chat open, or if you're one of their favourites."
                },
                Modifier.padding(top = 6.dp, bottom = 28.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val ready = inReach && !hearing
            val color by animateColorAsState(
                if (talking) MaterialTheme.tones.live else if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest, label = "talk"
            )
            val grow by animateFloatAsState(if (talking) 1.08f else 1f, label = "press")
            Box(
                Modifier.size(148.dp).graphicsLayer { scaleX = grow; scaleY = grow }.clip(CircleShape).background(color)
                    .semantics {
                        role = Role.Button
                        contentDescription = if (talking) "Stop talking" else "Start talking"
                        // Holding is hard with a screen reader, so there it switches on and off.
                        onClick {
                            if (talking) repository.stopTalking() else scope.launch { begin() }
                            true
                        }
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown()
                            if (!context.has(Manifest.permission.RECORD_AUDIO)) {
                                waitForUpOrCancellation()
                                askMic()
                                return@awaitEachGesture
                            }
                            if (!reach) return@awaitEachGesture
                            val starting = scope.launch { begin() }
                            waitForUpOrCancellation()
                            scope.launch { starting.join(); repository.stopTalking() }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Mic, null, Modifier.size(56.dp), tint = if (ready) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                if (call != null && (talking || hearing)) lengthText((now - call.startedAt).coerceAtLeast(0).toInt()) else "Hold to talk",
                Modifier.padding(top = 20.dp, bottom = 12.dp), style = MaterialTheme.typography.titleMedium
            )
        }
    }
}
