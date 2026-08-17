package com.example.bluetoothchattingsystem.data.bluetooth

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MockBluetoothController : BluetoothController {

    private val _scannedDevices = MutableStateFlow<List<BluetoothDeviceDomain>>(emptyList())
    override val scannedDevices: StateFlow<List<BluetoothDeviceDomain>> = _scannedDevices.asStateFlow()

    private val _connectedDevice = MutableStateFlow<BluetoothDeviceDomain?>(null)
    override val connectedDevice: StateFlow<BluetoothDeviceDomain?> = _connectedDevice.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<String>()
    override val incomingMessages: Flow<String> = _incomingMessages.asSharedFlow()

    private val _isBluetoothEnabled = MutableStateFlow(true)
    override val isBluetoothEnabled: StateFlow<Boolean> = _isBluetoothEnabled.asStateFlow()

    private val _localDeviceName = MutableStateFlow("Mock B-Chat Node")
    override val localDeviceName: StateFlow<String> = _localDeviceName.asStateFlow()
    private val _errors = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.BUFFERED)
    override val errors: kotlinx.coroutines.flow.Flow<String> = _errors.receiveAsFlow()

    override var onRequestBluetoothEnable: (() -> Unit)? = null

    override fun changeLocalDeviceName(name: String): Boolean {
        _localDeviceName.value = name
        return true
    }

    override fun changeLocalAvatarId(avatarId: Int) {
        // No-op for mock
    }

    private val scope = CoroutineScope(Dispatchers.Main)
    private var scanJob: Job? = null
    private var connectionJob: Job? = null

    private val mockResponses = listOf(
        "Let's test file transfer next.",
        "Are you close by? Signal shows 4 bars.",
        "Got it. Bringing the supplies now.",
        "The connection is steady. 0% packet drop.",
        "Aether network is active!"
    )

    override fun startDiscovery() {
        if (!_isBluetoothEnabled.value) return
        
        scanJob?.cancel()
        _scannedDevices.value = emptyList()
        
        scanJob = scope.launch {
            delay(500)
            _scannedDevices.value = listOf(
                BluetoothDeviceDomain("Dave's Kindle", "AA:BB:CC:11:22:33", ConnectionState.DISCONNECTED),
                BluetoothDeviceDomain("Sarah's Pixel", "AA:BB:CC:44:55:66", ConnectionState.DISCONNECTED),
                BluetoothDeviceDomain("OnePlus 11", "AA:BB:CC:77:88:99", ConnectionState.DISCONNECTED)
            )
        }
    }

    override fun stopDiscovery() {
        scanJob?.cancel()
    }

    override fun connect(device: BluetoothDeviceDomain) {
        if (!_isBluetoothEnabled.value) return
        
        connectionJob?.cancel()
        _connectedDevice.value = device.copy(connectionState = ConnectionState.CONNECTING)
        
        connectionJob = scope.launch {
            delay(1500) // connection handshake simulation
            
            val connected = device.copy(connectionState = ConnectionState.CONNECTED)
            _connectedDevice.value = connected
            
            // Auto response after initial connection
            delay(1000)
            _incomingMessages.emit("Hello! I am connected via Aether. How is the signal?")
        }
    }

    override fun disconnect() {
        connectionJob?.cancel()
        _connectedDevice.value = null
    }

    override suspend fun sendMessage(message: String): Boolean {
        if (!_isBluetoothEnabled.value || _connectedDevice.value?.connectionState != ConnectionState.CONNECTED) {
            return false
        }
        
        // Simulate remote peer replying after a delay
        scope.launch {
            delay(1500)
            val reply = if (message.contains("\"t\":\"IMAGE_TRANSFER\"")) {
                "Received your image attachment! Thanks!"
            } else {
                mockResponses.random()
            }
            _incomingMessages.emit(reply)
            
            // If the bot selected the file transfer prompt, trigger an actual mock image transfer back
            if (reply == "Let's test file transfer next.") {
                delay(3000)
                val tinyRedPng = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
                val packet = org.json.JSONObject().apply { put("t", "IMAGE_TRANSFER"); put("ts", System.currentTimeMillis()); put("n", "Mock"); put("a", 1); put("p", tinyRedPng) }.toString()
                _incomingMessages.emit(packet)
            }
        }
        return true
    }

    override fun setBluetoothEnabled(enabled: Boolean) {
        _isBluetoothEnabled.value = enabled
        if (!enabled) {
            disconnect()
            _scannedDevices.value = emptyList()
        }
    }

    override fun updateConnectedDeviceProfile(address: String, name: String, avatarId: Int) {
        _connectedDevice.update { current ->
            if (current?.address == address) {
                current.copy(name = name, avatarId = avatarId)
            } else {
                current
            }
        }
    }

    override fun release() {
        scanJob?.cancel()
        connectionJob?.cancel()
    }

    // --- Transport Implementation ---
    override val myPeerID: String
        get() = "DUMMY_MAC"
    
    override val myNickname: String
        get() = "DUMMY_NAME"

    override fun start() {
        startDiscovery()
    }

    override fun stop() {
        stopDiscovery()
    }
    
    override fun currentPeerSnapshots(): List<com.example.bluetoothchattingsystem.data.bluetooth.TransportPeerSnapshot> {
        val currentConnected = connectedDevice.value
        return if (currentConnected != null) {
            listOf(com.example.bluetoothchattingsystem.data.bluetooth.TransportPeerSnapshot(currentConnected.address, currentConnected.name ?: "Unknown", true, true))
        } else {
            emptyList()
        }
    }

    override fun isPeerConnected(peerID: String): Boolean {
        return connectedDevice.value?.address == peerID
    }

    override fun isPeerReachable(peerID: String): Boolean {
        return scannedDevices.value.any { it.address == peerID } || isPeerConnected(peerID)
    }

    override suspend fun sendPublicMessage(content: String) {
    }

    override suspend fun sendPrivateMessage(
        content: String,
        toPeerID: String,
        recipientNickname: String,
        messageID: String
    ): Boolean {
        if (!isPeerConnected(toPeerID)) return false
        return sendMessage(content)
    }

}
