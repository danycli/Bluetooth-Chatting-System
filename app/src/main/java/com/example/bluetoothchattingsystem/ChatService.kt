package com.example.bluetoothchattingsystem

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.bluetoothchattingsystem.ble.BlePermissions
import com.example.bluetoothchattingsystem.ble.RadioState
import com.example.bluetoothchattingsystem.data.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Keeps the app alive in the background, so messages arrive and this phone can pass on other people's. */
class ChatService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        val repository = (application as BChatApplication).repository
        if (!show(text)) return stopSelf()
        scope.launch {
            combine(repository.radio.state, repository.peers) { radio, peers ->
                when {
                    radio == RadioState.BLUETOOTH_OFF -> "Bluetooth is off"
                    radio == RadioState.LOCATION_OFF -> "Location is off, so nobody can be found"
                    peers.isEmpty() -> "Looking for people nearby"
                    peers.size == 1 -> "1 person in reach"
                    else -> "${peers.size} people in reach"
                }
            }.distinctUntilChanged().collect { show(it) }
        }
    }

    private var text = "Looking for people nearby"

    private fun show(text: String): Boolean = try {
        this.text = text
        val type = when {
            Build.VERSION.SDK_INT < 29 -> 0
            // Here looking for Bluetooth devices counts as using the location, and needs saying so to go on with the screen off.
            Build.VERSION.SDK_INT <= 30 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        ServiceCompat.startForeground(this, Notifier.SERVICE_ID, (application as BChatApplication).repository.notifier.service(text), type)
        true
    } catch (e: Exception) {
        // Android refuses when the permission was taken away or the app is not in front.
        Log.w("ChatService", "Could not stay in the foreground", e)
        false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        show(text)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** Starts or stops the service to match the settings. Call while the app is on screen, or when the phone has started. */
        fun sync(app: BChatApplication) {
            val s = app.settings.now
            val intent = Intent(app, ChatService::class.java)
            if (s.onboarded && s.background && !s.demo && BlePermissions.granted(app)) {
                try {
                    ContextCompat.startForegroundService(app as Context, intent)
                } catch (e: Exception) {
                    Log.w("ChatService", "Could not start", e)
                }
            } else {
                app.stopService(intent)
            }
        }
    }
}
