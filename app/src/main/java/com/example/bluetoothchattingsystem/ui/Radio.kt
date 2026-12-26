package com.example.bluetoothchattingsystem.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.example.bluetoothchattingsystem.BChatApplication
import com.example.bluetoothchattingsystem.ChatService
import com.example.bluetoothchattingsystem.ble.BlePermissions
import com.example.bluetoothchattingsystem.ble.RadioState
import com.example.bluetoothchattingsystem.ble.has

tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

fun Context.openAppSettings() {
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
}

/** Asks for permissions, and when Android no longer shows its question, opens the settings page instead. */
@Composable
fun rememberPermission(permissions: List<String>, onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    var askedAt by remember { mutableStateOf(0L) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answer ->
        val ok = answer.isNotEmpty() && permissions.any { context.has(it) } && permissions.none { it in BlePermissions.required && !context.has(it) }
        val silent = System.currentTimeMillis() - askedAt < 350
        if (!ok && silent) context.openAppSettings()
        onResult(ok)
    }
    return {
        if (permissions.all { context.has(it) }) onResult(true) else {
            askedAt = System.currentTimeMillis()
            launcher.launch(permissions.toTypedArray())
        }
    }
}

val notificationPermission: List<String> =
    if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

/** What a direct Wi-Fi connection needs. Messages work without it, so it is never a condition for anything else. */
val wifiPermission: List<String> = when {
    Build.VERSION.SDK_INT >= 33 -> listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
    Build.VERSION.SDK_INT >= 31 -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    else -> emptyList()
}

/** Everything to ask for at the start. Android shows the Wi-Fi one together with Bluetooth, as "nearby devices". */
val startPermissions: List<String> =
    BlePermissions.required + notificationPermission + if (Build.VERSION.SDK_INT >= 33) wifiPermission else emptyList()

/** Asks Android to switch Bluetooth on. */
@SuppressLint("MissingPermission")
@Composable
fun rememberBluetoothSwitch(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    return {
        runCatching { launcher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            .onFailure { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
    }
}

/** What stands between the person and a working radio, with the one tap that fixes it. */
@Composable
fun RadioNotice(state: RadioState, demo: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as BChatApplication
    val switchOn = rememberBluetoothSwitch()
    val allow = rememberPermission(startPermissions) {
        app.repository.radio.refresh()
        ChatService.sync(app)
    }
    if (demo) return
    when (state) {
        RadioState.BLUETOOTH_OFF ->
            Notice(Icons.Rounded.BluetoothDisabled, "Bluetooth is off, so messages can't travel.", "Turn on", modifier, switchOn)
        RadioState.NEEDS_PERMISSION ->
            Notice(Icons.Rounded.Lock, "B-Chat needs permission to find phones nearby.", "Allow", modifier, allow)
        RadioState.LOCATION_OFF ->
            Notice(Icons.Rounded.LocationOff, "This Android version only scans while Location is on.", "Turn on", modifier) {
                context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
        RadioState.UNSUPPORTED ->
            Notice(Icons.Rounded.BluetoothDisabled, "This device has no Bluetooth Low Energy.", null, modifier)
        RadioState.ON, RadioState.STOPPED -> Unit
    }
}
