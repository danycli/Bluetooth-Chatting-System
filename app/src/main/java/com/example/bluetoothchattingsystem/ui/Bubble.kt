package com.example.bluetoothchattingsystem.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.local.AttachmentEntity
import com.example.bluetoothchattingsystem.data.local.MediaState
import com.example.bluetoothchattingsystem.data.local.MessageKind
import com.example.bluetoothchattingsystem.data.local.MessageStatus
import com.example.bluetoothchattingsystem.data.local.MessageWithAttachment
import com.example.bluetoothchattingsystem.media.VoicePlayer
import com.example.bluetoothchattingsystem.media.VoiceRecorder

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Bubble(
    row: MessageWithAttachment, joinsOlder: Boolean, joinsNewer: Boolean, playing: VoicePlayer.State?,
    onLongPress: () -> Unit, onTap: () -> Unit, onSeek: (Float) -> Unit
) {
    val context = LocalContext.current
    val m = row.message
    val a = row.attachment
    val mine = m.outgoing
    val tones = MaterialTheme.tones
    val ink = if (mine) tones.onBubbleMine else MaterialTheme.colorScheme.onSurface
    val soft = ink.copy(alpha = 0.72f)
    val small = 6.dp
    val big = 20.dp
    val shape = if (mine) RoundedCornerShape(big, if (joinsOlder) small else big, if (joinsNewer) small else big, big)
    else RoundedCornerShape(if (joinsOlder) small else big, big, big, if (joinsNewer) small else big)
    val picture = m.kind == MessageKind.IMAGE && !m.deleted
    val haptic = LocalHapticFeedback.current

    Column(Modifier.fillMaxWidth().padding(top = if (joinsOlder) 2.dp else 8.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        Column(
            Modifier.widthIn(max = 300.dp).clip(shape).background(if (mine) tones.bubbleMine else tones.bubbleTheirs)
                .combinedClickable(
                    onClick = { if (!m.deleted) onTap() },
                    onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onLongPress() }, onLongClickLabel = "Message options"
                )
                .padding(if (picture) 4.dp else 0.dp)
        ) {
            val place = if (m.kind == MessageKind.TEXT) ChatRepository.geoOf(m.body) else null
            Box(if (picture) Modifier else Modifier.padding(start = 14.dp, end = 14.dp, top = 9.dp)) {
                when {
                    m.deleted -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Block, null, Modifier.size(16.dp), tint = soft)
                        Text("Message deleted", Modifier.padding(start = 6.dp), color = soft, fontStyle = FontStyle.Italic)
                    }
                    a != null && m.kind == MessageKind.IMAGE -> PhotoBody(a, mine)
                    a != null && m.kind == MessageKind.VOICE -> VoiceBody(a, mine, playing, ink, soft, onTap, onSeek)
                    a != null -> FileBody(a, mine, ink, soft)
                    place != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        MediaDot(Icons.Rounded.LocationOn, ink)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text("Location", style = MaterialTheme.typography.titleSmall, color = ink)
                            Text("Tap to open in maps", style = MaterialTheme.typography.bodySmall, color = soft)
                        }
                    }
                    else -> Text(m.body, style = MaterialTheme.typography.bodyLarge, color = ink)
                }
            }
            Row(
                Modifier.align(Alignment.End).padding(start = 14.dp, end = if (picture) 8.dp else 12.dp, top = if (picture) 4.dp else 1.dp, bottom = if (picture) 3.dp else 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (m.editedAt > 0 && !m.deleted) Text("Edited", Modifier.padding(end = 6.dp), style = MaterialTheme.typography.labelSmall, color = soft)
                Text(clockTime(context, m.sentAt), style = MaterialTheme.typography.labelSmall, color = soft)
                if (mine && !m.deleted) {
                    val seen = if (tones.dark) tones.inReach else Color(0xFF8CF5E1)
                    StatusIcon(m.status, soft, Modifier.padding(start = 4.dp).size(15.dp), seen)
                }
            }
        }
        if (mine && m.status == MessageStatus.FAILED && !m.deleted) Text(
            "Not delivered. Tap to try again.", Modifier.padding(top = 3.dp, end = 6.dp), style = MaterialTheme.typography.labelMedium, color = tones.live
        )
    }
}

@Composable
private fun MediaDot(icon: ImageVector, ink: Color, progress: Float? = null, description: String? = null) {
    Box(Modifier.size(42.dp).clip(CircleShape).background(ink.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        if (progress != null) CircularProgressIndicator(
            progress = { progress }, modifier = Modifier.fillMaxSize().padding(2.dp), color = ink, trackColor = Color.Transparent, strokeWidth = 2.5.dp
        )
        Icon(icon, description, tint = ink)
    }
}

private fun AttachmentEntity.progress() = if (size <= 0) 0f else (doneBytes.toFloat() / size).coerceIn(0f, 1f)

private fun AttachmentEntity.note(mine: Boolean): String = when (state) {
    MediaState.OFFERED -> if (mine) "${sizeText(size)}, not fetched yet" else "${sizeText(size)}, tap to download"
    MediaState.TRANSFERRING -> "${sizeText(doneBytes)} of ${sizeText(size)}"
    MediaState.READY -> if (size > 0) sizeText(size) else "Saved"
    MediaState.FAILED -> if (mine) "Could not be sent" else "Failed, tap to try again"
}

@Composable
private fun PhotoBody(a: AttachmentEntity, mine: Boolean) {
    val ready = mine || a.state == MediaState.READY
    val image by rememberPhoto(if (ready) a.path else null, 900)
    val shown = image
    val ratio = when {
        a.width > 0 && a.height > 0 -> a.width.toFloat() / a.height
        shown != null -> shown.width.toFloat() / shown.height
        else -> 1.2f
    }.coerceIn(0.6f, 1.8f)
    Box(
        Modifier.width(if (ratio < 1f) 220.dp else 288.dp).aspectRatio(ratio).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        if (shown != null) Image(shown, "Photo", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (a.state != MediaState.READY && !(mine && a.state == MediaState.OFFERED)) Row(
            Modifier.clip(CircleShape).background(Color(0xB3000000)).padding(start = 3.dp, end = 17.dp, top = 3.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            MediaDot(
                if (a.state == MediaState.TRANSFERRING && !mine) Icons.Rounded.Close else Icons.Rounded.Download, Color.White,
                if (a.state == MediaState.TRANSFERRING) a.progress() else null
            )
            Text(a.note(mine), Modifier.padding(start = 8.dp), color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun FileBody(a: AttachmentEntity, mine: Boolean, ink: Color, soft: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 2.dp)) {
        MediaDot(
            when {
                mine || a.state == MediaState.READY -> Icons.AutoMirrored.Rounded.InsertDriveFile
                a.state == MediaState.TRANSFERRING -> Icons.Rounded.Close
                else -> Icons.Rounded.Download
            }, ink, if (a.state == MediaState.TRANSFERRING) a.progress() else null
        )
        Column(Modifier.padding(start = 12.dp)) {
            Text(a.name, style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(a.note(mine), style = MaterialTheme.typography.bodySmall, color = soft)
        }
    }
}

@Composable
private fun VoiceBody(
    a: AttachmentEntity, mine: Boolean, playing: VoicePlayer.State?, ink: Color, soft: Color, onTap: () -> Unit, onSeek: (Float) -> Unit
) {
    val ready = mine || a.state == MediaState.READY
    Row(Modifier.width(250.dp).padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.clip(CircleShape).clickable(onClick = onTap)) {
            val (icon, label) = when {
                playing?.playing == true -> Icons.Rounded.Pause to "Pause voice note"
                ready -> Icons.Rounded.PlayArrow to "Play voice note"
                a.state == MediaState.TRANSFERRING -> Icons.Rounded.Close to "Stop the download"
                else -> Icons.Rounded.Download to "Download voice note"
            }
            MediaDot(icon, ink, if (a.state == MediaState.TRANSFERRING) a.progress() else null, label)
        }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            val fraction = playing?.let { if (it.durationMs > 0) it.positionMs.toFloat() / it.durationMs else 0f } ?: 0f
            Waveform(a.waveform, fraction, ink, Modifier.fillMaxWidth().height(28.dp).then(
                if (playing == null) Modifier else Modifier.pointerInput(Unit) { detectTapGestures { onSeek(it.x / size.width) } }
            ))
            Text(
                if (ready) lengthText(playing?.positionMs ?: a.durationMs) else a.note(mine),
                Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelSmall, color = soft
            )
        }
    }
}

@Composable
fun Waveform(levels: ByteArray, played: Float, ink: Color, modifier: Modifier) {
    val bars = if (levels.isEmpty()) ByteArray(VoiceRecorder.BARS) { 30 } else levels
    Canvas(modifier) {
        val step = size.width / bars.size
        val width = step * 0.55f
        bars.forEachIndexed { i, level ->
            val h = (size.height * level.toInt().coerceIn(0, 100) / 100f).coerceAtLeast(3.dp.toPx())
            drawRoundRect(
                ink.copy(alpha = if ((i + 0.5f) / bars.size > played) 0.45f else 1f),
                Offset(i * step, (size.height - h) / 2), Size(width, h), CornerRadius(width / 2)
            )
        }
    }
}
