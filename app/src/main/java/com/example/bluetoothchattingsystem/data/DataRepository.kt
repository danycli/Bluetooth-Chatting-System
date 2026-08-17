package com.example.bluetoothchattingsystem.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.bluetoothchattingsystem.R
import com.example.bluetoothchattingsystem.data.bluetooth.BluetoothController
import com.example.bluetoothchattingsystem.data.bluetooth.GeoRelayDirectory

import com.example.bluetoothchattingsystem.data.bluetooth.BluetoothDeviceDomain
import com.example.bluetoothchattingsystem.data.bluetooth.ArtiTorManager
import com.example.bluetoothchattingsystem.data.bluetooth.ConnectionState
import com.example.bluetoothchattingsystem.data.local.MessageDao
import com.example.bluetoothchattingsystem.data.local.MessageEntity
import com.example.bluetoothchattingsystem.data.local.PeerDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

class DataRepository(
    private val context: Context,
    private val messageDao: MessageDao,
    private val groupDao: com.example.bluetoothchattingsystem.data.local.GroupDao? = null,
    private val peerDao: com.example.bluetoothchattingsystem.data.local.PeerDao? = null,
    val bluetoothController: BluetoothController
) {
    val encryptionService = com.example.bluetoothchattingsystem.data.bluetooth.NoiseEncryptionService()
    val sessionManager = com.example.bluetoothchattingsystem.data.bluetooth.NoiseSessionManager(encryptionService)

    private val fragmentAssembler = com.example.bluetoothchattingsystem.data.bluetooth.FragmentAssembler(
        onPayloadComplete = { assembledPayload ->
            // When a fragment is complete, re-emit it to be processed
            repositoryScope.launch {
                handleIncomingMessageText(assembledPayload)
            }
        }
    )

    private val repositoryScope = CoroutineScope(Dispatchers.IO)

    val mqttTransport: com.example.bluetoothchattingsystem.data.bluetooth.MqttTransport by lazy {
        com.example.bluetoothchattingsystem.data.bluetooth.MqttTransport(
            identity = bluetoothController.localDeviceName.value
        )
    }
    val geoRelayDirectory by lazy { com.example.bluetoothchattingsystem.data.bluetooth.GeoRelayDirectory(bluetoothController, mqttTransport) }
    private val audioStreamer by lazy { com.example.bluetoothchattingsystem.data.bluetooth.AudioStreamer(bluetoothController) }

    private val channelId = "aether_chat_channel"

    internal val peerService = com.example.bluetoothchattingsystem.data.bluetooth.UnifiedPeerService(context)
    internal val courierStore = com.example.bluetoothchattingsystem.data.bluetooth.CourierStore(context, peerService)
    private val gossipSyncManager = com.example.bluetoothchattingsystem.data.bluetooth.GossipSyncManager(courierStore, bluetoothController, messageDao, sessionManager)
    private val hotspotManager by lazy { com.example.bluetoothchattingsystem.data.wifi.HotspotManager(context) }
    private val wifiAwareManager by lazy { com.example.bluetoothchattingsystem.data.wifi.WifiAwareManager(context) }
    private val fileTransferQueue by lazy {
        com.example.bluetoothchattingsystem.data.bluetooth.FileTransferQueue(context, bluetoothController, hotspotManager, wifiAwareManager) { payload ->
            repositoryScope.launch { handleIncomingMessageText(payload) }
        }
    }
    
    private val bridgeCourierService by lazy {
        com.example.bluetoothchattingsystem.data.bluetooth.BridgeCourierService(
            mqttTransport, courierStore,
            onDropReceived = { envelopeJsonString ->
                // Parse envelope and save to local store or process if it's for us
                try {
                    val json = org.json.JSONObject(envelopeJsonString)
                    val id = json.optString("envelope_id")
                    val senderID = json.optString("sender_id")
                    // For simplicity in this demo, just log it. A full implementation would parse and save it.
                    android.util.Log.d("DataRepository", "Received bridged courier drop: $id from $senderID")
                } catch (e: Exception) {
                    android.util.Log.e("DataRepository", "Failed to parse Nostr drop", e)
                }
            }
        )
    }

    private val prefs = context.getSharedPreferences("bchat_prefs", Context.MODE_PRIVATE)

    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
        if (key == "settings_auto_scan") {
            val autoScan = sharedPreferences.getBoolean(key, false)
            if (autoScan) {
                Log.d("DataRepository", "Auto Scan enabled: starting BLE scanning.")
                startDiscovery()
            } else {
                Log.d("DataRepository", "Auto Scan disabled: stopping BLE scanning.")
                stopDiscovery()
            }
        } else if (key == "settings_enable_internet_bridge") {
            val enabled = sharedPreferences.getBoolean(key, false)
            if (enabled) {
                Log.d("DataRepository", "Internet Bridge enabled: initializing MQTT and Courier.")
                val localIdentity = sharedPreferences.getString("local_identity_fingerprint", "") ?: ""
                bridgeCourierService.startBridgingLoop(repositoryScope, context, localIdentity)
                mqttTransport.start()
                mqttTransport.onGeohashMessageReceived = { geohash, pubkey, content, timestamp ->
                    geoRelayDirectory.onGeoMessageReceived(geohash, pubkey, content, timestamp)
                }
            } else {
                Log.d("DataRepository", "Internet Bridge disabled: shutting down MQTT transport.")
                mqttTransport.stop()
            }
        }
    }
    init {
        createNotificationChannel()
        startOutboxSenderLoop()
        startConnectionStateListener()
        
        repositoryScope.launch {
            bluetoothController.incomingMessages.collect { messageText ->
                handleIncomingMessageText(messageText)
            }
        }
        
        repositoryScope.launch {
            bluetoothController.scannedDevices.collect { devices ->
                for (device in devices) {
                    if (device.identityFingerprint != null) {
                        resolvePeerIdentity(device)
                        
                        if (device.connectionState == com.example.bluetoothchattingsystem.data.bluetooth.ConnectionState.DISCONNECTED) {
                            val knownPeer = peerDao?.getPeerByFingerprint(device.identityFingerprint)
                            if (knownPeer != null) {
                                val currentConn = connectedDevice.value
                                if (currentConn?.address != device.address && currentConn?.identityFingerprint != device.identityFingerprint) {
                                    val delayMs = (500..3000).random().toLong()
                                    android.util.Log.d("DataRepository", "Auto-connecting to known peer ${knownPeer.name} in ${delayMs}ms to avoid collisions...")
                                    repositoryScope.launch {
                                        kotlinx.coroutines.delay(delayMs)
                                        val latestConn = connectedDevice.value
                                        if (latestConn?.address != device.address && latestConn?.identityFingerprint != device.identityFingerprint) {
                                            bluetoothController.connect(device)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        
        val localIdentity = prefs.getString("local_identity_fingerprint", java.util.UUID.randomUUID().toString()) ?: ""
        
        // Prevent infinite loop in Robolectric/runBlocking tests
        val isTest = android.os.Build.MODEL.contains("Android SDK built for x86") || android.os.Build.BOARD.contains("emulator") || android.os.Build.FINGERPRINT.contains("robolectric")
        val controllerName = bluetoothController.javaClass.simpleName
        if (!isTest && controllerName != "MockBluetoothController" && controllerName != "SimulatedBluetoothController") {
            // Respect Offline-First architecture: only start network services if explicitly enabled
            val torEnabled = prefs.getBoolean("settings_enable_tor", false)
            val internetBridgeEnabled = prefs.getBoolean("settings_enable_internet_bridge", false)

            if (torEnabled) {
                // Start Tor proxy
                ArtiTorManager.getInstance().init(context.applicationContext as android.app.Application)
            }
            
            if (internetBridgeEnabled) {
                bridgeCourierService.startBridgingLoop(repositoryScope, context, localIdentity)
                mqttTransport.start()
                mqttTransport.onGeohashMessageReceived = { geohash, pubkey, content, timestamp ->
                    geoRelayDirectory.onGeoMessageReceived(geohash, pubkey, content, timestamp)
                }
            }
            
            prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        }
    }

    private fun startOutboxSenderLoop() {
        repositoryScope.launch {
            messageDao.getPendingOutboxMessages().collect { pendingMessages ->
                for (message in pendingMessages) {
                    val currentDevice = connectedDevice.value
                    if (currentDevice != null && currentDevice.address.equals(message.senderAddress, ignoreCase = true) && currentDevice.connectionState == ConnectionState.CONNECTED) {
                        
                        val localName = prefs.getString("settings_display_name", "") ?: ""
                        val cleanName = if (localName.isBlank()) bluetoothController.localDeviceName.value else localName
                        val localAvatarId = prefs.getInt("profile_avatar_id", 1)
                        
                        // Do not send image/audio attachments via normal text MESSAGE_PAYLOAD
                        if (message.messageText.startsWith("image:file://") || message.messageText.startsWith("audio:file://")) {
                            continue
                        }
                        
                        val encrypted = sessionManager.encryptForPeer(currentDevice.address, message.messageText)
                        val textToSend = if (encrypted != null) "ENC:$encrypted" else message.messageText
                        
                        val payload = org.json.JSONObject().apply { put("t", "MESSAGE_PAYLOAD"); put("id", message.messageId); put("ts", message.timestamp); put("n", cleanName); put("a", localAvatarId); put("msg", textToSend) }.toString()
                        
                        val success = bluetoothController.sendMessage(payload)
                        
                        if (success) {
                            Log.i("BleMetrics", "Message sent to radio layer, waiting for ACK (id=${message.messageId})")
                            messageDao.markMessageAsSent(message.id)
                        } else {
                            Log.w("BleMetrics", "Failed to send payload to radio layer (id=${message.messageId}, attempt=${message.sendAttempts + 1})")
                            messageDao.incrementSendAttempts(message.id)
                            kotlinx.coroutines.delay(1000) // Backoff before retrying
                        }
                    }
                }
            }
        }
    }

    @Volatile
    var activeChatAddress: String? = null

    val scannedDevices: StateFlow<List<BluetoothDeviceDomain>> = bluetoothController.scannedDevices
    val connectedDevice: StateFlow<BluetoothDeviceDomain?> = bluetoothController.connectedDevice
    val errors: kotlinx.coroutines.flow.Flow<String> = bluetoothController.errors
    val isBluetoothEnabled: StateFlow<Boolean> = bluetoothController.isBluetoothEnabled
    val localDeviceName: StateFlow<String> = bluetoothController.localDeviceName
    
    val myMacAddress: String
        get() = prefs.getString("local_mac_address", bluetoothController.myPeerID) ?: bluetoothController.myPeerID

    val lastMessages: Flow<List<MessageEntity>> = messageDao.getAllLastMessages()
    val allPeers: Flow<List<com.example.bluetoothchattingsystem.data.local.PeerEntity>> = peerDao?.getAllPeers()
        ?: kotlinx.coroutines.flow.flow { emit(emptyList()) }


    


    
    private suspend fun handleIncomingMessageText(rawMessage: String) {
        println("DataRepository: handleIncomingMessageText raw length: ${rawMessage.length}")
        val messageText = rawMessage.trim()
        if (messageText.isBlank()) return
        
        val currentDevice = connectedDevice.value
        println("DataRepository: currentDevice=${currentDevice?.address}")
        if (currentDevice != null) {
            try {
                val json = org.json.JSONObject(messageText)
                when (json.optString("t")) {
                    "GEO" -> {
                        val geohash = json.optString("geo")
                        val pubkey = json.optString("pub")
                        val content = json.optString("msg")
                        val timestamp = json.optLong("ts", System.currentTimeMillis() / 1000)
                        geoRelayDirectory.onGeoMessageReceived(geohash, pubkey, content, timestamp)
                    }
                    "FRAG" -> {
                        val fragmentId = json.optString("id")
                        val index = json.optInt("i", -1)
                        val count = json.optInt("c", -1)
                        val payload = json.optString("p")
                        if (index != -1 && count != -1) {
                            fragmentAssembler.handleFragment(fragmentId, index, count, payload)
                        }
                    }
                    "SYNC_MANIFEST" -> {
                        val p = json.optInt("p", 0)
                        val m = json.optLong("m", 0L)
                        val d = json.optString("d")
                        if (p > 0 && m > 0 && d.isNotEmpty()) {
                            gossipSyncManager.handleSyncManifest(p, m, d)
                        }
                    }
                    "FILE_META" -> {
                        val transferId = json.optString("id")
                        val filename = json.optString("n")
                        val size = json.optLong("s", 0L)
                        val expectedChecksum = json.optLong("csum", 0L)
                        val senderId = currentDevice.address
                        fileTransferQueue.onReceiveFileMeta(transferId, filename, size, expectedChecksum, senderId, isFavorite = false)
                    }
                    "FILE_ACCEPT" -> {
                        val transferId = json.optString("id")
                        if (transferId.isNotEmpty()) {
                            fileTransferQueue.onReceiveFileAccept(transferId)
                        }
                    }
                    "WIFI_HANDOFF" -> {
                        fileTransferQueue.handleWifiHandoff(
                            transferId = json.optString("id"),
                            ssid = json.optString("ssid"),
                            password = json.optString("pass"),
                            ipAddress = json.optString("ip"),
                            port = json.optInt("port", 9999),
                            timestamp = json.optLong("ts", System.currentTimeMillis())
                        )
                    }
                    "FILE_COMPLETE" -> {
                        val transferId = json.optString("id")
                        if (transferId.isNotEmpty()) {
                            fileTransferQueue.handleFileComplete(transferId)
                        }
                    }
                    "NOISE_MSG1", "NOISE_MSG2" -> {
                        val msgBytes = android.util.Base64.decode(json.optString("p"), android.util.Base64.NO_WRAP)
                        val responseBytes = sessionManager.processHandshakeMessage(currentDevice.address, msgBytes)
                        if (responseBytes != null) {
                            val prefix = if (json.optString("t") == "NOISE_MSG1") "NOISE_MSG2" else "NOISE_MSG3"
                            val payload = org.json.JSONObject().apply {
                                put("t", prefix)
                                put("p", android.util.Base64.encodeToString(responseBytes, android.util.Base64.NO_WRAP))
                            }.toString()
                            repositoryScope.launch {
                                bluetoothController.sendMessage(payload)
                            }
                        }
                        if (sessionManager.isSessionEstablished(currentDevice.address)) {
                            android.util.Log.d("Noise", "Session established with ${currentDevice.address}")
                        }
                    }
                    "PTT" -> {
                        val burstId = json.optString("id")
                        val seq = json.optInt("seq", 0)
                        val flags = json.optString("f")
                        val base64Payload = json.optString("p")
                        audioStreamer.playFrame(burstId, seq, flags, base64Payload)
                    }
                    "PROFILE_SYNC" -> {
                        val peerName = json.optString("n", "Unknown")
                        val peerAvatarId = json.optInt("a", 1)
                        bluetoothController.updateConnectedDeviceProfile(currentDevice.address, peerName, peerAvatarId)
                        repositoryScope.launch {
                            syncPeerProfile(currentDevice.address, peerName, peerAvatarId, currentDevice.identityFingerprint)
                        }
                    }
                    "MESSAGE_ACK" -> {
                        val messageId = json.optString("id", "")
                        if (messageId.isNotEmpty()) {
                            val existing = messageDao.getMessageByMessageId(messageId)
                            if (existing != null && existing.status != com.example.bluetoothchattingsystem.data.local.MessageStatus.DELIVERED.name && existing.status != com.example.bluetoothchattingsystem.data.local.MessageStatus.READ.name) {
                                Log.i("BleMetrics", "ACK received and processed for message $messageId")
                                messageDao.markMessageAsDelivered(messageId)
                            } else {
                                Log.d("BleMetrics", "Ignored duplicate/idempotent ACK for message $messageId")
                            }
                        }
                    }
                    "MESSAGE_READ" -> {
                        val messageId = json.optString("id", "")
                        if (messageId.isNotEmpty()) {
                            val existing = messageDao.getMessageByMessageId(messageId)
                            if (existing != null && existing.status != com.example.bluetoothchattingsystem.data.local.MessageStatus.READ.name) {
                                messageDao.markMessageAsRemoteRead(messageId)
                            }
                        }
                    }
                    "COURIER" -> {
                        val messageId = json.optString("id")
                        val recipientAddress = json.optString("to")
                        val originalSenderMac = json.optString("from")
                        val senderName = json.optString("n")
                        val senderAvatarId = json.optInt("a", 1)
                        val text = json.optString("msg")
                        
                        val myMac = prefs.getString("local_mac_address", bluetoothController.myPeerID) ?: bluetoothController.myPeerID
                        if (recipientAddress == myMac) {
                            val isRead = (activeChatAddress?.equals(originalSenderMac, ignoreCase = true) == true)
                            val message = MessageEntity(
                                senderAddress = originalSenderMac,
                                peerId = originalSenderMac,
                                messageId = messageId,
                                senderName = senderName,
                                messageText = text,
                                timestamp = System.currentTimeMillis(),
                                isSent = false,
                                isRead = isRead,
                                avatarId = senderAvatarId,
                                status = com.example.bluetoothchattingsystem.data.local.MessageStatus.DELIVERED.name
                            )
                            if (messageDao.messageExists(messageId)) {
                                android.util.Log.d("DataRepository", "Ignored duplicate courier message: $messageId")
                            } else {
                                messageDao.insertMessage(message)
                                
                                if (isRead) {
                                    kotlinx.coroutines.delay(150)
                                    sendReadReceipt(messageId)
                                    if (prefs.getBoolean("settings_sound_alerts", true)) {
                                        playInChatSoundAlert()
                                    }
                                } else {
                                    val pushEnabled = prefs.getBoolean("settings_push_notifications", true)
                                    val soundEnabled = prefs.getBoolean("settings_sound_alerts", true)
                                    if (pushEnabled) {
                                        showNotification(originalSenderMac, senderName, text, !soundEnabled)
                                    } else if (soundEnabled) {
                                        playSoundAlert()
                                    }
                                }
                                android.util.Log.d("DataRepository", "Unboxed courier drop for me from $senderName")
                            }
                        } else {
                            courierStore.storeForForwarding(messageId, messageText, recipientAddress)
                            android.util.Log.d("DataRepository", "Successfully stored offline courier drop for $recipientAddress")
                        }
                    }
                    "IMAGE_TRANSFER" -> {
                        val timestamp = json.optLong("ts", System.currentTimeMillis())
                        val senderName = json.optString("n", currentDevice.name ?: "Unknown")
                        val senderAvatarId = json.optInt("a", currentDevice.avatarId)
                        val base64Data = json.optString("p")
                        
                        if (base64Data.isNotEmpty()) {
                            val filename = "bchat_img_${timestamp}.jpg"
                            val localFile = java.io.File(context.cacheDir, filename)
                            try {
                                val bytes = android.util.Base64.decode(base64Data, android.util.Base64.NO_WRAP)
                                localFile.writeBytes(bytes)
                                
                                val localImagePath = "image:file://${localFile.absolutePath}"
                                
                                syncPeerProfile(currentDevice.address, senderName, senderAvatarId, currentDevice.identityFingerprint)
                                bluetoothController.updateConnectedDeviceProfile(currentDevice.address, senderName, senderAvatarId)
                                
                                val isRead = (activeChatAddress?.equals(currentDevice.address, ignoreCase = true) == true)
                                val messageId = json.optString("id", java.util.UUID.randomUUID().toString())
                                if (messageDao.messageExists(messageId)) {
                                    android.util.Log.d("DataRepository", "Ignored duplicate image message: $messageId")
                                    return
                                }
                                val message = MessageEntity(
                                    senderAddress = currentDevice.address,
                                    peerId = currentDevice.address,
                                    messageId = messageId,
                                    senderName = senderName,
                                    messageText = localImagePath,
                                    timestamp = System.currentTimeMillis(), // Keep at bottom when received
                                    isSent = false,
                                    isRead = isRead,
                                    avatarId = senderAvatarId
                                )
                                messageDao.insertMessage(message)

                                val ackPacket = org.json.JSONObject().apply {
                                    put("t", "MESSAGE_ACK")
                                    put("id", messageId)
                                }.toString()
                                bluetoothController.sendMessage(ackPacket)

                                if (isRead) {
                                    kotlinx.coroutines.delay(150)
                                    sendReadReceipt(messageId)
                                    if (prefs.getBoolean("settings_sound_alerts", true)) {
                                        playInChatSoundAlert()
                                    }
                                } else {
                                    val pushEnabled = prefs.getBoolean("settings_push_notifications", true)
                                    val soundEnabled = prefs.getBoolean("settings_sound_alerts", true)
                                    if (pushEnabled) {
                                        showNotification(currentDevice.address, message.senderName, "Sent an image attachment.", !soundEnabled)
                                    } else if (soundEnabled) {
                                        playSoundAlert()
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e("DataRepository", "Failed to save received image", e)
                            }
                        }
                    }
                    "AUDIO_TRANSFER" -> {
                        val timestamp = json.optLong("ts", System.currentTimeMillis())
                        val senderName = json.optString("n", currentDevice.name ?: "Unknown")
                        val senderAvatarId = json.optInt("a", currentDevice.avatarId)
                        val base64Data = json.optString("p")
                        
                        if (base64Data.isNotEmpty()) {
                            val filename = "bchat_audio_${timestamp}.m4a"
                            val localFile = java.io.File(context.cacheDir, filename)
                            try {
                                val bytes = android.util.Base64.decode(base64Data, android.util.Base64.NO_WRAP)
                                localFile.writeBytes(bytes)
                                
                                val localAudioPath = "audio:file://${localFile.absolutePath}"
                                
                                syncPeerProfile(currentDevice.address, senderName, senderAvatarId, currentDevice.identityFingerprint)
                                bluetoothController.updateConnectedDeviceProfile(currentDevice.address, senderName, senderAvatarId)
                                
                                val isRead = (activeChatAddress?.equals(currentDevice.address, ignoreCase = true) == true)
                                val messageId = json.optString("id", java.util.UUID.randomUUID().toString())
                                if (messageDao.messageExists(messageId)) {
                                    android.util.Log.d("DataRepository", "Ignored duplicate audio message: $messageId")
                                    return
                                }
                                val message = MessageEntity(
                                    senderAddress = currentDevice.address,
                                    peerId = currentDevice.address,
                                    messageId = messageId,
                                    senderName = senderName,
                                    messageText = localAudioPath,
                                    timestamp = System.currentTimeMillis(), // Keep at bottom when received
                                    isSent = false,
                                    isRead = isRead,
                                    avatarId = senderAvatarId
                                )
                                messageDao.insertMessage(message)

                                val ackPacket = org.json.JSONObject().apply {
                                    put("t", "MESSAGE_ACK")
                                    put("id", messageId)
                                }.toString()
                                bluetoothController.sendMessage(ackPacket)

                                if (isRead) {
                                    kotlinx.coroutines.delay(150)
                                    sendReadReceipt(messageId)
                                    if (prefs.getBoolean("settings_sound_alerts", true)) {
                                        playInChatSoundAlert()
                                    }
                                } else {
                                    val pushEnabled = prefs.getBoolean("settings_push_notifications", true)
                                    val soundEnabled = prefs.getBoolean("settings_sound_alerts", true)
                                    if (pushEnabled) {
                                        showNotification(currentDevice.address, message.senderName, "Sent a voice note.", !soundEnabled)
                                    } else if (soundEnabled) {
                                        playSoundAlert()
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e("DataRepository", "Failed to save received audio", e)
                            }
                        }
                    }
                    "MESSAGE_DELETE" -> {
                        val messageId = json.optString("id", "")
                        if (messageId.isNotEmpty()) {
                            messageDao.deleteMessageByMessageId(messageId)
                        }
                    }
                    "MESSAGE_EDIT" -> {
                        val messageId = json.optString("id", "")
                        val newText = json.optString("msg")
                        if (messageId.isNotEmpty() && newText.isNotEmpty()) {
                            messageDao.updateMessageByMessageId(messageId, newText)
                        }
                    }
                    "MESSAGE_PAYLOAD" -> {
                        val timestamp = json.optLong("ts", System.currentTimeMillis())
                        val senderName = json.optString("n", currentDevice.name ?: "Unknown")
                        val senderAvatarId = json.optInt("a", currentDevice.avatarId)
                        val parsedText = json.optString("msg")
                        
                        // Enforce maximum size to prevent memory exhaustion
                        if (parsedText.length > 50_000) {
                            Log.w("DataRepository", "Rejected oversized payload")
                            return
                        }
                        
                        var textContent = parsedText
                        var isEncrypted = false
                        if (textContent.startsWith("ENC:")) {
                            val encryptedContent = textContent.removePrefix("ENC:")
                            val decryptedText = sessionManager.decryptFromPeer(currentDevice.address, encryptedContent)
                            if (decryptedText != null) {
                                textContent = decryptedText
                                isEncrypted = true
                            } else {
                                textContent = "⚠️ [Decryption Failed]"
                            }
                        }
                        
                        syncPeerProfile(currentDevice.address, senderName, senderAvatarId, currentDevice.identityFingerprint)
                        bluetoothController.updateConnectedDeviceProfile(currentDevice.address, senderName, senderAvatarId)
                        
                        val isRead = (activeChatAddress?.equals(currentDevice.address, ignoreCase = true) == true)
                        val messageId = json.optString("id", java.util.UUID.randomUUID().toString())
                        if (messageDao.messageExists(messageId)) {
                            android.util.Log.d("DataRepository", "Ignored duplicate text message: $messageId")
                            
                            // Acknowledge anyway so the sender stops retransmitting
                            val ackPacket = org.json.JSONObject().apply {
                                put("t", "MESSAGE_ACK")
                                put("id", messageId)
                            }.toString()
                            bluetoothController.sendMessage(ackPacket)
                            return
                        }
                        val message = MessageEntity(
                            senderAddress = currentDevice.address,
                            peerId = currentDevice.address,
                            messageId = messageId,
                            senderName = senderName,
                            messageText = textContent,
                            timestamp = timestamp,
                            isSent = false,
                            isRead = isRead,
                            avatarId = senderAvatarId,
                            isEncrypted = isEncrypted
                        )
                        messageDao.insertMessage(message)

                        val ackPacket = org.json.JSONObject().apply {
                            put("t", "MESSAGE_ACK")
                            put("id", messageId)
                        }.toString()
                        bluetoothController.sendMessage(ackPacket)

                        if (isRead) {
                            kotlinx.coroutines.delay(150)
                            sendReadReceipt(messageId)
                            if (prefs.getBoolean("settings_sound_alerts", true)) {
                                playInChatSoundAlert()
                            }
                        } else {
                            val pushEnabled = prefs.getBoolean("settings_push_notifications", true)
                            val soundEnabled = prefs.getBoolean("settings_sound_alerts", true)
                            if (pushEnabled) {
                                showNotification(currentDevice.address, message.senderName, textContent, !soundEnabled)
                            } else if (soundEnabled) {
                                playSoundAlert()
                            }
                        }
                    }
                    else -> {
                        // Ignore unknown packets
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("DataRepository", "JSON Parsing error", e)
            }
        }
    }

    private fun startConnectionStateListener() {
        repositoryScope.launch {
            var lastConnectedAddress: String? = null
            bluetoothController.connectedDevice.collect { device ->
                if (device != null && device.connectionState == com.example.bluetoothchattingsystem.data.bluetooth.ConnectionState.CONNECTED) {
                    // Update database profiles on any connection emission to catch live name/avatar changes
                    syncPeerProfile(device.address, device.name ?: "Unknown", device.avatarId, device.identityFingerprint)
                    
                    if (lastConnectedAddress != device.address) {
                        lastConnectedAddress = device.address
                        println("DataRepository: Calling triggerSync for ${device.address}")
                        showConnectionNotification(device.name ?: "Unknown Device")
                        gossipSyncManager.triggerSync()
                        
                                                // Noise Protocol Initialization
                        sessionManager.endSession(device.address) // Clear stale sessions on reconnect
                        if (device.isClient) {
                            val msg1 = sessionManager.startHandshakeAsInitiator(device.address)
                            val payload = org.json.JSONObject().apply { put("t", "NOISE_MSG1"); put("p", android.util.Base64.encodeToString(msg1, android.util.Base64.NO_WRAP)) }.toString()
                            repositoryScope.launch {
                                delay(1000) // Give connection stability time
                                bluetoothController.sendMessage(payload)
                            }
                        } else {
                            sessionManager.startHandshakeAsResponder(device.address)
                        }
                        
                        // Broadcast profile immediately (legacy behavior kept to avoid breaking UI flow)
                        val localName = prefs.getString("settings_display_name", "") ?: ""
                        val cleanName = if (localName.isBlank()) bluetoothController.localDeviceName.value else localName
                        val localAvatarId = prefs.getInt("profile_avatar_id", 1)
                        val profilePacket = org.json.JSONObject().apply { put("t", "PROFILE_SYNC"); put("n", cleanName); put("a", localAvatarId) }.toString()
                        repositoryScope.launch {
                            delay(1200)
                            bluetoothController.sendMessage(profilePacket)
                        }
                    }
                } else if (device == null || device.connectionState == ConnectionState.DISCONNECTED) {
                    lastConnectedAddress = null
                }
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Aether Chat Messages"
            val descriptionText = "Notifications for incoming offline chat messages"
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(channelId, name, importance).apply {
                description = descriptionText
            }
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun showNotification(senderAddress: String, senderName: String, messageText: String, isSilent: Boolean = false) {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val intent = Intent(context, com.example.bluetoothchattingsystem.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("deep_link_address", senderAddress)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val largeIconBitmap = try {
            android.graphics.BitmapFactory.decodeResource(context.resources, R.drawable.logoo)
        } catch (e: Exception) {
            null
        }
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(senderName)
            .setContentText(messageText)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        if (isSilent) {
            builder.setSilent(true)
        }

        if (largeIconBitmap != null) {
            builder.setLargeIcon(largeIconBitmap)
        }

        // Unique ID per sender ensures notifications for the same sender overwrite each other
        val notificationId = senderAddress.hashCode()
        try {
            notificationManager.notify(notificationId, builder.build())
        } catch (e: Throwable) {
            android.util.Log.e("DataRepository", "Missing notification posting permission or test exception", e)
        }
    }

    fun getMessagesForDevice(address: String): Flow<List<MessageEntity>> {
        return messageDao.getMessagesForDevice(address)
    }

    fun startDiscovery() {
        bluetoothController.startDiscovery()
    }

    fun stopDiscovery() {
        bluetoothController.stopDiscovery()
    }

    fun connect(device: BluetoothDeviceDomain) {
        bluetoothController.connect(device)
    }

    fun disconnect() {
        bluetoothController.disconnect()
    }

    suspend fun sendChatMessage(text: String): Boolean {
        val currentDevice = connectedDevice.value ?: return false
        val timestamp = System.currentTimeMillis()
        
        val prefs = context.getSharedPreferences("bchat_prefs", Context.MODE_PRIVATE)
        val localName = prefs.getString("settings_display_name", "") ?: ""
        val cleanName = if (localName.isBlank()) bluetoothController.localDeviceName.value else localName
        val localAvatarId = prefs.getInt("profile_avatar_id", 1)
        
        val isEncrypted = sessionManager.getSession(currentDevice.address) != null
        
        val messageId = java.util.UUID.randomUUID().toString()
        val message = MessageEntity(
            senderAddress = currentDevice.address,
            peerId = currentDevice.address,
            messageId = messageId,
            senderName = currentDevice.name ?: "Unknown",
            messageText = text,
            timestamp = timestamp,
            isSent = true,
            status = com.example.bluetoothchattingsystem.data.local.MessageStatus.SENDING.name,
            sendAttempts = 0,
            avatarId = currentDevice.avatarId,
            isEncrypted = isEncrypted
        )
        messageDao.insertMessage(message)
        
        // Return true because it's successfully queued in outbox
        return true
    }

    suspend fun deleteChatMessage(message: MessageEntity) {
        // 1. Delete locally
        messageDao.deleteMessageById(message.id)
        
        // 2. Broadcast delete packet to peer
        val deletePacket = org.json.JSONObject().apply { put("t", "MESSAGE_DELETE"); put("id", message.messageId) }.toString()
        bluetoothController.sendMessage(deletePacket)
    }

    suspend fun editChatMessage(message: MessageEntity, newText: String) {
        // 1. Edit locally
        messageDao.updateMessageText(message.id, newText)
        
        // 2. Broadcast edit packet to peer
        val editPacket = org.json.JSONObject().apply { put("t", "MESSAGE_EDIT"); put("id", message.messageId); put("msg", newText) }.toString()
        bluetoothController.sendMessage(editPacket)
    }

    fun changeLocalDeviceName(name: String): Boolean {
        return bluetoothController.changeLocalDeviceName(name)
    }

    fun requestBluetoothEnable() {
        bluetoothController.onRequestBluetoothEnable?.invoke()
    }

    fun setBluetoothEnabled(enabled: Boolean) {
        bluetoothController.setBluetoothEnabled(enabled)
    }

    suspend fun deleteConversation(address: String) {
        messageDao.deleteConversation(address)
    }

    suspend fun deleteMessageById(messageId: Int): Int {
        return messageDao.deleteMessageById(messageId)
    }

    suspend fun updateMessageText(messageId: Int, newText: String): Int {
        return messageDao.updateMessageText(messageId, newText)
    }

    suspend fun wipeLocalVault() {
        messageDao.clearAllMessages()
    }

    suspend fun markConversationAsRead(senderAddress: String) {
        val unreadMessages = messageDao.getMessagesForDeviceSync(senderAddress).filter { !it.isSent && !it.isRead }
        messageDao.markConversationAsRead(senderAddress)
        
        // Broadcast READ receipts for the newly read messages
        for (msg in unreadMessages) {
            sendReadReceipt(msg.messageId)
        }
    }

    suspend fun sendReadReceipt(messageId: String) {
        val readPacket = org.json.JSONObject().apply { put("t", "MESSAGE_READ"); put("id", messageId) }.toString()
        bluetoothController.sendMessage(readPacket)
    }

    private fun showConnectionNotification(deviceName: String) {
        repositoryScope.launch(kotlinx.coroutines.Dispatchers.Main) {
            try {
                android.widget.Toast.makeText(context, "Connected to $deviceName", android.widget.Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                android.util.Log.e("DataRepository", "Failed to show connection toast", e)
            }
        }
    }

    private fun playSoundAlert() {
        try {
            val notificationUri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
            val ringtone = android.media.RingtoneManager.getRingtone(context, notificationUri)
            ringtone?.play()
        } catch (e: Exception) {
            Log.e("DataRepository", "Failed to play notification sound", e)
        }
    }

    private fun playInChatSoundAlert() {
        try {
            val mediaPlayer = android.media.MediaPlayer.create(context, R.raw.pop)
            mediaPlayer?.setOnCompletionListener { it.release() }
            mediaPlayer?.start()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun clearNotificationForAddress(address: String) {
        try {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.cancel(address.hashCode())
        } catch (e: Exception) {
            Log.e("DataRepository", "Failed to clear notification", e)
        }
    }

    suspend fun sendImageChatMessage(base64Data: String): Boolean {
        val currentDevice = connectedDevice.value ?: return false
        val timestamp = System.currentTimeMillis()
        
        val filename = "bchat_img_${timestamp}.jpg"
        val localFile = java.io.File(context.cacheDir, filename)
        try {
            val bytes = android.util.Base64.decode(base64Data, android.util.Base64.NO_WRAP)
            localFile.writeBytes(bytes)
        } catch (e: Exception) {
            Log.e("DataRepository", "Failed to save outgoing image file", e)
            return false
        }
        
        val localImagePath = "image:file://${localFile.absolutePath}"
        
        val transferId = java.util.UUID.randomUUID().toString()
        val task = com.example.bluetoothchattingsystem.data.bluetooth.FileTransferTask(
            transferId = transferId,
            uri = null,
            base64Data = base64Data,
            filename = filename,
            size = base64Data.length.toLong(),
            recipientID = currentDevice.address,
            timestamp = timestamp
        )
        fileTransferQueue.enqueue(task)
        
        val message = MessageEntity(
            senderAddress = currentDevice.address,
            peerId = currentDevice.address,
            messageId = transferId,
            senderName = currentDevice.name ?: "Unknown",
            messageText = localImagePath,
            timestamp = timestamp,
            isSent = true,
            status = com.example.bluetoothchattingsystem.data.local.MessageStatus.SENT.name,
            avatarId = currentDevice.avatarId,
            isDelivered = false
        )
        messageDao.insertMessage(message)
        
        return true
    }

    suspend fun sendAudioChatMessage(base64Data: String): Boolean {
        val currentDevice = connectedDevice.value ?: return false
        val timestamp = System.currentTimeMillis()
        
        val filename = "bchat_audio_${timestamp}.m4a"
        val localFile = java.io.File(context.cacheDir, filename)
        try {
            val bytes = android.util.Base64.decode(base64Data, android.util.Base64.NO_WRAP)
            localFile.writeBytes(bytes)
        } catch (e: Exception) {
            Log.e("DataRepository", "Failed to save outgoing audio file", e)
            return false
        }
        
        val localAudioPath = "audio:file://${localFile.absolutePath}"
        
        val transferId = java.util.UUID.randomUUID().toString()
        val task = com.example.bluetoothchattingsystem.data.bluetooth.FileTransferTask(
            transferId = transferId,
            uri = null,
            base64Data = base64Data,
            filename = filename,
            size = base64Data.length.toLong(),
            recipientID = currentDevice.address,
            timestamp = timestamp,
            type = "AUDIO_TRANSFER"
        )
        fileTransferQueue.enqueue(task)
        
        val message = MessageEntity(
            senderAddress = currentDevice.address,
            peerId = currentDevice.address,
            messageId = transferId,
            senderName = currentDevice.name ?: "Unknown",
            messageText = localAudioPath,
            timestamp = timestamp,
            isSent = true,
            status = com.example.bluetoothchattingsystem.data.local.MessageStatus.SENT.name,
            avatarId = currentDevice.avatarId,
            isDelivered = false
        )
        messageDao.insertMessage(message)
        
        return true
    }

    suspend fun sendOfflineCourierMessage(recipientAddress: String, text: String): Boolean {
        // Store the message as courier payload for offline delivery via store-and-forward
        val timestamp = System.currentTimeMillis()
        val prefs = context.getSharedPreferences("bchat_prefs", Context.MODE_PRIVATE)
        val localName = prefs.getString("settings_display_name", "") ?: ""
        val cleanName = if (localName.isBlank()) bluetoothController.localDeviceName.value else localName
        val localAvatarId = prefs.getInt("profile_avatar_id", 1)
        val messageId = java.util.UUID.randomUUID().toString()
        val message = MessageEntity(
            senderAddress = recipientAddress,
            peerId = recipientAddress,
            messageId = messageId,
            senderName = cleanName,
            messageText = text,
            timestamp = timestamp,
            isSent = true,
            avatarId = localAvatarId,
            status = com.example.bluetoothchattingsystem.data.local.MessageStatus.COURIER_QUEUED.name
        )
        messageDao.insertMessage(message)
        
        // Actually queue the courier drop
        val myMac = prefs.getString("local_mac_address", bluetoothController.myPeerID) ?: bluetoothController.myPeerID
        val rawPayload = org.json.JSONObject().apply { put("t", "COURIER"); put("id", message.id); put("to", recipientAddress); put("from", myMac); put("n", cleanName); put("a", localAvatarId); put("msg", text) }.toString()
        
        val peer = peerDao?.getPeerByAddress(recipientAddress)
        val targetIdentity = peer?.identityFingerprint ?: recipientAddress
        
        courierStore.storeForForwarding(message.id.toString(), rawPayload, targetIdentity)
        
        return true
    }


    suspend fun deleteChatMessage(id: Int) {
        messageDao.deleteMessageById(id)
    }

    suspend fun editChatMessage(id: Int, text: String) {
        messageDao.updateMessageText(id, text)
    }

    suspend fun resolvePeerIdentity(device: BluetoothDeviceDomain) {
        val fingerprint = device.identityFingerprint ?: return
        val existingPeer = peerDao?.getPeerByFingerprint(fingerprint)
        if (existingPeer != null && !existingPeer.address.equals(device.address, ignoreCase = true)) {
            val oldAddress = existingPeer.address
            val newAddress = device.address
            messageDao.updatePeerId(oldAddress, newAddress)
            peerDao?.deletePeer(existingPeer)
            peerDao?.insertPeer(existingPeer.copy(address = newAddress))
            android.util.Log.d("DataRepository", "Migrated peer identity from $oldAddress to $newAddress")
        }
    }

    suspend fun syncPeerProfile(address: String, name: String, avatarId: Int, fingerprint: String? = null) {
        val existing = peerDao?.getPeerByAddress(address)
        if (existing != null) {
            val updatedFingerprint = fingerprint ?: existing.identityFingerprint
            peerDao?.updatePeer(existing.copy(name = name, avatarId = avatarId, identityFingerprint = updatedFingerprint))
        } else {
            peerDao?.insertPeer(
                com.example.bluetoothchattingsystem.data.local.PeerEntity(
                    address = address,
                    name = name,
                    avatarId = avatarId,
                    identityFingerprint = fingerprint
                )
            )
        }
        messageDao.updateSenderProfile(address, name, avatarId)
    }

    suspend fun markPeerVerified(address: String, isVerified: Boolean) {
        val existing = peerDao?.getPeerByAddress(address)
        if (existing != null) {
            peerDao?.updatePeer(existing.copy(isVerified = isVerified))
        } else {
            val device = connectedDevice.value
            peerDao?.insertPeer(
                com.example.bluetoothchattingsystem.data.local.PeerEntity(
                    address = address,
                    name = device?.name ?: address,
                    avatarId = device?.avatarId ?: 1,
                    isVerified = isVerified
                )
            )
        }
    }

    suspend fun togglePeerFavorite(address: String, isFavorite: Boolean) {
        val existing = peerDao?.getPeerByAddress(address)
        if (existing != null) {
            peerDao?.updatePeer(existing.copy(isFavorite = isFavorite))
        } else {
            val device = connectedDevice.value
            peerDao?.insertPeer(
                com.example.bluetoothchattingsystem.data.local.PeerEntity(
                    address = address,
                    name = device?.name ?: address,
                    avatarId = device?.avatarId ?: 1,
                    isFavorite = isFavorite
                )
            )
        }
    }

    suspend fun togglePeerBlocked(address: String, isBlocked: Boolean) {
        val existing = peerDao?.getPeerByAddress(address)
        if (existing != null) {
            peerDao?.updatePeer(existing.copy(isBlocked = isBlocked))
        } else {
            val device = connectedDevice.value
            peerDao?.insertPeer(
                com.example.bluetoothchattingsystem.data.local.PeerEntity(
                    address = address,
                    name = device?.name ?: address,
                    avatarId = device?.avatarId ?: 1,
                    isBlocked = isBlocked
                )
            )
        }
    }

    fun sendImageChatMessage(address: String, imageUri: String) {
        // Dummy implementation
    }

    fun startLiveAudioStream() {
        audioStreamer.startStreaming()
    }

    fun stopLiveAudioStream() {
        audioStreamer.stopStreaming()
    }

}
