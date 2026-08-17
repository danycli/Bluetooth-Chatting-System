package com.example.bluetoothchattingsystem.ui.screens

import com.example.bluetoothchattingsystem.R
import androidx.compose.ui.res.stringResource

import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures

import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Mic


import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Delete
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults

import androidx.compose.runtime.DisposableEffect
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bluetoothchattingsystem.data.bluetooth.ConnectionState
import com.example.bluetoothchattingsystem.data.local.MessageEntity
import com.example.bluetoothchattingsystem.data.local.MessageStatus
import com.example.bluetoothchattingsystem.theme.AlertRed
import com.example.bluetoothchattingsystem.theme.IceLatte
import com.example.bluetoothchattingsystem.theme.LatteDark
import com.example.bluetoothchattingsystem.theme.NearBlack
import com.example.bluetoothchattingsystem.theme.SoftWhite
import com.example.bluetoothchattingsystem.theme.TheMint
import com.example.bluetoothchattingsystem.ui.ChatViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    chatViewModel: ChatViewModel,
    peerAddress: String,
    peerName: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Sync Viewmodel target peer and start auto-reconnection
    DisposableEffect(peerAddress) {
        chatViewModel.setPeerAddress(peerAddress)
        chatViewModel.monitorAndReconnect(peerAddress, peerName)
        onDispose {
            chatViewModel.clearPeerAddress()
        }
    }

    val messages by chatViewModel.messages.collectAsStateWithLifecycle()
    val typedText by chatViewModel.typedText.collectAsStateWithLifecycle()
    val isSendingImage by chatViewModel.isSendingImage.collectAsStateWithLifecycle()
    val connectedDevice by chatViewModel.connectedDevice.collectAsStateWithLifecycle()

    val context = androidx.compose.ui.platform.LocalContext.current
    
    androidx.compose.runtime.LaunchedEffect(chatViewModel) {
        chatViewModel.errorEvent.collect { errorMessage ->
            android.widget.Toast.makeText(context, errorMessage, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    
    var hasMicPermission by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    val micPermissionMsg = stringResource(R.string.mic_permission_required)

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasMicPermission = isGranted
        if (!isGranted) {
            android.widget.Toast.makeText(context, micPermissionMsg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
        onResult = { uri ->
            if (uri != null) {
                chatViewModel.sendImageMessage(uri, context)
            }
        }
    )
    val scannedDevices by chatViewModel.scannedDevices.collectAsStateWithLifecycle()
    val peers by chatViewModel.peers.collectAsStateWithLifecycle()

    val isConnected = connectedDevice != null && connectedDevice!!.address.equals(peerAddress, ignoreCase = true) && connectedDevice!!.connectionState == ConnectionState.CONNECTED
    val isConnecting = connectedDevice != null && connectedDevice!!.address.equals(peerAddress, ignoreCase = true) && connectedDevice!!.connectionState == ConnectionState.CONNECTING

    val peerDisplayName = remember(connectedDevice, peers, peerName) {
        val device = connectedDevice
        if (device != null && device.address.equals(peerAddress, ignoreCase = true) && !device.name.isNullOrBlank()) {
            device.name
        } else {
            peers.find { it.address == peerAddress }?.name ?: peerName
        }
    }
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    // Dialog state for edit/delete message actions
    var showEditDialog by remember { mutableStateOf(false) }
    var editingMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var editDialogText by remember { mutableStateOf("") }

    var showDeleteDialog by remember { mutableStateOf(false) }
    var deletingMessage by remember { mutableStateOf<MessageEntity?>(null) }

    var activePreviewImagePath by remember { mutableStateOf<String?>(null) }
    
    var isVoiceNoteLocked by remember { mutableStateOf(false) }
    var voiceNoteDurationSeconds by remember { mutableStateOf(0) }
    
    LaunchedEffect(isVoiceNoteLocked) {
        if (isVoiceNoteLocked) {
            voiceNoteDurationSeconds = 0
            while (true) {
                kotlinx.coroutines.delay(1000)
                voiceNoteDurationSeconds++
            }
        }
    }

    // Scroll to last message when new messages arrive
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // User Avatar with custom profile mockup picture
                        val peerAvatarId = remember(connectedDevice, scannedDevices, peers) {
                            val device = connectedDevice
                            if (device != null && device.address.equals(peerAddress, ignoreCase = true)) {
                                device.avatarId
                            } else {
                                val scanned = scannedDevices.find { it.address.equals(peerAddress, ignoreCase = true) }
                                if (scanned != null) {
                                    scanned.avatarId
                                } else {
                                    peers.find { it.address == peerAddress }?.avatarId ?: 1
                                }
                            }
                        }
                        val peerAvatar = getAvatarById(peerAvatarId)
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(peerAvatar.backgroundColor)
                                .border(1.dp, if (isConnected) TheMint else Color.Transparent, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = peerAvatar.icon,
                                contentDescription = stringResource(R.string.peer_avatar),
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column {
                            Text(
                                text = peerDisplayName,
                                color = NearBlack,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                            // Connection State Info Subtitle
                            Row(
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (isConnected) TheMint else if (isConnecting) TheMint else AlertRed)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (isConnected) "Connected" else if (isConnecting) "Connecting..." else "Disconnected",
                                    color = if (isConnected) TheMint else if (isConnecting) TheMint else LatteDark,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.go_back),
                            tint = NearBlack
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = IceLatte
                )
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = SoftWhite
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                // Reconnecting Warning Banner (Visible when disconnected or connecting)
                AnimatedVisibility(
                    visible = !isConnected,
                    enter = expandVertically(),
                    exit = shrinkVertically()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFFFFF2D6))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isConnecting) {
                                CircularProgressIndicator(
                                    color = Color(0xFFB25E00),
                                    strokeWidth = 1.5.dp,
                                    modifier = Modifier.size(12.dp)
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(AlertRed)
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isConnecting) "Re-establishing link..." else "Link dropped. Auto-reconnecting...",
                                color = Color(0xFFB25E00),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Message History Thread list
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(messages) { message ->
                                MessageBubble(
                                    message = message,
                                    onEditClick = { msg ->
                                        editingMessage = msg
                                        editDialogText = msg.messageText
                                        showEditDialog = true
                                    },
                                    onDeleteClick = { msg ->
                                        deletingMessage = msg
                                        showDeleteDialog = true
                                    },
                                    onImageClick = { path ->
                                        activePreviewImagePath = path
                                    }
                                )
                    }
                }

                // Chat Input Bar (only active when connected)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(IceLatte)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isSendingImage) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier
                                .padding(8.dp)
                                .size(24.dp),
                            color = TheMint,
                            strokeWidth = 2.dp
                        )
                    } else if (isVoiceNoteLocked) {
                        IconButton(
                            onClick = {
                                isVoiceNoteLocked = false
                                chatViewModel.cancelVoiceNoteFile(context)
                            },
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "Cancel Voice Note", tint = Color.Red)
                        }
                        
                        Text(
                            text = String.format(java.util.Locale.US, "%02d:%02d", voiceNoteDurationSeconds / 60, voiceNoteDurationSeconds % 60),
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                            color = Color.Red,
                            fontWeight = FontWeight.Bold
                        )
                        
                        IconButton(
                            onClick = {
                                isVoiceNoteLocked = false
                                chatViewModel.stopVoiceNoteAndSend(context)
                            },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(TheMint)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send Voice Note", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    } else {
                        if (typedText.isBlank()) {
                            IconButton(
                                onClick = {
                                    imagePickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                enabled = isConnected
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AddCircle,
                                    contentDescription = stringResource(R.string.attach_file),
                                    tint = if (isConnected) TheMint else LatteDark
                                )
                            }
                        }

                        OutlinedTextField(
                            value = typedText,
                            onValueChange = { chatViewModel.updateTypedText(it) },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text(stringResource(R.string.message), color = NearBlack.copy(alpha = 0.5f)) },
                            shape = RoundedCornerShape(24.dp),
                            enabled = !isSendingImage,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = Color.White,
                                unfocusedContainerColor = Color.White,
                                focusedBorderColor = LatteDark,
                                unfocusedBorderColor = LatteDark,
                                focusedTextColor = NearBlack,
                                unfocusedTextColor = NearBlack
                            ),
                            maxLines = 4,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = {
                                chatViewModel.sendCurrentMessage()
                            })
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        if (typedText.isNotBlank()) {
                            IconButton(
                                onClick = { chatViewModel.sendCurrentMessage() },
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(if (!isSendingImage) TheMint else LatteDark),
                                enabled = !isSendingImage
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = stringResource(R.string.send_packet),
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        } else {
                            var isPressed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                            var pressStartTime by remember { mutableStateOf(0L) }
                            
                            Box(
                                contentAlignment = androidx.compose.ui.Alignment.Center,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(if (isConnected && !isSendingImage) (if (isPressed) Color.Red else TheMint) else LatteDark)
                                    .pointerInput(isConnected && !isSendingImage) {
                                        if (!isConnected || isSendingImage) return@pointerInput
                                        awaitPointerEventScope {
                                            while (true) {
                                                val down = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Main)
                                                if (down.changes.any { it.pressed }) {
                                                    if (!hasMicPermission) {
                                                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                        continue
                                                    }
                                                    isPressed = true
                                                    
                                                    var upEvent = false
                                                    var pttStarted = false
                                                    
                                                    withTimeoutOrNull(300L) {
                                                        while (!upEvent) {
                                                            val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Main)
                                                            if (event.changes.all { !it.pressed }) {
                                                                upEvent = true
                                                            }
                                                        }
                                                    }
                                                    
                                                    if (!upEvent) {
                                                        pttStarted = true
                                                        chatViewModel.startLivePtt(context)
                                                        while (!upEvent) {
                                                            val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Main)
                                                            if (event.changes.all { !it.pressed }) {
                                                                upEvent = true
                                                            }
                                                        }
                                                    }
                                                    
                                                    isPressed = false
                                                    if (pttStarted) {
                                                        chatViewModel.stopLivePtt(context)
                                                    } else {
                                                        chatViewModel.startVoiceNoteFile(context)
                                                        isVoiceNoteLocked = true
                                                    }
                                                }
                                            }
                                        }
                                    }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Mic,
                                    contentDescription = "Record Voice Note",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Edit Alert Dialog
            if (showEditDialog && editingMessage != null) {
                AlertDialog(
                    onDismissRequest = { 
                        showEditDialog = false 
                        editingMessage = null
                    },
                    title = { Text(stringResource(R.string.edit_message), fontWeight = FontWeight.Bold, color = NearBlack) },
                    text = {
                        OutlinedTextField(
                            value = editDialogText,
                            onValueChange = { editDialogText = it },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = TheMint,
                                unfocusedBorderColor = LatteDark,
                                focusedTextColor = NearBlack,
                                unfocusedTextColor = NearBlack
                            )
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                editingMessage?.let { msg ->
                                    chatViewModel.editMessage(msg.id, editDialogText)
                                }
                                showEditDialog = false
                                editingMessage = null
                            }
                        ) {
                            Text(stringResource(R.string.save), color = TheMint, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { 
                                showEditDialog = false 
                                editingMessage = null
                            }
                        ) {
                            Text(stringResource(R.string.cancel), color = LatteDark)
                        }
                    },
                    containerColor = Color.White,
                    shape = RoundedCornerShape(16.dp)
                )
            }

            // Delete Confirmation Dialog
            if (showDeleteDialog && deletingMessage != null) {
                AlertDialog(
                    onDismissRequest = { 
                        showDeleteDialog = false 
                        deletingMessage = null
                    },
                    title = { Text(stringResource(R.string.delete_message), fontWeight = FontWeight.Bold, color = NearBlack) },
                    text = { Text("Are you sure you want to delete this message? This action is permanent and cannot be undone locally.", color = NearBlack.copy(alpha = 0.8f)) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                deletingMessage?.let { msg ->
                                    chatViewModel.deleteMessage(msg.id)
                                }
                                showDeleteDialog = false
                                deletingMessage = null
                            }
                        ) {
                            Text(stringResource(R.string.delete), color = AlertRed, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { 
                                showDeleteDialog = false 
                                deletingMessage = null
                            }
                        ) {
                            Text(stringResource(R.string.cancel), color = LatteDark)
                        }
                    },
                    containerColor = Color.White,
                    shape = RoundedCornerShape(16.dp)
                )
            }

            // Full Screen Image Preview Dialog
            if (activePreviewImagePath != null) {
                val path = activePreviewImagePath!!.substringAfter("image:file://")
                val file = java.io.File(path)
                val bitmap = remember(path) {
                    try {
                        if (file.exists()) {
                            android.graphics.BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
                        } else null
                    } catch (e: Exception) {
                        null
                    }
                }
                
                if (bitmap != null) {
                    AlertDialog(
                        onDismissRequest = { activePreviewImagePath = null },
                        title = null,
                        text = {
                            androidx.compose.foundation.Image(
                                bitmap = bitmap,
                                contentDescription = stringResource(R.string.full_preview),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(280.dp)
                                    .clip(RoundedCornerShape(12.dp)),
                                contentScale = androidx.compose.ui.layout.ContentScale.Fit
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { activePreviewImagePath = null }) {
                                Text(stringResource(R.string.close), color = TheMint, fontWeight = FontWeight.Bold)
                            }
                        },
                        containerColor = Color.White,
                        shape = RoundedCornerShape(16.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    message: MessageEntity,
    onEditClick: (MessageEntity) -> Unit,
    onDeleteClick: (MessageEntity) -> Unit,
    onImageClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val isSent = message.isSent
    val bubbleShape = if (isSent) {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp)
    } else {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp)
    }

    val bubbleBg = if (isSent) TheMint else IceLatte
    val textColor = if (isSent) Color.White else NearBlack
    val horizontalArrangement = if (isSent) Arrangement.End else Arrangement.Start

    val formattedTime = remember(message.timestamp) {
        val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
        sdf.format(Date(message.timestamp))
    }

    var showContextDropdown by remember { mutableStateOf(false) }

    val isImage = message.messageText.startsWith("image:file://")
    val isAudio = message.messageText.startsWith("audio:file://")
    
    val currentContext = androidx.compose.ui.platform.LocalContext.current
    val imageBitmap = remember(message.messageText) {
        try {
            if (isImage) {
                val path = message.messageText.substringAfter("image:file://")
                val file = java.io.File(path)
                if (file.exists()) {
                    val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
                    bitmap?.asImageBitmap()
                } else {
                    null
                }
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = horizontalArrangement
    ) {
        Column(
            horizontalAlignment = if (isSent) Alignment.End else Alignment.Start,
            modifier = Modifier.fillMaxWidth(0.75f)
        ) {
            Box {
                Box(
                    modifier = Modifier
                        .clip(bubbleShape)
                        .background(bubbleBg)
                        .combinedClickable(
                            onClick = { /* normal click - no action */ },
                            onLongClick = { showContextDropdown = true }
                        )
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    if (isAudio) {
                        var isPlaying by remember { mutableStateOf(false) }
                        val mediaPlayer = remember { android.media.MediaPlayer() }
                        DisposableEffect(Unit) {
                            onDispose {
                                mediaPlayer.release()
                            }
                        }
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            IconButton(onClick = {
                                if (isPlaying) {
                                    mediaPlayer.pause()
                                    isPlaying = false
                                } else {
                                    try {
                                        mediaPlayer.reset()
                                        val path = message.messageText.substringAfter("audio:file://")
                                        val file = java.io.File(path)
                                        if (file.exists()) {
                                            mediaPlayer.setDataSource(file.absolutePath)
                                            mediaPlayer.prepare()
                                            mediaPlayer.start()
                                            isPlaying = true
                                            mediaPlayer.setOnCompletionListener {
                                                isPlaying = false
                                            }
                                        } else {
                                            android.widget.Toast.makeText(currentContext, currentContext.getString(R.string.audio_file_not_found), android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                    }
                                }
                            }) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = stringResource(R.string.play_pause_audio),
                                    tint = textColor
                                )
                            }
                            Text(stringResource(R.string.voice_note_label), color = textColor, fontSize = 14.sp)
                        }
                    } else if (isImage) {
                        if (imageBitmap != null) {
                            androidx.compose.foundation.Image(
                                bitmap = imageBitmap,
                                contentDescription = stringResource(R.string.image_attachment),
                                modifier = Modifier
                                    .fillMaxWidth(0.9f)
                                    .height(160.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onImageClick(message.messageText) },
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop
                            )
                        } else {
                            Text(text = stringResource(R.string.image_attachment_missing),
                                color = textColor.copy(alpha = 0.6f),
                                fontSize = 14.sp,
                                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic
                            )
                        }
                    } else {
                        Text(
                            text = message.messageText,
                            color = textColor,
                            fontSize = 14.sp,
                            lineHeight = 20.sp
                        )
                    }
                }

                DropdownMenu(
                    expanded = showContextDropdown,
                    onDismissRequest = { showContextDropdown = false }
                ) {
                    if (isSent) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.edit_message), color = NearBlack) },
                            onClick = {
                                showContextDropdown = false
                                onEditClick(message)
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete_message), color = AlertRed) },
                        onClick = {
                            showContextDropdown = false
                            onDeleteClick(message)
                        }
                    )
                }
            }
            
            Spacer(modifier = Modifier.height(2.dp))

            // Message Meta Timestamp + Delivery Ticks
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formattedTime,
                    color = NearBlack.copy(alpha = 0.4f),
                    fontSize = 10.sp
                )
                if (isSent) {
                    Spacer(modifier = Modifier.width(4.dp))
                    when (message.messageStatus) {
                        MessageStatus.SENDING -> {
                            // Clock: message is in BLE transmit queue
                            Text(
                                text = "\u23F3", // hourglass emoji
                                fontSize = 10.sp,
                                color = NearBlack.copy(alpha = 0.4f)
                            )
                        }
                        MessageStatus.SENT -> {
                            // Single grey check: bytes left our radio
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = stringResource(R.string.sent),
                                tint = NearBlack.copy(alpha = 0.4f),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        MessageStatus.DELIVERED -> {
                            // Double grey checks: peer stored it in DB
                            Box(modifier = Modifier.width(20.dp).height(14.dp)) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = NearBlack.copy(alpha = 0.45f),
                                    modifier = Modifier.size(13.dp).align(Alignment.CenterStart)
                                )
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = stringResource(R.string.delivered),
                                    tint = NearBlack.copy(alpha = 0.45f),
                                    modifier = Modifier.size(13.dp).align(Alignment.CenterEnd)
                                )
                            }
                        }
                        MessageStatus.READ -> {
                            // Double mint checks: peer opened the conversation
                            Box(modifier = Modifier.width(20.dp).height(14.dp)) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = Color(0xFF34B7F1),
                                    modifier = Modifier.size(13.dp).align(Alignment.CenterStart)
                                )
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = stringResource(R.string.read),
                                    tint = Color(0xFF34B7F1),
                                    modifier = Modifier.size(13.dp).align(Alignment.CenterEnd)
                                )
                            }
                        }
                        MessageStatus.COURIER_QUEUED -> {
                            Icon(
                                imageVector = Icons.Filled.MailOutline,
                                contentDescription = stringResource(R.string.queued_in_courier),
                                tint = NearBlack.copy(alpha = 0.4f),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        MessageStatus.COURIER_DROPPED -> {
                            Icon(
                                imageVector = Icons.Filled.MailOutline,
                                contentDescription = stringResource(R.string.dropped_by_courier),
                                tint = TheMint,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
