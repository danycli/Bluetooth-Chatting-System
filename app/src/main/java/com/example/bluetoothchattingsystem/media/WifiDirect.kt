package com.example.bluetoothchattingsystem.media

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.bluetoothchattingsystem.ble.has
import com.example.bluetoothchattingsystem.mesh.Crypto
import com.example.bluetoothchattingsystem.mesh.toHex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A private Wi-Fi network between two phones that share none. One phone opens it, and its name and
 * password reach the other inside an encrypted message, so nobody has to tap or type anything.
 */
@SuppressLint("MissingPermission", "NewApi") // Every entry point checks usable first.
class WifiDirect(private val context: Context) {
    class Network(val name: String, val passphrase: String)

    private val manager = context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null

    /** Joining without a dialog needs Android 10. */
    val usable: Boolean
        get() {
            if (Build.VERSION.SDK_INT < 29 || manager == null) return false
            val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            return context.has(permission) && wifi?.isWifiEnabled == true
        }

    private fun channel(): WifiP2pManager.Channel? {
        channel?.let { return it }
        return manager?.initialize(context.applicationContext, Looper.getMainLooper()) { channel = null }.also { channel = it }
    }

    suspend fun open(): Network? {
        if (!usable) return null
        val c = channel() ?: return null
        leave()
        val network = Network("DIRECT-bc-" + Crypto.randomBytes(3).toHex(), Crypto.randomBytes(8).toHex())
        val config = WifiP2pConfig.Builder().setNetworkName(network.name).setPassphrase(network.passphrase).build()
        return if (call { manager?.createGroup(c, config, it) }) network else null
    }

    /** The other phone's address, or null when the network could not be joined. */
    suspend fun join(network: Network): String? {
        if (!usable) return null
        val c = channel() ?: return null
        leave()
        val joined = CompletableDeferred<String>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                @Suppress("DEPRECATION")
                val info = intent.getParcelableExtra<WifiP2pInfo>(WifiP2pManager.EXTRA_WIFI_P2P_INFO)
                if (info?.groupFormed == true && !info.isGroupOwner) info.groupOwnerAddress?.hostAddress?.let { joined.complete(it) }
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION), ContextCompat.RECEIVER_EXPORTED
        )
        return try {
            val config = WifiP2pConfig.Builder().setNetworkName(network.name).setPassphrase(network.passphrase).build()
            if (!call { manager?.connect(c, config, it) }) null
            else withTimeoutOrNull(30_000) { joined.await() }
        } catch (e: IllegalArgumentException) {
            null // The offered name or password is not a valid one.
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    suspend fun leave() {
        if (!usable) return
        val c = channel ?: return
        call { manager?.removeGroup(c, it) }
    }

    private suspend fun call(action: (WifiP2pManager.ActionListener) -> Unit): Boolean {
        val done = CompletableDeferred<Boolean>()
        try {
            action(object : WifiP2pManager.ActionListener {
                override fun onSuccess() { done.complete(true) }
                override fun onFailure(reason: Int) {
                    Log.d("WifiDirect", "Request failed: $reason")
                    done.complete(false)
                }
            })
        } catch (e: SecurityException) {
            return false
        }
        return withTimeoutOrNull(10_000) { done.await() } ?: false
    }
}
