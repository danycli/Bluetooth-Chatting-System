package com.example.bluetoothchattingsystem.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
import android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
import android.provider.Settings.EXTRA_APP_PACKAGE
import android.provider.Settings.EXTRA_CHANNEL_ID
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bluetoothchattingsystem.BChatApplication
import com.example.bluetoothchattingsystem.ChatService
import com.example.bluetoothchattingsystem.bridge.BridgeState
import com.example.bluetoothchattingsystem.bridge.TorState
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.Notifier
import com.example.bluetoothchattingsystem.ble.has
import androidx.core.app.NotificationManagerCompat
import com.example.bluetoothchattingsystem.data.SettingsState
import com.example.bluetoothchattingsystem.data.ThemeMode
import com.example.bluetoothchattingsystem.data.update.AppUpdateInfo
import com.example.bluetoothchattingsystem.data.update.AppUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MB = 1024L * 1024
private val DownloadLimits = listOf(0L to "Never", MB to "Up to 1 MB", 5 * MB to "Up to 5 MB", 25 * MB to "Up to 25 MB", Long.MAX_VALUE to "Any size")

@Composable
fun SettingsScreen(repository: ChatRepository, settings: SettingsState, snackbar: SnackbarHostState, onMyCode: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as BChatApplication
    val scope = rememberCoroutineScope()
    val stats by repository.engine.stats.collectAsStateWithLifecycle()
    val bridge by repository.bridge.state.collectAsStateWithLifecycle()
    val tor by repository.tor.state.collectAsStateWithLifecycle()
    val known by repository.known.collectAsStateWithLifecycle(emptyList())
    val blocked = known.filter { it.isBlocked }
    var showBlocked by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var limits by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var erasing by remember { mutableStateOf(false) }
    var askBridge by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf<AppUpdateInfo?>(null) }
    val crashes = remember { context.getSharedPreferences("crash_prefs", Context.MODE_PRIVATE) }
    var crash by remember { mutableStateOf(crashes.getString("last_crash", null)) }
    var restricted by remember { mutableStateOf(false) }
    var mayNotify by remember { mutableStateOf(true) }
    var mayUseWifi by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        restricted = !(context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)
        mayNotify = NotificationManagerCompat.from(context).areNotificationsEnabled()
        mayUseWifi = wifiPermission.all { context.has(it) }
        onPauseOrDispose { }
    }
    fun set(change: (SettingsState) -> SettingsState) = repository.settings.update(change)
    val allowNotifications = rememberPermission(notificationPermission) { ok -> set { it.copy(notifications = ok) } }
    val allowWifi = rememberPermission(wifiPermission) { mayUseWifi = wifiPermission.all { context.has(it) } }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        LargeTitle("You") { IconButton(onMyCode) { Icon(Icons.Rounded.QrCode, "My code") } }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
                .clickable(onClickLabel = "Edit profile") { editing = true }.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Avatar(settings.name, settings.avatarId, 64.dp)
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(settings.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Shown to phones nearby", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Rounded.Edit, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionLabel("Appearance")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            listOf(ThemeMode.SYSTEM to "Automatic", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark").forEachIndexed { i, (mode, label) ->
                SegmentedButton(settings.theme == mode, { set { it.copy(theme = mode) } }, SegmentedButtonDefaults.itemShape(i, 3)) { Text(label) }
            }
        }

        SectionLabel("Messages")
        Toggle("Notifications", "When a message arrives and the chat isn't open", settings.notifications && mayNotify) { on ->
            when {
                !on || mayNotify -> set { it.copy(notifications = on) }
                notificationPermission.any { !context.has(it) } -> allowNotifications()
                // Switched off in Android's own settings, so that is where it has to be switched on.
                else -> { set { it.copy(notifications = true) }; context.openAppSettings() }
            }
        }
        if (settings.notifications && Build.VERSION.SDK_INT >= 26) Item("Notification sound", "Change the sound or vibration in Android's settings") {
            val channel = Intent(ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(EXTRA_APP_PACKAGE, context.packageName).putExtra(EXTRA_CHANNEL_ID, Notifier.MESSAGES)
            runCatching { context.startActivity(channel) }.onFailure { context.openAppSettings() }
        }
        Toggle("Sounds in chats", "A short tone when you send or receive in an open chat", settings.sounds) { on -> set { it.copy(sounds = on) } }
        Toggle("Read receipts", "Let people see when you've read their messages", settings.readReceipts) { on -> set { it.copy(readReceipts = on) } }
        Item("Download files automatically", DownloadLimits.firstOrNull { it.first == settings.autoDownloadBytes }?.second ?: sizeText(settings.autoDownloadBytes)) { limits = true }
        // Blocked people are hidden everywhere else, so this is the way back.
        if (blocked.isNotEmpty()) Item("Blocked people", if (blocked.size == 1) blocked[0].name else "${blocked.size} people") { showBlocked = true }

        SectionLabel("Connection")
        Toggle("Stay reachable in the background", "Receive messages and pass on other people's while the app is closed", settings.background) { on ->
            set { it.copy(background = on) }
            ChatService.sync(app)
        }
        if (settings.background && restricted) Item("Battery saving may stop B-Chat", "Tap to exempt it in Android's settings") {
            runCatching { context.startActivity(Intent(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }.onFailure { context.openAppSettings() }
        }
        Toggle("Wi-Fi for large files", "Phones connect directly to each other, without a router. Bluetooth is used if that fails.", settings.fastWifi) { on ->
            set { it.copy(fastWifi = on) }
            if (on && !mayUseWifi) allowWifi()
        }
        if (settings.fastWifi && !mayUseWifi) Item(
            "Direct Wi-Fi needs your permission",
            if (Build.VERSION.SDK_INT >= 33) "Tap to allow nearby devices. Until then large files use Bluetooth or a shared Wi-Fi network."
            else "Tap to allow precise location, which this Android version asks for. Until then large files use Bluetooth or a shared Wi-Fi network."
        ) { allowWifi() }
        Toggle(
            "Internet bridge",
            when {
                !settings.bridge -> "Reach people who are far away through a public relay"
                bridge == BridgeState.ONLINE -> "Connected to the relay"
                settings.tor && tor == TorState.STARTING -> "Waiting for Tor"
                settings.tor && tor == TorState.FAILED -> "Tor could not start, so nothing is sent"
                else -> "Connecting to the relay"
            }, settings.bridge
        ) { on -> if (on) askBridge = true else set { it.copy(bridge = false) } }
        if (settings.bridge) Toggle(
            "Hide my address with Tor",
            when (tor) {
                TorState.OFF -> "The relay can't see your internet address. Slower."
                TorState.STARTING -> "Starting. The first time can take a minute."
                TorState.READY -> "Ready"
                TorState.FAILED -> "Tor could not start. Switch it off and on to try again."
            }, settings.tor
        ) { on -> set { it.copy(tor = on) } }

        SectionLabel("App")
        Toggle("Practice mode", "Adds two made-up people so you can try everything alone. Bluetooth pauses meanwhile.", settings.demo) { on ->
            set { it.copy(demo = on) }
            ChatService.sync(app)
        }
        if (remember { AppUpdateManager.updatesByStore(context) }) Item("Version", remember { AppUpdateManager(context).getInstalledVersionName() })
        else {
            Toggle("Look for updates daily", "Asks GitHub for the latest version", settings.updates) { on ->
                set { it.copy(updates = on) }
                app.scheduleUpdateChecks(on)
            }
            Item("Check for updates now", if (checking) "Checking" else "Installed: ${remember { AppUpdateManager(context).getInstalledVersionName() }}") {
                if (!checking) scope.launch {
                    checking = true
                    update = AppUpdateManager(context).checkForUpdates(force = true)
                    checking = false
                    if (update == null) snackbar.showSnackbar("Couldn't find a newer version.")
                }
            }
        }
        Item("Privacy policy", "What stays on your phone, and what doesn't") {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://danycli.github.io/Bluetooth-Chatting-System/privacy.html"))) }
        }

        SectionLabel("Mesh")
        Item(
            when (stats.links) { 0 -> "No direct connections"; 1 -> "1 direct connection"; else -> "${stats.links} direct connections" },
            "${stats.waiting} of your messages waiting, ${stats.carried} carried for others, ${stats.relayed} passed on"
        )
        crash?.let { text ->
            Item("Share the last crash report", "B-Chat closed unexpectedly. The report holds no messages.") {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "B-Chat crash report").putExtra(Intent.EXTRA_TEXT, text)
                context.startActivity(Intent.createChooser(send, "Share crash report"))
            }
            Item("Discard the crash report", null) {
                crashes.edit { clear() }
                crash = null
            }
        }

        SectionLabel("Your data")
        Item("Delete all chats", "Contacts and settings stay", danger = true) { clearing = true }
        Item("Erase everything", "Also removes your identity, so to others you become a new person", danger = true) { erasing = true }
    }

    if (editing) ProfileDialog(settings.name, settings.avatarId, onDismiss = { editing = false }) { name, avatar -> repository.settings.setProfile(name, avatar) }
    if (showBlocked && blocked.isNotEmpty()) AlertDialog(
        onDismissRequest = { showBlocked = false }, title = { Text("Blocked people") }, confirmButton = { TextButton({ showBlocked = false }) { Text("Close") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                blocked.forEach { person ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(person.name, person.avatarId, 40.dp)
                        Text(person.name, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton({ scope.launch { repository.setBlocked(person.peerId, false) } }) { Text("Unblock") }
                    }
                }
            }
        }
    )
    if (limits) AlertDialog(
        onDismissRequest = { limits = false }, title = { Text("Download automatically") }, confirmButton = { TextButton({ limits = false }) { Text("Close") } },
        text = {
            Column {
                Text("Only from favourites, verified people and people you've written to. Other files wait for a tap.", Modifier.padding(bottom = 8.dp))
                DownloadLimits.forEach { (bytes, label) ->
                    Row(
                        Modifier.fillMaxWidth().selectable(settings.autoDownloadBytes == bytes, role = Role.RadioButton) { set { it.copy(autoDownloadBytes = bytes) }; limits = false }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(settings.autoDownloadBytes == bytes, null)
                        Text(label, Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    )
    if (askBridge) AlertDialog(
        onDismissRequest = { askBridge = false }, title = { Text("Use the internet bridge?") },
        text = {
            Text(
                "Messages for people out of range go through a public relay (broker.hivemq.com). They stay encrypted, so the relay can't read them. " +
                    "It can see your internet address and when you send, unless you use Tor. Someone who already has your code could tell which mailbox there is yours. Posts in My area are readable by anyone."
            )
        },
        confirmButton = {
            TextButton({ askBridge = false; set { it.copy(bridge = true, tor = true) } }) { Text("Turn on with Tor") }
            TextButton({ askBridge = false; set { it.copy(bridge = true, tor = false) } }) { Text("Turn on") }
        },
        dismissButton = { TextButton({ askBridge = false }) { Text("Cancel") } }
    )
    update?.let { info ->
        AlertDialog(
            onDismissRequest = { update = null }, title = { Text("Version ${info.versionName} is available") },
            text = { Text(info.releaseNotes.ifBlank { "Open the download page to install it." }.take(1200), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton({
                    update = null
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl))) }
                }) { Text("Open download page") }
            },
            dismissButton = { TextButton({ update = null }) { Text("Later") } }
        )
    }
    if (clearing) ConfirmDialog(
        "Delete all chats?", "Every message and file is removed from this phone. This can't be undone.", "Delete",
        { scope.launch { repository.clearAllThreads(); snackbar.showSnackbar("All chats deleted") } }
    ) { clearing = false }
    if (erasing) ConfirmDialog(
        "Erase everything?", "Chats, contacts, settings and your identity are removed, and the app starts over. People who verified you have to do it again. This can't be undone.", "Erase",
        {
            scope.launch {
                // Once begun it has to finish, also when the app is closed or this screen goes away.
                withContext(NonCancellable + Dispatchers.IO) {
                    app.stopService(Intent(app, ChatService::class.java))
                    repository.eraseEverything()
                    app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
                        app.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                    }
                    Runtime.getRuntime().exit(0)
                }
            }
        }
    ) { erasing = false }
}

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, null)
    }
}

@Composable
private fun Item(title: String, detail: String?, danger: Boolean = false, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ProfileDialog(name: String, avatarId: Int, onDismiss: () -> Unit, onSave: (String, Int) -> Unit) {
    var newName by remember { mutableStateOf(name) }
    var newAvatar by remember { mutableIntStateOf(avatarId) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Your profile") },
        text = { ProfileFields(newName, { newName = it }, newAvatar, { newAvatar = it }) },
        confirmButton = { TextButton({ onSave(newName, newAvatar); onDismiss() }, enabled = newName.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileFields(name: String, onName: (String) -> Unit, avatarId: Int, onAvatar: (Int) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Avatar(name, avatarId, 88.dp)
        OutlinedTextField(
            name, { onName(it.take(32)) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words)
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 5) {
            AvatarColors.forEachIndexed { i, color ->
                val chosen = i == Math.floorMod(avatarId - 1, AvatarColors.size)
                Box(
                    Modifier.size(48.dp).clip(CircleShape).selectable(chosen, role = Role.RadioButton) { onAvatar(i + 1) }.semantics { contentDescription = "Colour ${i + 1}" }
                        .then(if (chosen) Modifier.border(2.dp, color, CircleShape) else Modifier).padding(5.dp).clip(CircleShape).background(color),
                    contentAlignment = Alignment.Center
                ) { if (chosen) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = Color.White) }
            }
        }
    }
}
