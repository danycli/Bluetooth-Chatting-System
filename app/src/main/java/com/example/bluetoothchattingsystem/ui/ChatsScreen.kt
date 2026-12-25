package com.example.bluetoothchattingsystem.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.SettingsState
import com.example.bluetoothchattingsystem.data.local.ChatRow
import com.example.bluetoothchattingsystem.data.local.MessageStatus
import com.example.bluetoothchattingsystem.mesh.MeshPeer
import kotlinx.coroutines.launch

@Composable
fun ChatsScreen(
    repository: ChatRepository, settings: SettingsState, snackbar: SnackbarHostState, onOpen: (String) -> Unit, onFind: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val chats by repository.chats.collectAsStateWithLifecycle(null)
    val peers by repository.peers.collectAsStateWithLifecycle()
    val known by repository.known.collectAsStateWithLifecycle(emptyList())
    val radio by repository.radio.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<ChatRow?>(null) }
    val needle = query.orEmpty().trim()
    val shown = chats?.filter { needle.isEmpty() || it.peer.name.contains(needle, true) || it.lastBody.contains(needle, true) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (query == null) LargeTitle("Chats") {
            if (!chats.isNullOrEmpty()) IconButton({ query = "" }) { Icon(Icons.Rounded.Search, "Search chats") }
        } else SearchField(query!!, { query = it }) { query = null }
        RadioNotice(radio, settings.demo)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            val reachable = peers.values.filter { p -> known.none { it.peerId == p.peerId && it.isBlocked } }.sortedBy { it.hops }
            if (reachable.isNotEmpty() && query == null) item(key = "reach") { InReach(reachable, onOpen) }
            when {
                shown == null -> Unit
                chats!!.isEmpty() -> item(key = "empty") {
                    if (reachable.isEmpty()) EmptyState(
                        Icons.Rounded.Forum, "No chats yet",
                        "Messages go from phone to phone over Bluetooth. You don't need internet, a SIM card or an account."
                    ) { Button(onFind) { Text("Find people nearby") } }
                    else EmptyState(Icons.Rounded.Forum, "Say hello", "These people are in reach right now. Tap someone to start a chat.")
                }
                shown.isEmpty() -> item(key = "none") { EmptyState(Icons.Rounded.Search, "Nothing found", "No chat matches \"$needle\".") }
                else -> items(shown, key = { it.peer.peerId }) { row ->
                    ChatItem(
                        row, peers[row.peer.peerId], Modifier.animateItem(), onOpen = { onOpen(row.peer.peerId) },
                        onPin = { scope.launch { repository.setPinned(row.peer.peerId, !row.peer.isPinned) } }, onDelete = { deleting = row }
                    )
                }
            }
        }
    }
    deleting?.let { row ->
        ConfirmDialog(
            "Delete this chat?", "All messages and files with ${row.peer.name} are removed from this phone. They keep their copy.", "Delete",
            onConfirm = { scope.launch { repository.clearThread(row.peer.peerId); snackbar.showSnackbar("Chat deleted") } }
        ) { deleting = null }
    }
}

@Composable
private fun InReach(peers: List<MeshPeer>, onOpen: (String) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items(peers, key = { it.peerId }) { peer ->
            Column(
                Modifier.width(72.dp).clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "Open chat") { onOpen(peer.peerId) }.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Avatar(peer.profile.name, peer.profile.avatarId, 52.dp, inReach = true)
                Text(
                    peer.profile.name.substringBefore(' '), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatItem(row: ChatRow, peer: MeshPeer?, modifier: Modifier, onOpen: () -> Unit, onPin: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val unread = row.unread > 0
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = { menu = true }, onLongClickLabel = "More")
            .padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(row.peer.name, row.peer.avatarId, 54.dp, inReach = peer != null)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.peer.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text(
                    listTime(context, row.lastAt), style = MaterialTheme.typography.labelMedium,
                    color = if (unread) MaterialTheme.colorScheme.primary else muted
                )
            }
            Spacer(Modifier.size(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.lastOutgoing && !row.lastDeleted) {
                    StatusIcon(row.lastStatus, muted, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    if (row.lastDeleted) "Message deleted" else ChatRepository.preview(row.lastKind, row.lastBody).replace('\n', ' '),
                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (unread) MaterialTheme.colorScheme.onSurface else muted, fontWeight = if (unread) FontWeight.Medium else FontWeight.Normal
                )
                if (row.peer.isPinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.padding(start = 6.dp).size(16.dp), tint = muted)
                UnreadBadge(row.unread, Modifier.padding(start = 8.dp))
            }
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(if (row.peer.isPinned) "Unpin" else "Pin to top") }, { menu = false; onPin() }, leadingIcon = { Icon(Icons.Rounded.PushPin, null) })
            DropdownMenuItem({ Text("Delete chat") }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) })
        }
    }
}

@Composable
fun StatusIcon(status: MessageStatus, tint: Color, modifier: Modifier = Modifier, seen: Color = MaterialTheme.tones.inReach) {
    when (status) {
        MessageStatus.WAITING -> Icon(Icons.Rounded.Schedule, "Waiting", modifier, tint)
        MessageStatus.DELIVERED -> Icon(Icons.Rounded.Done, "Delivered", modifier, tint)
        MessageStatus.READ -> Icon(Icons.Rounded.DoneAll, "Read", modifier, seen)
        MessageStatus.FAILED -> Icon(Icons.Rounded.ErrorOutline, "Not delivered", modifier, MaterialTheme.tones.live)
        MessageStatus.RECEIVED -> Unit
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onClose)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        value, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus),
        placeholder = { Text("Search chats") }, singleLine = true, shape = CircleShape,
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { IconButton(onClose) { Icon(Icons.Rounded.Close, "Close search") } },
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    )
}
