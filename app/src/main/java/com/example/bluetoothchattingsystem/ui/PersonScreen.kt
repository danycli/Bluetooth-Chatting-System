package com.example.bluetoothchattingsystem.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.SettingsState
import com.example.bluetoothchattingsystem.mesh.PeerKeys
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.launch

@Composable
private fun rememberScanner(
    repository: ChatRepository, expected: String?, snackbar: SnackbarHostState, onFound: (ChatRepository.ScanResult.Verified) -> Unit
): () -> Unit {
    val scope = rememberCoroutineScope()
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents
        if (text != null) scope.launch {
            when (val r = repository.onScanned(text, expected)) {
                is ChatRepository.ScanResult.Verified -> onFound(r)
                ChatRepository.ScanResult.WrongPerson -> snackbar.showSnackbar("This code belongs to someone else. Don't trust this chat until the right code matches.")
                ChatRepository.ScanResult.NotACode -> snackbar.showSnackbar("That isn't a B-Chat code.")
                ChatRepository.ScanResult.Myself -> snackbar.showSnackbar("That's your own code. Scan the one on their phone.")
            }
        }
    }
    return {
        scan.launch(
            ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false).setOrientationLocked(false)
                .setPrompt("Point at the code on the other phone")
        )
    }
}

@Composable
private fun BackBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Text(title, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
fun PersonScreen(repository: ChatRepository, peerId: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val person by remember(peerId) { repository.person(peerId) }.collectAsStateWithLifecycle(null)
    val peers by repository.peers.collectAsStateWithLifecycle()
    var confirmBlock by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val p = person
    val scan = rememberScanner(repository, peerId, snackbar) { scope.launch { snackbar.showSnackbar("Verified. You're really talking to ${it.name}.") } }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            BackBar("Contact", onBack)
            if (p != null) {
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Avatar(p.name, p.avatarId, 96.dp, inReach = peerId in peers)
                    Text(p.name, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                    Text(
                        peers[peerId]?.let(::reachText) ?: lastSeen(p.lastSeen)?.let { "Out of range, seen $it" } ?: "Out of range",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val keys = remember(p.publicKey) { p.publicKey?.let { runCatching { PeerKeys.decode(it) }.getOrNull() } }
                if (keys != null) Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(20.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Verified, null, tint = if (p.isVerified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                        Text(if (p.isVerified) "Verified" else "Not verified yet", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        if (p.isVerified) "You compared codes with ${p.name}, so nobody can pretend to be them here."
                        else "Anyone can use any name. Scan the code on their phone to be sure this is really ${p.name}.",
                        Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!p.isVerified) Button(scan) {
                            Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(18.dp))
                            Text("Scan their code", Modifier.padding(start = 8.dp))
                        }
                        TextButton({ scope.launch { repository.setVerified(peerId, !p.isVerified) } }) { Text(if (p.isVerified) "Remove" else "Numbers match") }
                    }
                    Text("Their safety number", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(keys.safetyNumber, style = MaterialTheme.typography.bodyMedium.merge(MonoNumber))
                }
                Column(Modifier.padding(top = 12.dp)) {
                    SheetAction(if (p.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder, if (p.isFavorite) "Remove from favourites" else "Add to favourites") {
                        scope.launch { repository.setFavorite(peerId, !p.isFavorite) }
                    }
                    SheetAction(Icons.Rounded.DeleteOutline, "Delete all messages", true) { confirmClear = true }
                    SheetAction(Icons.Rounded.Block, if (p.isBlocked) "Unblock ${p.name}" else "Block ${p.name}", !p.isBlocked) {
                        if (p.isBlocked) scope.launch { repository.setBlocked(peerId, false) } else confirmBlock = true
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
    if (confirmBlock && p != null) ConfirmDialog(
        "Block ${p.name}?", "Their messages, posts and voice no longer reach you. They aren't told.", "Block",
        { scope.launch { repository.setBlocked(peerId, true) } }
    ) { confirmBlock = false }
    if (confirmClear && p != null) ConfirmDialog(
        "Delete all messages?", "The chat and its files are removed from this phone. ${p.name} keeps their copy.", "Delete",
        { scope.launch { repository.clearThread(peerId) } }
    ) { confirmClear = false }
}

@Composable
fun MyCodeScreen(repository: ChatRepository, settings: SettingsState, onBack: () -> Unit, onChat: (String) -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val scan = rememberScanner(repository, null, snackbar) { onChat(it.peerId) }
    val code = remember { qr(repository.myCode).asImageBitmap() }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally
        ) {
            BackBar("My code", onBack)
            Column(
                Modifier.padding(24.dp).clip(RoundedCornerShape(28.dp)).background(Color.White).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Image(code, "Your code, for another phone to scan", Modifier.size(248.dp), filterQuality = FilterQuality.None)
                Text(settings.name, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge, color = Color(0xFF0C1F1C))
                Text(
                    repository.identity.keys.safetyNumber, Modifier.padding(top = 4.dp).width(248.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall.merge(MonoNumber), color = Color(0xFF50625E)
                )
            }
            Text(
                "When someone scans this, their phone knows it is really you. Scan theirs too, and both sides are sure.",
                Modifier.padding(horizontal = 36.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(scan, Modifier.padding(24.dp)) {
                Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(20.dp))
                Text("Scan someone's code", Modifier.padding(start = 10.dp))
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

private fun qr(text: String): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
    val pixels = IntArray(matrix.width * matrix.height) { i -> if (matrix[i % matrix.width, i / matrix.width]) 0xFF06302C.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}
