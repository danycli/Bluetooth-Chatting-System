package com.example.bluetoothchattingsystem.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bluetoothchattingsystem.mesh.MeshPeer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The colours a person can pick. White initials are readable on every one of them. */
val AvatarColors = listOf(
    Color(0xFF0A7C73), Color(0xFF2563B8), Color(0xFF7A4BC2), Color(0xFFB8397A), Color(0xFFB4481C),
    Color(0xFF8A6100), Color(0xFF4C7A1E), Color(0xFF1B7894), Color(0xFF5B63C4), Color(0xFF6B5D53)
)

fun initialsOf(name: String): String {
    val words = name.trim().split(' ').filter { w -> w.any { it.isLetterOrDigit() } }
    fun first(word: String): String {
        val at = word.indexOfFirst { it.isLetterOrDigit() }
        return word.substring(at, word.offsetByCodePoints(at, 1))
    }
    return when (words.size) {
        0 -> "?"
        1 -> first(words[0])
        else -> first(words[0]) + first(words[1])
    }.uppercase(Locale.getDefault())
}

@Composable
fun Avatar(name: String, avatarId: Int, size: Dp, modifier: Modifier = Modifier, inReach: Boolean = false) {
    val color = AvatarColors[Math.floorMod(avatarId - 1, AvatarColors.size)]
    // The name is always written next to it, so a screen reader need not spell the initials.
    Box(modifier.size(size).clearAndSetSemantics { }) {
        Box(
            Modifier.size(size).clip(CircleShape).background(Brush.verticalGradient(listOf(color.lighter(), color))),
            contentAlignment = Alignment.Center
        ) {
            Text(initialsOf(name), color = Color.White, fontSize = (size.value * 0.38f).sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        if (inReach) Box(
            Modifier.align(Alignment.BottomEnd).offset(1.dp, 1.dp).size(size * 0.3f).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface).padding(2.dp).clip(CircleShape).background(MaterialTheme.tones.inReach)
        )
    }
}

private fun Color.lighter() = Color(red + (1 - red) * 0.14f, green + (1 - green) * 0.14f, blue + (1 - blue) * 0.14f)

@Composable
fun LargeTitle(text: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f).semantics { heading() })
        actions()
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.size(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.size(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.size(16.dp))
        action()
    }
}

/** Something needs the person's attention before the app can work. */
@Composable
fun Notice(icon: ImageVector, text: String, actionLabel: String?, modifier: Modifier = Modifier, onAction: () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.tones.waitingSoft).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, null, tint = MaterialTheme.tones.waiting)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        if (actionLabel != null) TextButton(onAction, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.tones.waiting)) {
            Text(actionLabel)
        }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton({ onDismiss(); onConfirm() }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(confirm) }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun UnreadBadge(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    Box(
        modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primary).heightIn(min = 22.dp).padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(if (count > 99) "99+" else "$count", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

fun reachText(peer: MeshPeer?): String = when {
    peer == null -> "Out of range"
    peer.hops <= 1 -> "In range"
    peer.hops == 2 -> "In reach through 1 phone"
    else -> "In reach through ${peer.hops - 1} phones"
}

fun clockTime(context: Context, at: Long): String = DateFormat.getTimeFormat(context).format(Date(at))

fun listTime(context: Context, at: Long): String = when (daysAgo(at)) {
    0 -> clockTime(context, at)
    1 -> "Yesterday"
    in 2..6 -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY)
    else -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE)
}

fun dayTitle(context: Context, at: Long): String = when (daysAgo(at)) {
    0 -> "Today"
    1 -> "Yesterday"
    in 2..6 -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_WEEKDAY)
    else -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)
}

fun lastSeen(at: Long, now: Long = System.currentTimeMillis()): String? = when {
    at <= 0 -> null
    now - at < DateUtils.MINUTE_IN_MILLIS -> "just now"
    else -> DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS).toString()
}

private fun midnight(at: Long) = Calendar.getInstance().apply {
    timeInMillis = at
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** Calendar days, rounded so that a day with a clock change still counts as one. */
fun daysAgo(at: Long, now: Long = System.currentTimeMillis()): Int = Math.round((midnight(now) - midnight(at)) / 86_400_000.0).toInt()

fun sizeText(bytes: Long): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 1_000_000 -> "${bytes / 1_000} KB"
    else -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0)
}

fun lengthText(ms: Int): String = String.format(Locale.getDefault(), "%d:%02d", ms / 60_000, ms / 1_000 % 60)

private val photos = object : LruCache<String, ImageBitmap>(24 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4 / 1024
}

/** Decodes off the main thread and no larger than needed. */
@Composable
fun rememberPhoto(path: String?, maxPx: Int): State<ImageBitmap?> {
    val key = "$path@$maxPx"
    return produceState(if (path == null) null else photos.get(key), key) {
        if (path == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        }?.also { photos.put(key, it) }
    }
}
