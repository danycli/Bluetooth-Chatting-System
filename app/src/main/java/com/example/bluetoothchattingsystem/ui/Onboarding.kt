package com.example.bluetoothchattingsystem.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.bluetoothchattingsystem.BChatApplication
import com.example.bluetoothchattingsystem.ChatService
import com.example.bluetoothchattingsystem.R
import com.example.bluetoothchattingsystem.ble.BlePermissions
import com.example.bluetoothchattingsystem.data.ChatRepository

@Composable
fun Onboarding(repository: ChatRepository) {
    val app = LocalContext.current.applicationContext as BChatApplication
    var step by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf(repository.settings.now.name) }
    var avatar by rememberSaveable { mutableIntStateOf(repository.settings.now.avatarId) }
    BackHandler(step > 0) { step-- }

    fun finish() {
        repository.settings.setProfile(name, avatar)
        repository.settings.update { it.copy(onboarded = true) }
        repository.radio.refresh()
        ChatService.sync(app)
    }
    val allow = rememberPermission(BlePermissions.required + notificationPermission) { finish() }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        AnimatedContent(step, Modifier.widthIn(max = 480.dp), label = "step") { at ->
            when (at) {
                0 -> Page(
                    "Chat without internet", "Messages hop from phone to phone over Bluetooth, even where there's no signal.", "Get started", { step = 1 },
                    art = {
                        Box(Modifier.size(112.dp).clip(RoundedCornerShape(30.dp)).background(Brush.linearGradient(listOf(Color(0xFF0C524B), Color(0xFF042422)))), contentAlignment = Alignment.Center) {
                            Image(painterResource(R.drawable.logo), null, Modifier.size(78.dp))
                        }
                    }
                ) {
                    Point(Icons.Rounded.Bluetooth, "Finds people by itself", "Phones with B-Chat connect when they're close. There's nothing to pair.")
                    Point(Icons.Rounded.Share, "Goes further together", "Phones in between pass messages on, and carry them to people who are away.")
                    Point(Icons.Rounded.Lock, "Private", "Only you and the person you write to can read a chat. There's no account.")
                }
                1 -> Page("What should people call you?", "Phones nearby see this name and colour.", "Continue", { step = 2 }, enabled = name.isNotBlank()) {
                    ProfileFields(name, { name = it }, avatar, { avatar = it })
                }
                else -> Page(if (Build.VERSION.SDK_INT >= 33) "Two quick permissions" else "One quick permission", "Android will ask you next.", "Allow and start", allow, skip = ::finish) {
                    Point(
                        Icons.Rounded.Bluetooth, if (Build.VERSION.SDK_INT >= 31) "Nearby devices" else "Location",
                        if (Build.VERSION.SDK_INT >= 31) "Needed to find and connect to phones around you."
                        else "On this Android version, looking for Bluetooth devices counts as location access. B-Chat only uses your position when you share it."
                    )
                    if (Build.VERSION.SDK_INT >= 33) Point(Icons.Rounded.Notifications, "Notifications", "So you notice new messages while the app is closed.")
                }
            }
        }
    }
}

@Composable
private fun Page(
    title: String, text: String, action: String, onAction: () -> Unit, enabled: Boolean = true, skip: (() -> Unit)? = null,
    art: (@Composable () -> Unit)? = null, content: @Composable () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 48.dp, bottom = 16.dp)) {
            art?.let { Box(Modifier.padding(bottom = 32.dp)) { it() } }
            Text(title, style = MaterialTheme.typography.headlineLarge)
            Text(text, Modifier.padding(top = 10.dp, bottom = 32.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = Arrangement.spacedBy(22.dp)) { content() }
        }
        Button(onAction, Modifier.fillMaxWidth().height(56.dp), enabled = enabled) { Text(action, style = MaterialTheme.typography.titleMedium, color = Color.Unspecified) }
        if (skip != null) TextButton(skip, Modifier.fillMaxWidth().padding(top = 4.dp)) { Text("Not now", textAlign = TextAlign.Center) }
        Box(Modifier.height(16.dp))
    }
}

@Composable
private fun Point(icon: ImageVector, title: String, text: String) {
    Row {
        Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column(Modifier.padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
