package com.example.bluetoothchattingsystem.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bluetoothchattingsystem.ble.NearbyDevice
import com.example.bluetoothchattingsystem.ble.RadioState
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.SettingsState
import com.example.bluetoothchattingsystem.data.local.PeerEntity
import com.example.bluetoothchattingsystem.mesh.MeshPeer
import kotlinx.coroutines.launch

/** Joins what the mesh knows (who is reachable) with what the radio hears (how close they are). */
fun radarDots(peers: Map<String, MeshPeer>, heard: Map<String, NearbyDevice>): List<RadarDot> {
    val linked = peers.values.map { p ->
        val distance = heard[p.peerId]?.distance
        RadarDot(
            p.peerId, p.profile.name, p.profile.avatarId, if (p.hops > 1) 2f else distance ?: 0.5f, true,
            if (p.hops > 1) reachText(p) else if (distance == null) "In range" else closeness(distance)
        )
    }
    val connecting = heard.values.filter { it.beacon != null && it.beacon.peerId !in peers }.map { d ->
        RadarDot(d.beacon!!.peerId, d.beacon.profile.name, d.beacon.profile.avatarId, d.distance, false, "Connecting")
    }
    return (linked + connecting).sortedWith(compareBy({ !it.linked }, { it.distance }, { it.name }))
}

private fun closeness(distance: Float) = when {
    distance < 0.3f -> "In range, very close"
    distance < 0.65f -> "In range"
    else -> "In range, weak signal"
}

@Composable
fun NearbyScreen(repository: ChatRepository, settings: SettingsState, snackbar: SnackbarHostState, onOpen: (String) -> Unit, onMyCode: () -> Unit) {
    val scope = rememberCoroutineScope()
    val peers by repository.peers.collectAsStateWithLifecycle()
    val heard by repository.radio.nearby.collectAsStateWithLifecycle()
    val radio by repository.radio.state.collectAsStateWithLifecycle()
    val known by repository.known.collectAsStateWithLifecycle(emptyList())
    val blocked = remember(known) { known.filter { it.isBlocked }.mapTo(HashSet()) { it.peerId } }
    val dots = remember(peers, heard, blocked) { radarDots(peers, heard).filter { it.id !in blocked } }
    val away = known.filter { p -> p.publicKey != null && !p.isBlocked && (p.isFavorite || p.isVerified) && dots.none { it.id == p.peerId } }
    val scanning = settings.demo || radio == RadioState.ON

    fun tap(dot: RadarDot) {
        if (dot.linked) onOpen(dot.id) else scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar("Still connecting to ${dot.name}. This usually takes a few seconds.")
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        LargeTitle("Nearby") { IconButton(onMyCode) { Icon(Icons.Rounded.QrCode, "My code and scanner") } }
        RadioNotice(radio, settings.demo)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            item {
                Radar(dots, settings.name to settings.avatarId, scanning, Modifier.fillMaxWidth().widthIn(max = 420.dp).padding(horizontal = 24.dp), ::tap)
            }
            if (dots.isEmpty()) item {
                Text(
                    if (scanning) "Nobody yet. Ask someone close by to open B-Chat; phones find each other on their own."
                    else "The search starts once Bluetooth is ready.",
                    Modifier.padding(horizontal = 40.dp, vertical = 16.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(dots, key = { it.id }) { dot -> PersonRow(dot.name, dot.avatarId, dot.label, dot.linked, known.firstOrNull { it.peerId == dot.id }) { tap(dot) } }
            if (away.isNotEmpty()) {
                item { SectionLabel("Out of range", Modifier.fillMaxWidth()) }
                items(away, key = { "away-" + it.peerId }) { p ->
                    PersonRow(p.name, p.avatarId, lastSeen(p.lastSeen)?.let { "Last seen $it" } ?: "Not met yet", false, p) { onOpen(p.peerId) }
                }
            }
        }
    }
}

@Composable
private fun PersonRow(name: String, avatarId: Int, detail: String, inReach: Boolean, person: PeerEntity?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(name, avatarId, 46.dp, inReach = inReach)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (person?.isVerified == true) Icon(Icons.Rounded.Verified, "Verified", tint = MaterialTheme.colorScheme.primary)
        if (person?.isFavorite == true) Icon(Icons.Rounded.Star, "Favourite", Modifier.padding(start = 8.dp), tint = MaterialTheme.tones.waiting)
    }
}
