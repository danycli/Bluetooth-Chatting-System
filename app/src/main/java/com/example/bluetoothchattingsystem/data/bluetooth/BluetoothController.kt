package com.example.bluetoothchattingsystem.data.bluetooth

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

interface BluetoothController : Transport {
    val scannedDevices: StateFlow<List<BluetoothDeviceDomain>>
    val connectedDevice: StateFlow<BluetoothDeviceDomain?>
    val incomingMessages: Flow<String>
    val isBluetoothEnabled: StateFlow<Boolean>
    val localDeviceName: StateFlow<String>
    val errors: Flow<String>
    var onRequestBluetoothEnable: (() -> Unit)?

    fun changeLocalDeviceName(name: String): Boolean
    fun changeLocalAvatarId(avatarId: Int)

    fun startDiscovery()
    fun stopDiscovery()
    
    fun connect(device: BluetoothDeviceDomain)
    fun disconnect()
    
    suspend fun sendMessage(message: String): Boolean
    fun setBluetoothEnabled(enabled: Boolean)
    fun updateConnectedDeviceProfile(address: String, name: String, avatarId: Int)
    fun release()
}
