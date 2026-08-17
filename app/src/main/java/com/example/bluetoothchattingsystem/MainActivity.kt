package com.example.bluetoothchattingsystem

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.core.content.ContextCompat
import com.example.bluetoothchattingsystem.data.DataRepository
import com.example.bluetoothchattingsystem.data.bluetooth.AndroidBluetoothController
import com.example.bluetoothchattingsystem.data.bluetooth.BluetoothController
import com.example.bluetoothchattingsystem.theme.BluetoothChattingSystemTheme

class MainActivity : ComponentActivity() {

    private lateinit var bluetoothController: BluetoothController
    private lateinit var repository: DataRepository
    private val deepLinkEvent = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, Long>?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val address = intent.getStringExtra("deep_link_address")
        if (address != null) {
            deepLinkEvent.value = Pair(address, System.currentTimeMillis())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Retrieve instances from BChatApplication
        val app = application as BChatApplication
        bluetoothController = app.bluetoothController
        repository = app.repository

        // We will start the background service only AFTER verifying permissions
        // (Android 14 requires Bluetooth permissions before starting a connectedDevice FGS)

        // Configure edge-to-edge transparent system bars with dark icons (since base is light/latte background)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )

        // Activity Result Launcher for In-App Bluetooth Enable requests
        val requestBluetoothLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == RESULT_OK) {
                // If Bluetooth enabled successfully, start server and scanning
                (bluetoothController as? AndroidBluetoothController)?.let {
                    it.startServer()
                    it.startDiscovery()
                }
            }
        }

        // Assign the enable request callback to controller
        bluetoothController.onRequestBluetoothEnable = {
            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            requestBluetoothLauncher.launch(enableBtIntent)
        }

        // Configure all permissions for both legacy and API 31+ / 33+ contexts
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_WIFI_STATE,
            Manifest.permission.CHANGE_WIFI_STATE
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }

        val requestPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { results ->
            val connectGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                results[Manifest.permission.BLUETOOTH_CONNECT] == true
            } else true
            
            if (connectGranted) {
                (bluetoothController as? AndroidBluetoothController)?.startServer()
                startChatService()
            }
        }

        val needsRequest = permissions.any {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (needsRequest) {
            requestPermissionLauncher.launch(permissions.toTypedArray())
        } else {
            startChatService()
        }
        val initialAddress = intent.getStringExtra("deep_link_address")
        if (initialAddress != null) {
            deepLinkEvent.value = Pair(initialAddress, System.currentTimeMillis())
        }

        setContent {
            BluetoothChattingSystemTheme {
                val crashPrefs = getSharedPreferences("crash_prefs", android.content.Context.MODE_PRIVATE)
                var lastCrash by androidx.compose.runtime.remember { 
                    androidx.compose.runtime.mutableStateOf(crashPrefs.getString("last_crash", null)) 
                }

                if (lastCrash != null) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { 
                            crashPrefs.edit().remove("last_crash").apply()
                            lastCrash = null 
                        },
                        title = { androidx.compose.material3.Text("Crash Detected") },
                        text = {
                            androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.fillMaxSize()) {
                                item {
                                    androidx.compose.material3.Text(
                                        text = "Please copy this and send to Antigravity:\n\n$lastCrash",
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            androidx.compose.material3.TextButton(onClick = {
                                crashPrefs.edit().remove("last_crash").apply()
                                lastCrash = null
                            }) {
                                androidx.compose.material3.Text("Dismiss & Continue")
                            }
                        }
                    )
                } else {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = Color.White
                    ) {
                        val currentDeepLink by deepLinkEvent.collectAsState()
                        MainNavigation(repository = repository, deepLinkEvent = currentDeepLink)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Do not release the controller here so that the background ChatService stays active!
    }

    private fun startChatService() {
        val serviceIntent = Intent(this, ChatService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
    }
}
