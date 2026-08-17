package com.example.bluetoothchattingsystem.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.bluetoothchattingsystem.data.DataRepository
import com.example.bluetoothchattingsystem.data.bluetooth.BluetoothDeviceDomain
import com.example.bluetoothchattingsystem.data.bluetooth.ConnectionState
import com.example.bluetoothchattingsystem.data.bluetooth.VoiceNoteRecorder
import com.example.bluetoothchattingsystem.data.local.MessageEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val repository: DataRepository
) : ViewModel() {

    private val _selectedAddress = MutableStateFlow<String?>(null)
    private var reconnectJob: Job? = null
    private var voiceNoteRecorder: VoiceNoteRecorder? = null

    
    val connectedDevice: StateFlow<BluetoothDeviceDomain?> = repository.connectedDevice
    val scannedDevices: StateFlow<List<BluetoothDeviceDomain>> = repository.scannedDevices

    val messages: StateFlow<List<MessageEntity>> = _selectedAddress
        .filterNotNull()
        .flatMapLatest { address ->
            repository.getMessagesForDevice(address)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val lastMessages = repository.lastMessages.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val peers = repository.allPeers.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    private val _typedText = MutableStateFlow("")
    val typedText: StateFlow<String> = _typedText.asStateFlow()

    private val _isSendingImage = MutableStateFlow(false)
    val isSendingImage: StateFlow<Boolean> = _isSendingImage.asStateFlow()

    private val _errorEvent = Channel<String>(Channel.BUFFERED)
    val errorEvent = _errorEvent.receiveAsFlow()

    fun setPeerAddress(address: String) {
        _selectedAddress.value = address
        repository.activeChatAddress = address
        repository.clearNotificationForAddress(address)
        viewModelScope.launch {
            repository.markConversationAsRead(address)
        }
    }

    fun clearPeerAddress() {
        _selectedAddress.value = ""
        repository.activeChatAddress = null
    }

    fun updateTypedText(text: String) {
        _typedText.value = text
    }

    fun monitorAndReconnect(peerAddress: String, peerName: String) {
        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch {
            var currentBackoff = 3000L
            repository.connectedDevice.collectLatest { device ->
                val isTargetDevice = device?.address?.equals(peerAddress, ignoreCase = true) == true
                val isConnected = isTargetDevice && device?.connectionState == ConnectionState.CONNECTED
                val isConnecting = isTargetDevice && device?.connectionState == ConnectionState.CONNECTING
                
                if (isConnected) {
                    currentBackoff = 3000L // Reset backoff on success
                    return@collectLatest
                }
                
                if (!isConnected && !isConnecting) {
                    // Check abort conditions
                    val bluetoothEnabled = repository.isBluetoothEnabled.value
                    val isCurrentChat = _selectedAddress.value == peerAddress
                    val isBlocked = peers.value.find { it.address == peerAddress }?.isBlocked == true
                    
                    if (!bluetoothEnabled || !isCurrentChat || isBlocked) {
                        return@collectLatest // Abort retries
                    }
                    
                    // Back-off with jitter
                    val jitter = (Math.random() * 1000).toLong()
                    delay(currentBackoff + jitter)
                    
                    val currentDevice = repository.connectedDevice.value
                    val stillDisconnected = currentDevice?.address?.equals(peerAddress, ignoreCase = true) != true || 
                            currentDevice.connectionState == ConnectionState.DISCONNECTED
                            
                    val myMac = repository.myMacAddress.uppercase()
                    val theirMac = peerAddress.uppercase()
                    val isInitiator = myMac > theirMac
                            
                    if (stillDisconnected && isInitiator) {
                        // Re-check abort conditions after delay
                        val isCurrentChatPostDelay = _selectedAddress.value == peerAddress
                        val isBlockedPostDelay = peers.value.find { it.address == peerAddress }?.isBlocked == true
                        if (!repository.isBluetoothEnabled.value || !isCurrentChatPostDelay || isBlockedPostDelay) {
                            return@collectLatest
                        }
                    
                        Log.d("ChatViewModel", "Auto-reconnecting to $peerAddress ($peerName) after ${currentBackoff}ms...")
                        val targetDomainDevice = BluetoothDeviceDomain(
                            name = peerName,
                            address = peerAddress,
                            connectionState = ConnectionState.DISCONNECTED
                        )
                        repository.connect(targetDomainDevice)
                        
                        // Exponentially increase backoff (up to 60 seconds)
                        currentBackoff = (currentBackoff * 2).coerceAtMost(60000L)
                    }
                }
            }
        }
    }

    fun sendCurrentMessage() {
        val text = _typedText.value.trim()
        if (text.isEmpty()) return
        
        viewModelScope.launch {
            val isConnected = connectedDevice.value != null && connectedDevice.value?.address?.equals(_selectedAddress.value, ignoreCase = true) == true
            if (isConnected) {
                val success = repository.sendChatMessage(text)
                if (success) {
                    _typedText.value = ""
                }
            } else {
                val peerAddress = _selectedAddress.value ?: return@launch
                val success = repository.sendOfflineCourierMessage(peerAddress, text)
                if (success) {
                    _typedText.value = ""
                }
            }
        }
    }

    fun sendCourierDrop(recipientAddress: String, text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            repository.sendOfflineCourierMessage(recipientAddress, text)
        }
    }

    fun deleteMessage(messageId: Int) {
        val targetMessage = messages.value.find { it.id == messageId } ?: return
        viewModelScope.launch {
            repository.deleteChatMessage(targetMessage)
        }
    }

    fun editMessage(messageId: Int, newText: String) {
        val targetMessage = messages.value.find { it.id == messageId } ?: return
        if (newText.trim().isEmpty()) return
        viewModelScope.launch {
            repository.editChatMessage(targetMessage, newText.trim())
        }
    }

    fun markPeerVerified(address: String) {
        viewModelScope.launch {
            repository.markPeerVerified(address, true)
        }
    }

    fun togglePeerFavorite(address: String) {
        viewModelScope.launch {
            repository.togglePeerFavorite(address, true)
        }
    }

    fun togglePeerBlocked(address: String) {
        viewModelScope.launch {
            repository.togglePeerBlocked(address, true)
        }
    }

    fun sendImageMessage(uri: android.net.Uri, context: android.content.Context) {
        val appContext = context.applicationContext
        _isSendingImage.value = true
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val originalBitmap = appContext.contentResolver.openInputStream(uri)?.use { inputStream ->
                    android.graphics.BitmapFactory.decodeStream(inputStream)
                }

                if (originalBitmap != null) {
                    val maxDimension = 1024
                    val width = originalBitmap.width
                    val height = originalBitmap.height
                    val (newWidth, newHeight) = if (width > height) {
                        val ratio = width.toFloat() / maxDimension
                        Pair(maxDimension, (height / ratio).toInt())
                    } else {
                        val ratio = height.toFloat() / maxDimension
                        Pair((width / ratio).toInt(), maxDimension)
                    }
                    val resizedBitmap = android.graphics.Bitmap.createScaledBitmap(originalBitmap, newWidth, newHeight, true)

                    val outputStream = java.io.ByteArrayOutputStream()
                    resizedBitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, outputStream)
                    val bytes = outputStream.toByteArray()
                    outputStream.close()

                    val base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    repository.sendImageChatMessage(base64Data)
                } else {
                    Log.e("ChatViewModel", "Failed to decode image: bitmap is null")
                    _errorEvent.send("Failed to process image: invalid format or corrupted file.")
                }
            } catch (e: Exception) {
                Log.e("ChatViewModel", "Failed to process and send image", e)
                _errorEvent.send("Failed to process image: ${e.localizedMessage ?: "Unknown error"}")
            } finally {
                _isSendingImage.value = false
            }
        }
    }

    fun startLivePtt(context: android.content.Context) {
        repository.startLiveAudioStream()
    }

    fun stopLivePtt(context: android.content.Context) {
        repository.stopLiveAudioStream()
    }

    fun startVoiceNoteFile(context: android.content.Context) {
        if (voiceNoteRecorder == null) {
            voiceNoteRecorder = com.example.bluetoothchattingsystem.data.bluetooth.VoiceNoteRecorder(context.applicationContext)
        }
        voiceNoteRecorder?.startRecording()
    }

    fun stopVoiceNoteAndSend(context: android.content.Context) {
        val file = voiceNoteRecorder?.stopRecording()
        if (file != null && file.exists()) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val bytes = file.readBytes()
                    val base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    repository.sendAudioChatMessage(base64Data)
                } catch (e: Exception) {
                    android.util.Log.e("ChatViewModel", "Failed to encode voice note", e)
                }
            }
        }
    }

    fun cancelVoiceNoteFile(context: android.content.Context) {
        val file = voiceNoteRecorder?.stopRecording()
        if (file != null && file.exists()) {
            file.delete()
        }
    }

    override fun onCleared() {
        super.onCleared()
        reconnectJob?.cancel()
        repository.stopLiveAudioStream()
    }
}
