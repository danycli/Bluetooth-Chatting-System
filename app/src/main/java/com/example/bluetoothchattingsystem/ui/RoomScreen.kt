package com.example.bluetoothchattingsystem.ui

import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.SettingsState
import com.example.bluetoothchattingsystem.data.local.RoomPostEntity
import com.example.bluetoothchattingsystem.util.GeohashUtil
import com.example.bluetoothchattingsystem.util.Locator
import kotlinx.coroutines.launch

/** Open conversation with everyone in reach, or with a wider area over the bridge. */
@Composable
fun RoomScreen(repository: ChatRepository, settings: SettingsState, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wide by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    var locating by remember { mutableStateOf(false) }
    val area by repository.area.collectAsStateWithLifecycle()
    val peers by repository.peers.collectAsStateWithLifecycle()
    val radio by repository.radio.state.collectAsStateWithLifecycle()
    val room = if (wide) area else ""
    val posts by remember(room) { repository.posts(room) }.collectAsStateWithLifecycle(emptyList())
    val people by repository.known.collectAsStateWithLifecycle(emptyList())
    val blocked = remember(people) { people.filter { it.isBlocked }.mapTo(HashSet()) { it.peerId } }
    val verified = remember(people) { people.filter { it.isVerified }.mapTo(HashSet()) { it.peerId } }
    val shown = posts.filter { it.authorId !in blocked }
    val list = rememberLazyListState()
    LaunchedEffect(shown.firstOrNull()?.id) { if (list.firstVisibleItemIndex <= 2) list.animateScrollToItem(0) }

    val join = rememberPermission(listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) {
        scope.launch {
            if (!Locator.allowed(context)) return@launch
            locating = true
            val here = Locator.current(context)
            locating = false
            // Five characters is a square of about five kilometres: a neighbourhood, not an address.
            if (here != null) repository.joinArea(GeohashUtil.encode(here.latitude, here.longitude, 5))
            else snackbar.showSnackbar("Your location could not be found. Check that Location is on.")
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        LargeTitle("Around")
        RadioNotice(radio, settings.demo)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
            SegmentedButton(!wide, { wide = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("In reach") }
            SegmentedButton(wide, { wide = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("My area") }
        }
        Text(
            when {
                !wide && peers.isEmpty() -> "Nobody is in reach yet. Posts are signed, but anyone can read them."
                !wide -> "${if (peers.size == 1) "1 person" else "${peers.size} people"} in reach. Anyone can read this."
                area.isEmpty() -> "Talk with people a few kilometres around you."
                settings.bridge -> "About 5 km around you, over the internet bridge. Anyone can read this."
                else -> "Without the internet bridge this only reaches phones nearby."
            },
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (wide && area.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                EmptyState(
                    Icons.Rounded.LocationOn, "Join your area",
                    "Your position is rounded to a square of about 5 km before it is used. The exact spot never leaves this phone."
                ) { if (locating) CircularProgressIndicator() else Button(join) { Text("Use my location") } }
            }
            return@Column
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), list, reverseLayout = true, contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(shown, key = { it.id }) { Post(it, it.authorId in verified) }
            if (shown.isEmpty()) item {
                EmptyState(Icons.Rounded.Campaign, "It's quiet here", "Ask a question or share news. Everyone in reach sees it, and phones pass it on.")
            }
        }
        Composer(draft, { draft = it }, "Post to everyone", onSend = {
            val text = draft
            draft = ""
            scope.launch { repository.post(room, text) }
        })
    }
}

@Composable
private fun Post(post: RoomPostEntity, verified: Boolean) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (post.mine) Arrangement.End else Arrangement.Start) {
        if (!post.mine) {
            Avatar(post.name, post.avatarId, 36.dp)
            Spacer(Modifier.width(8.dp))
        }
        val tones = MaterialTheme.tones
        Column(
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp)).background(if (post.mine) tones.bubbleMine else tones.bubbleTheirs)
                .padding(horizontal = 14.dp, vertical = 9.dp)
        ) {
            val ink = if (post.mine) tones.onBubbleMine else MaterialTheme.colorScheme.onSurface
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!post.mine) Text(post.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f, fill = false), maxLines = 1)
                // Names are free to choose, so this is what tells a friend from someone using their name.
                if (verified) Icon(Icons.Rounded.Verified, "Verified", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Text(listTime(context, post.at), style = MaterialTheme.typography.labelSmall, color = ink.copy(alpha = 0.7f))
            }
            Text(post.text, style = MaterialTheme.typography.bodyLarge, color = ink)
        }
    }
}
