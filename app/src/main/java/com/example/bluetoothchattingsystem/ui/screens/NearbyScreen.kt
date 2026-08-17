package com.example.bluetoothchattingsystem.ui.screens

import com.example.bluetoothchattingsystem.R
import androidx.compose.ui.res.stringResource


import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bluetoothchattingsystem.data.bluetooth.BluetoothDeviceDomain
import com.example.bluetoothchattingsystem.data.bluetooth.ConnectionState
import com.example.bluetoothchattingsystem.theme.AlertRed
import com.example.bluetoothchattingsystem.theme.IceLatte
import com.example.bluetoothchattingsystem.theme.LatteDark
import com.example.bluetoothchattingsystem.theme.NearBlack
import com.example.bluetoothchattingsystem.theme.SoftWhite
import com.example.bluetoothchattingsystem.theme.TheMint
import com.example.bluetoothchattingsystem.ui.BluetoothViewModel
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearbyScreen(
    viewModel: BluetoothViewModel,
    chatViewModel: com.example.bluetoothchattingsystem.ui.ChatViewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
    onDeviceClick: (BluetoothDeviceDomain) -> Unit,
    onVerifyClick: (String, String, String) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    val scannedDevices by viewModel.scannedDevices.collectAsStateWithLifecycle()
    val connectedDevice by viewModel.connectedDevice.collectAsStateWithLifecycle()
    val isBluetoothEnabled by viewModel.isBluetoothEnabled.collectAsStateWithLifecycle()
    val peers by chatViewModel.peers.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("bchat_prefs", android.content.Context.MODE_PRIVATE) }
    var trustedNodes by remember { mutableStateOf(prefs.getStringSet("trusted_nodes", emptySet()) ?: emptySet()) }

    var isRefreshing by remember { mutableStateOf(false) }
    var selectedDeviceOptions by remember { mutableStateOf<BluetoothDeviceDomain?>(null) }
    var showCourierDialogFor by remember { mutableStateOf<BluetoothDeviceDomain?>(null) }
    val pullToRefreshState = rememberPullToRefreshState()

    var infoDevice by remember { mutableStateOf<BluetoothDeviceDomain?>(null) }
    var isFavorite by remember { mutableStateOf(false) }

    // Trigger scan on entering screen
    LaunchedEffect(isBluetoothEnabled) {
        if (isBluetoothEnabled) {
            viewModel.startScan()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val autoScan = prefs.getBoolean("settings_auto_scan", false)
            if (!autoScan) {
                viewModel.stopScan()
            }
        }
    }

    LaunchedEffect(isRefreshing) {
        if (isRefreshing) {
            viewModel.startScan()
            kotlinx.coroutines.delay(1500)
            isRefreshing = false
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize().statusBarsPadding(),
        topBar = {
            TopAppBar(
                title = {
                    Text(text = stringResource(R.string.radar_discovery),
                        color = NearBlack,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isBluetoothEnabled) TheMint else LatteDark)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        IconButton(onClick = { viewModel.setBluetoothEnabled(!isBluetoothEnabled) }) {
                            Canvas(modifier = Modifier.size(20.dp)) {
                                val w = size.width
                                val h = size.height
                                val path = androidx.compose.ui.graphics.Path().apply {
                                    moveTo(w * 0.5f, h * 0.1f)
                                    lineTo(w * 0.5f, h * 0.9f)
                                    lineTo(w * 0.75f, h * 0.65f)
                                    lineTo(w * 0.25f, h * 0.35f)
                                    lineTo(w * 0.75f, h * 0.35f)
                                    lineTo(w * 0.5f, h * 0.1f)
                                }
                                drawPath(
                                    path,
                                    color = if (isBluetoothEnabled) TheMint else LatteDark,
                                    style = Stroke(width = 2.5f.dp.toPx())
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = IceLatte
                )
            )
        },
        floatingActionButton = {
            if (isBluetoothEnabled) {
                FloatingActionButton(
                    onClick = { viewModel.startScan() },
                    containerColor = TheMint,
                    contentColor = Color.White,
                    shape = CircleShape,
                    modifier = Modifier.padding(bottom = 16.dp, end = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.scan_devices),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        },
        containerColor = IceLatte
    ) { paddingValues ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            state = pullToRefreshState,
            onRefresh = { isRefreshing = true },
            modifier = Modifier.fillMaxSize().padding(paddingValues)
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                if (!isBluetoothEnabled) {
                    BluetoothOffEmptyState(
                        onEnableClick = { viewModel.requestBluetoothEnable() }
                    )
                } else {
                    // Pulsing sweep rings
                    RadarScanSection(scannedCount = scannedDevices.size)

                    if (scannedDevices.isEmpty()) {
                        // Skeleton loader cards while list is scanning empty
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            repeat(3) {
                                ShimmerDeviceCard()
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(scannedDevices) { device ->
                                val currentConnected = connectedDevice
                                val isThisConnected = currentConnected != null && (
                                    currentConnected.address.equals(device.address, ignoreCase = true) || 
                                    (currentConnected.name != null && device.name != null && currentConnected.name.startsWith(device.name) && currentConnected.avatarId == device.avatarId)
                                )
                                val deviceWithConnectionState = if (isThisConnected) currentConnected!! else device
                                val peer = peers.find { it.address == deviceWithConnectionState.address }
                                val isTrusted = peer?.isFavorite == true

                                DeviceListItemCard(
                                    device = deviceWithConnectionState,
                                    isTrusted = isTrusted,
                                    onClick = {
                                        if (deviceWithConnectionState.connectionState == ConnectionState.CONNECTED) {
                                            onDeviceClick(deviceWithConnectionState)
                                        } else {
                                            viewModel.showPairingDialog(deviceWithConnectionState)
                                        }
                                    },
                                    onLongClick = {
                                        selectedDeviceOptions = deviceWithConnectionState
                                    }
                                )
                            }
                            item {
                                Spacer(modifier = Modifier.height(72.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(infoDevice) {
        if (infoDevice != null) {
            isFavorite = trustedNodes.contains(infoDevice!!.address)
        }
    }

    // Courier Drop Dialog
    if (showCourierDialogFor != null) {
        val device = showCourierDialogFor!!
        var courierText by remember { mutableStateOf("") }
        
        AlertDialog(
            onDismissRequest = { showCourierDialogFor = null },
            title = {
                Text(
                    text = stringResource(R.string.drop_envelope_for, device.name ?: "Unknown"),
                    fontWeight = FontWeight.Bold,
                    color = NearBlack
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.courier_queue_disclaimer), color = NearBlack.copy(alpha = 0.7f), fontSize = 14.sp)
                    androidx.compose.material3.OutlinedTextField(
                        value = courierText,
                        onValueChange = { courierText = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.enter_message), color = NearBlack.copy(alpha = 0.5f)) },
                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color.White,
                            unfocusedContainerColor = Color.White,
                            focusedBorderColor = LatteDark,
                            unfocusedBorderColor = LatteDark,
                            focusedTextColor = NearBlack,
                            unfocusedTextColor = NearBlack
                        ),
                        maxLines = 4
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        chatViewModel.sendCourierDrop(device.address, courierText)
                        showCourierDialogFor = null
                        android.widget.Toast.makeText(context, context.getString(R.string.envelope_dropped_toast), android.widget.Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = TheMint),
                    enabled = courierText.isNotBlank()
                ) {
                    Text(stringResource(R.string.drop_courier_envelope), color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCourierDialogFor = null }) {
                    Text(stringResource(R.string.cancel), color = LatteDark)
                }
            }
        )
    }

    // Long Press Device Info Alert dialog
    if (infoDevice != null) {
        val liveDevice = scannedDevices.find { it.address == infoDevice!!.address } ?: infoDevice!!
        val rssi = liveDevice.rssi
        val distance = remember(rssi) {
            val calculated = Math.pow(10.0, (-69 - rssi) / 20.0)
            String.format(Locale.US, "%.1f meters", calculated)
        }

        AlertDialog(
            onDismissRequest = { infoDevice = null },
            title = { Text(liveDevice.name ?: "Unnamed Device", fontWeight = FontWeight.Bold, color = NearBlack) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(stringResource(R.string.mac_address_format, liveDevice.address), fontSize = 13.sp, color = NearBlack)
                    Text(stringResource(R.string.signal_strength_format, rssi), fontSize = 13.sp, color = NearBlack)
                    Text(stringResource(R.string.estimated_distance_format, distance), fontSize = 13.sp, color = NearBlack)
                    Text("Last Discovered: Just now (Active discovery scan)", fontSize = 13.sp, color = NearBlack.copy(alpha = 0.6f))
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.add_to_trusted_nodes), fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        androidx.compose.material3.Switch(
                            checked = isFavorite,
                            onCheckedChange = { checked ->
                                isFavorite = checked
                                val newSet = trustedNodes.toMutableSet()
                                if (checked) {
                                    newSet.add(liveDevice.address)
                                } else {
                                    newSet.remove(liveDevice.address)
                                }
                                prefs.edit().putStringSet("trusted_nodes", newSet).apply()
                                trustedNodes = newSet
                            },
                            colors = androidx.compose.material3.SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = TheMint
                            )
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { infoDevice = null }) {
                    Text(stringResource(R.string.done), color = TheMint, fontWeight = FontWeight.Bold)
                }
            },
            containerColor = Color.White,
            shape = RoundedCornerShape(16.dp)
        )
    }

    if (selectedDeviceOptions != null) {
        val device = selectedDeviceOptions!!
        val peer = peers.find { it.address == device.address }
        val isFavorite = peer?.isFavorite == true
        val isBlocked = peer?.isBlocked == true
        val isVerified = peer?.isVerified == true

        AlertDialog(
            onDismissRequest = { selectedDeviceOptions = null },
            title = {
                Text(
                    text = "Node Options: ${device.name ?: "Unknown"}",
                    fontWeight = FontWeight.Bold,
                    color = NearBlack
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(stringResource(R.string.select_an_action_for_this_node), color = NearBlack.copy(alpha = 0.7f))

                    Button(
                        onClick = {
                            chatViewModel.togglePeerFavorite(device.address)
                            selectedDeviceOptions = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = if (isFavorite) Color.Gray else TheMint),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isFavorite) "Remove from Favorites" else "Mark as Favorite", color = Color.White)
                    }

                    Button(
                        onClick = {
                            chatViewModel.togglePeerBlocked(device.address)
                            selectedDeviceOptions = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = if (isBlocked) Color.Gray else AlertRed),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isBlocked) "Unblock Node" else "Block Node", color = Color.White)
                    }

                    if (!isVerified) {
                        Button(
                            onClick = {
                                val localIdentity = prefs.getString("local_identity_fingerprint", "Unknown") ?: "Unknown"
                                onVerifyClick(device.address, device.name ?: "Unknown", localIdentity)
                                selectedDeviceOptions = null
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = IceLatte),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.verify_profile_via_qr), color = NearBlack)
                        }
                    } else {
                        Text("Profile is Verified ✓", color = TheMint, fontWeight = FontWeight.Bold)
                    }
                    
                    Button(
                        onClick = {
                            showCourierDialogFor = device
                            selectedDeviceOptions = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Black),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.drop_courier_envelope), color = Color.White)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedDeviceOptions = null }) {
                    Text(stringResource(R.string.close), color = LatteDark)
                }
            },
            containerColor = Color.White,
            shape = RoundedCornerShape(16.dp)
        )
    }
}

@Composable
fun RadarScanSection(scannedCount: Int) {
    val transition = rememberInfiniteTransition(label = "radar")
    val radarSweep1 by transition.animateFloat(
        initialValue = 0.8f,
        targetValue = 2.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweep1"
    )
    val radarSweep2 by transition.animateFloat(
        initialValue = 0.8f,
        targetValue = 2.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, delayMillis = 800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweep2"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.size(100.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val radius1 = (size.width / 2) * radarSweep1
                val alpha1 = (1.0f - (radarSweep1 - 0.8f) / 1.4f).coerceIn(0.0f, 1.0f)
                drawCircle(
                    color = TheMint,
                    radius = radius1,
                    style = Stroke(width = 2.dp.toPx()),
                    alpha = alpha1 * 0.4f
                )

                val radius2 = (size.width / 2) * radarSweep2
                val alpha2 = (1.0f - (radarSweep2 - 0.8f) / 1.4f).coerceIn(0.0f, 1.0f)
                drawCircle(
                    color = TheMint,
                    radius = radius2,
                    style = Stroke(width = 2.dp.toPx()),
                    alpha = alpha2 * 0.4f
                )
            }

            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(TheMint.copy(alpha = 0.15f))
                    .border(2.dp, TheMint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = stringResource(R.string.searching),
                    tint = TheMint,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
        
        Spacer(modifier = Modifier.height(14.dp))
        
        Text(
            text = if (scannedCount > 0) "Found $scannedCount devices nearby" else "Scanning B-Chat nodes...",
            color = NearBlack,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun ShimmerDeviceCard() {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "alpha"
    )

    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(LatteDark.copy(alpha = alpha))
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .size(width = 120.dp, height = 16.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(LatteDark.copy(alpha = alpha))
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .size(width = 80.dp, height = 12.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(LatteDark.copy(alpha = alpha))
                )
            }
            Box(
                modifier = Modifier
                    .size(width = 70.dp, height = 28.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(LatteDark.copy(alpha = alpha))
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeviceListItemCard(
    device: BluetoothDeviceDomain,
    isTrusted: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rssi = device.rssi
    val distance = remember(rssi) {
        val calculated = Math.pow(10.0, (-69 - rssi) / 20.0)
        String.format(Locale.US, "%.1f m", calculated)
    }
    val bars = when {
        rssi > -65 -> 4
        rssi > -75 -> 3
        rssi > -85 -> 2
        else -> 1
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick
                )
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                val peerAvatar = getAvatarById(device.avatarId)
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(peerAvatar.backgroundColor)
                        .border(1.dp, if (device.connectionState == ConnectionState.CONNECTED) TheMint else Color.Transparent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = peerAvatar.icon,
                        contentDescription = stringResource(R.string.peer_avatar),
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = device.name ?: "Unnamed Device",
                            color = NearBlack,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isTrusted) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = stringResource(R.string.trusted_node),
                                tint = TheMint,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "RSSI: ${rssi}dBm • Est: $distance",
                            color = NearBlack.copy(alpha = 0.5f),
                            fontSize = 11.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            repeat(4) { idx ->
                                Box(
                                    modifier = Modifier
                                        .size(width = 3.dp, height = (4 + idx * 3).dp)
                                        .background(if (idx < bars) TheMint else LatteDark.copy(alpha = 0.5f))
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            val buttonColor = if (device.connectionState == ConnectionState.CONNECTED) TheMint else Color.White
            val buttonText = when (device.connectionState) {
                ConnectionState.CONNECTED -> "Connected"
                ConnectionState.CONNECTING -> "Pairing..."
                ConnectionState.DISCONNECTED -> "Connect"
            }
            val borderStroke = if (device.connectionState == ConnectionState.CONNECTED) null else BorderStroke(1.dp, TheMint)
            
            Button(
                onClick = onClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = buttonColor,
                    contentColor = if (device.connectionState == ConnectionState.CONNECTED) Color.White else TheMint
                ),
                border = borderStroke,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = buttonText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun BluetoothOffEmptyState(onEnableClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Info,
            contentDescription = stringResource(R.string.bluetooth_off),
            tint = AlertRed,
            modifier = Modifier.size(72.dp)
        )
        Spacer(modifier = Modifier.height(18.dp))
        Text(text = stringResource(R.string.bluetooth_is_disabled),
            fontWeight = FontWeight.ExtraBold,
            fontSize = 20.sp,
            color = NearBlack
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = stringResource(R.string.b_chat_requires_bluetooth_hardware),
            color = NearBlack.copy(alpha = 0.6f),
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            lineHeight = 22.sp
        )
        Spacer(modifier = Modifier.height(28.dp))
        Button(
            onClick = onEnableClick,
            colors = ButtonDefaults.buttonColors(containerColor = TheMint),
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp)
        ) {
            Text(stringResource(R.string.enable_bluetooth), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}
