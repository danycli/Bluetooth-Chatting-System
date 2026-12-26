package com.example.bluetoothchattingsystem.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.example.bluetoothchattingsystem.mesh.ConnectPolicy
import com.example.bluetoothchattingsystem.mesh.Link
import com.example.bluetoothchattingsystem.mesh.LinkEvents
import com.example.bluetoothchattingsystem.mesh.Sighting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bluetooth Low Energy links between phones. Every phone advertises, scans, serves and dials at the
 * same time, so any two of them can find each other without pairing.
 *
 * All state is touched only on [handler]'s thread; Android's binder callbacks hop onto it.
 */
@SuppressLint("MissingPermission") // refresh() checks permissions before anything here runs, and guarded{} covers revocation.
class BleTransport(
    private val context: Context,
    private val myId: String,
    private val beacon: () -> Beacon,
    private val events: LinkEvents,
    private val linkedPeers: () -> Set<String>
) {
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = manager?.adapter
    private val handler = Handler(HandlerThread("ble").apply { start() }.looper)
    private val policy = ConnectPolicy(myId, MAX_DIALED)
    private val counter = AtomicInteger()

    private val _state = MutableStateFlow(RadioState.STOPPED)
    val state: StateFlow<RadioState> = _state.asStateFlow()

    private val _nearby = MutableStateFlow<Map<String, NearbyDevice>>(emptyMap())

    /** Devices heard recently, keyed by peer id, or by address when they did not say who they are. */
    val nearby: StateFlow<Map<String, NearbyDevice>> = _nearby.asStateFlow()

    private var wanted = false
    private var foreground = false
    private var server: BluetoothGattServer? = null
    private var outbox: BluetoothGattCharacteristic? = null
    private var advertising: AdvertiseCallback? = null
    private var scanning: ScanCallback? = null
    private var scanStartedAt = 0L
    private val scanStarts = ArrayDeque<Long>()
    private var dialing: Dial? = null
    private val dials = HashMap<String, Dial>()
    private val served = HashMap<String, ServedLink>()
    private val serverMtu = HashMap<String, Int>()
    private val bareSince = HashMap<String, Long>()
    private val heard = HashMap<String, NearbyDevice>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val now = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (now == BluetoothAdapter.STATE_TURNING_OFF || now == BluetoothAdapter.STATE_OFF) handler.post { tearDown() }
            }
            refresh()
        }
    }

    fun start() {
        handler.post {
            if (wanted) return@post
            wanted = true
            val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply {
                addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            handler.post(tick)
        }
        refresh()
    }

    fun stop() {
        handler.post {
            if (!wanted) return@post
            wanted = false
            handler.removeCallbacks(tick)
            runCatching { context.unregisterReceiver(receiver) }
            tearDown()
            _state.value = RadioState.STOPPED
        }
    }

    /** Call after a permission or radio change. Safe to call at any time. */
    fun refresh() {
        handler.post {
            if (!wanted) return@post
            val next = currentState()
            if (next == RadioState.ON) bringUp() else tearDown()
            _state.value = next
        }
    }

    fun onProfileChanged() {
        handler.post {
            if (advertising != null) {
                stopAdvertising()
                startAdvertising()
            }
        }
    }

    /** Scan hard while someone is looking, gently while the phone is in a pocket. */
    fun setForeground(value: Boolean) {
        handler.post {
            if (foreground == value) return@post
            foreground = value
            if (scanning != null) restartScanning()
            if (advertising != null) {
                stopAdvertising()
                startAdvertising()
            }
        }
    }

    private fun currentState(): RadioState {
        val bt = adapter
        return when {
            bt == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) -> RadioState.UNSUPPORTED
            !BlePermissions.granted(context) -> RadioState.NEEDS_PERMISSION
            !bt.isEnabled -> RadioState.BLUETOOTH_OFF
            Build.VERSION.SDK_INT in 23..30 && !locationOn() -> RadioState.LOCATION_OFF
            else -> RadioState.ON
        }
    }

    private fun locationOn(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return LocationManagerCompat.isLocationEnabled(lm)
    }

    private fun bringUp() {
        if (server == null) openServer()
        if (advertising == null) startAdvertising()
        if (scanning == null) startScanning()
    }

    private fun tearDown() {
        stopAdvertising()
        dialing?.finish()
        stopScanning()
        handler.removeCallbacks(scanLater)
        dials.values.toList().forEach { it.finish() }
        served.values.toList().forEach { it.finish() }
        serverMtu.clear()
        heard.clear()
        bareSince.clear()
        _nearby.value = emptyMap()
        guarded { server?.close() }
        server = null
    }

    /** Permissions can be revoked and the radio can die between any two calls. */
    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "Bluetooth call failed: $e")
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!wanted) return
            val now = SystemClock.elapsedRealtime()
            if (_state.value == RadioState.ON) {
                if (scanning != null && now - scanStartedAt > SCAN_RESTART_MS) {
                    // Android quietly weakens a scan that runs for half an hour.
                    restartScanning()
                }
                if (heard.values.removeAll { now - it.lastSeen > LOST_MS }) _nearby.value = HashMap(heard)
                dialNext(now)
            }
            handler.postDelayed(this, if (foreground) 1_000 else 3_000)
        }
    }

    // region Advertising and scanning

    private fun startAdvertising() {
        val advertiser = adapter?.bluetoothLeAdvertiser ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(if (foreground) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY else AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE)).build()
        val response = AdvertiseData.Builder().addManufacturerData(Beacon.COMPANY_ID, beacon().encode()).build()
        val callback = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "Advertising failed: $errorCode")
                val failed = this
                handler.postDelayed({
                    if (advertising === failed) {
                        advertising = null
                        if (wanted && _state.value == RadioState.ON) startAdvertising()
                    }
                }, 10_000)
            }
        }
        advertising = callback
        guarded { advertiser.startAdvertising(settings, data, response, callback) }
    }

    private fun stopAdvertising() {
        val callback = advertising ?: return
        advertising = null
        guarded { adapter?.bluetoothLeAdvertiser?.stopAdvertising(callback) }
    }

    /** Android ignores an app that starts more than five scans in half a minute, without telling it. */
    private fun scansLately(): Int {
        val now = SystemClock.elapsedRealtime()
        while (scanStarts.isNotEmpty() && now - scanStarts.first() > 31_000) scanStarts.removeFirst()
        return scanStarts.size
    }

    private val scanLater = Runnable { if (wanted && _state.value == RadioState.ON && dialing == null) restartScanning() }

    /** True when the start had to be put off. A scan that is running meanwhile goes on as it was. */
    private fun putOff(): Boolean {
        if (scansLately() < 5) return false
        handler.removeCallbacks(scanLater)
        handler.postDelayed(scanLater, scanStarts.first() + 31_100 - SystemClock.elapsedRealtime())
        return true
    }

    private fun restartScanning() {
        if (putOff()) return
        stopScanning()
        startScanning()
    }

    private fun startScanning() {
        if (putOff()) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(if (foreground) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_LOW_POWER)
            .build()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post { onHeard(result) }
            }

            override fun onBatchScanResults(results: List<ScanResult>) {
                handler.post { results.forEach { onHeard(it) } }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "Scan failed: $errorCode")
                val failed = this
                handler.postDelayed({
                    if (scanning === failed) {
                        scanning = null
                        if (wanted && _state.value == RadioState.ON) startScanning()
                    }
                }, 15_000)
            }
        }
        scanning = callback
        scanStartedAt = SystemClock.elapsedRealtime()
        scanStarts.addLast(scanStartedAt)
        guarded { scanner.startScan(listOf(filter), settings, callback) }
    }

    private fun stopScanning() {
        val callback = scanning ?: return
        scanning = null
        guarded { adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    /**
     * Scanning and dialing share one radio, and calls made during a scan often fail. Starts are limited,
     * so after a few pauses the scan keeps running.
     */
    private fun pauseScanning() {
        if (scansLately() < 4) stopScanning()
    }

    private fun dialEnded(dial: Dial) {
        if (dialing !== dial) return
        dialing = null
        if (scanning == null && wanted && _state.value == RadioState.ON) startScanning()
    }

    private fun onHeard(result: ScanResult) {
        if (scanning == null) return
        val now = SystemClock.elapsedRealtime()
        val address = result.device.address
        val said = Beacon.decode(result.scanRecord?.getManufacturerSpecificData(Beacon.COMPANY_ID))
        if (said?.peerId == myId) return
        val known = said ?: heard.values.firstOrNull { it.address == address }?.beacon
        if (known == null) {
            // The name arrives in a second packet. Give it a moment before treating the device as anonymous.
            if (bareSince.size > 200) bareSince.clear()
            val since = bareSince.getOrPut(address) { now }
            if (now - since < 6_000) return
        } else {
            bareSince.remove(address)
        }
        val key = known?.peerId ?: address
        val before = heard[key]
        // Signal strength jumps around, so show a moving average.
        val rssi = if (before == null) result.rssi else (before.rssi * 3 + result.rssi) / 4
        heard[key] = NearbyDevice(address, known, rssi, now)
        policy.onSighting(Sighting(address, known?.peerId, rssi), now)
        if (before == null || before.beacon != known || before.rssi != rssi) _nearby.value = HashMap(heard)
    }

    // endregion
    // region Dialing out

    private fun dialNext(now: Long) {
        if (dialing != null) return
        val target = policy.next(now, linkedPeers(), dials.keys + served.keys, dials.size + served.size) ?: return
        val device = runCatching { adapter?.getRemoteDevice(target.address) }.getOrNull() ?: return
        Log.d(TAG, "Dialing ${target.peerId ?: "unknown device"} at ${target.rssi} dBm")
        val dial = Dial(device, target)
        dialing = dial
        pauseScanning()
        dial.open()
    }

    private inner class Dial(device: BluetoothDevice, val target: Sighting) : BleLink(device, dialed = true) {
        private var gatt: BluetoothGatt? = null
        private var inbox: BluetoothGattCharacteristic? = null
        private var up = false
        private var upAt = 0L
        private var over = false
        private var fast = false
        private var servicesAsked = false

        private val timeout = Runnable {
            if (!up) {
                Log.d(TAG, "Dial timed out")
                finish()
            }
        }

        fun open() {
            handler.postDelayed(timeout, DIAL_TIMEOUT_MS)
            guarded { gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) }
            if (gatt == null) finish()
        }

        private val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                handler.post {
                    if (over) return@post
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                        guarded { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                        fast = true
                        var asked = false
                        guarded { asked = g.requestMtu(517) }
                        if (!asked) askServices(g)
                        // A few phones never answer the MTU request.
                        else handler.postDelayed({ if (!over) askServices(g) }, 3_000)
                    } else {
                        Log.d(TAG, "Connection ended with status $status")
                        finish()
                    }
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, value: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = value
                handler.post { if (!over) askServices(g) }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                handler.post { if (!over) subscribe(g) }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                handler.post {
                    if (over || up) return@post
                    if (status == BluetoothGatt.GATT_SUCCESS) onReady() else finish()
                }
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                written(accepted(status))
            }

            @Deprecated("Called by Android 12 and older")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT < 33) incoming(c.value?.copyOf() ?: return)
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                incoming(value)
            }
        }

        private fun askServices(g: BluetoothGatt) {
            if (servicesAsked) return
            servicesAsked = true
            var ok = false
            guarded { ok = g.discoverServices() }
            if (!ok) finish()
        }

        private fun subscribe(g: BluetoothGatt) {
            val service = g.getService(SERVICE)
            val theirInbox = service?.getCharacteristic(INBOX)
            val theirOutbox = service?.getCharacteristic(OUTBOX)
            val config = theirOutbox?.getDescriptor(CONFIG)
            if (theirInbox == null || theirOutbox == null || config == null) {
                Log.d(TAG, "The device does not offer the chat service")
                return finish()
            }
            inbox = theirInbox
            var ok = false
            guarded {
                ok = g.setCharacteristicNotification(theirOutbox, true) && if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(config, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    config.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(config)
                }
            }
            if (!ok) finish()
        }

        private fun onReady() {
            up = true
            upAt = SystemClock.elapsedRealtime()
            handler.removeCallbacks(timeout)
            dialEnded(this)
            dials[device.address] = this
            Log.d(TAG, "Dialed link up, mtu $mtu")
            events.onLinkUp(this)
            handler.postDelayed(relax, 15_000)
        }

        /** Fast radio timing drains both batteries, so keep it only while data is flowing. */
        private val relax = object : Runnable {
            private var last = 0L
            override fun run() {
                if (over) return
                val busy = traffic - last > 40
                last = traffic
                if (busy != fast) {
                    fast = busy
                    guarded {
                        gatt?.requestConnectionPriority(
                            if (busy) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
                        )
                    }
                }
                handler.postDelayed(this, 2_000)
            }
        }

        override fun push(segment: ByteArray): Push {
            val g = gatt ?: return Push.DEAD
            val c = inbox ?: return Push.DEAD
            if (over) return Push.DEAD
            return if (Build.VERSION.SDK_INT >= 33) {
                when (g.writeCharacteristic(c, segment, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)) {
                    BluetoothStatusCodes.SUCCESS -> Push.SENT
                    BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY -> Push.BUSY
                    else -> Push.DEAD
                }
            } else {
                @Suppress("DEPRECATION")
                synchronized(c) {
                    c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    c.value = segment
                    if (g.writeCharacteristic(c)) Push.SENT else Push.BUSY
                }
            }
        }

        override fun finish() {
            if (over) return
            over = true
            handler.removeCallbacks(timeout)
            handler.removeCallbacks(relax)
            written(false)
            guarded { gatt?.disconnect() }
            guarded { gatt?.close() }
            gatt = null
            dialEnded(this)
            if (dials[device.address] === this) dials.remove(device.address)
            val now = SystemClock.elapsedRealtime()
            if (up && now - upAt > 10_000) {
                policy.onConnected(target)
                policy.onLinkEnded(target, now)
            } else {
                policy.onFailed(target, now)
            }
            if (up) events.onLinkDown(this)
        }
    }

    // endregion
    // region Serving others

    private fun openServer() {
        val inbox = BluetoothGattCharacteristic(
            INBOX,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val out = BluetoothGattCharacteristic(
            OUTBOX, BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ
        )
        out.addDescriptor(
            BluetoothGattDescriptor(CONFIG, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE)
        )
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(inbox)
        service.addCharacteristic(out)
        outbox = out
        guarded {
            server = manager?.openGattServer(context, serverCallback)
            server?.addService(service)
        }
        if (server == null) Log.w(TAG, "Could not open the GATT server")
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState != BluetoothProfile.STATE_DISCONNECTED) return
            handler.post {
                serverMtu.remove(device.address)
                served[device.address]?.finish()
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            handler.post {
                serverMtu[device.address] = mtu
                served[device.address]?.mtu = mtu
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?
        ) {
            val ok = !preparedWrite && offset == 0 && characteristic.uuid == INBOX && value != null
            if (responseNeeded) guarded {
                server?.sendResponse(device, requestId, if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, offset, null)
            }
            if (ok) handler.post { served[device.address]?.incoming(value) }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?
        ) {
            val on = value != null && value.isNotEmpty() && value[0].toInt() and 1 != 0
            // The caller starts talking as soon as it gets the response, so be ready before sending it.
            handler.post {
                served.remove(device.address)?.replaced()
                val full = served.size + dials.size >= MAX_LINKS
                if (on && !full) {
                    val link = ServedLink(device)
                    serverMtu[device.address]?.let { link.mtu = it }
                    served[device.address] = link
                    Log.d(TAG, "Served link up, mtu ${link.mtu}")
                    events.onLinkUp(link)
                }
                if (responseNeeded) guarded {
                    server?.sendResponse(
                        device, requestId, if (on && full) BluetoothGatt.GATT_FAILURE else BluetoothGatt.GATT_SUCCESS, offset, value
                    )
                }
            }
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            guarded { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, byteArrayOf(0, 0)) }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            handler.post { served[device.address]?.written(accepted(status)) }
        }
    }

    private inner class ServedLink(device: BluetoothDevice) : BleLink(device, dialed = false) {
        private var over = false

        override fun push(segment: ByteArray): Push {
            val s = server ?: return Push.DEAD
            val c = outbox ?: return Push.DEAD
            if (over) return Push.DEAD
            return if (Build.VERSION.SDK_INT >= 33) {
                when (s.notifyCharacteristicChanged(device, c, false, segment)) {
                    BluetoothStatusCodes.SUCCESS -> Push.SENT
                    BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY -> Push.BUSY
                    else -> Push.DEAD
                }
            } else {
                @Suppress("DEPRECATION")
                synchronized(c) {
                    // One characteristic object is shared by all callers: set and send as one step.
                    c.value = segment
                    if (s.notifyCharacteristicChanged(device, c, false)) Push.SENT else Push.BUSY
                }
            }
        }

        /** The same phone subscribed again: end this link but keep the radio connection it is using. */
        fun replaced() = end(cancel = false)

        override fun finish() = end(cancel = true)

        private fun end(cancel: Boolean) {
            if (over) return
            over = true
            written(false)
            if (served[device.address] === this) served.remove(device.address)
            // The same radio connection may still carry a link we dialed.
            if (cancel && dials[device.address] == null) guarded { server?.cancelConnection(device) }
            events.onLinkDown(this)
        }
    }

    // endregion

    private enum class Push { SENT, BUSY, DEAD }

    /** "Congested" means the data was taken but the queue is now full. It is sent, so the link is fine. */
    private fun accepted(status: Int): Boolean {
        val ok = status == BluetoothGatt.GATT_SUCCESS || status == BluetoothGatt.GATT_CONNECTION_CONGESTED
        if (!ok) Log.w(TAG, "A write ended with status $status")
        return ok
    }

    private abstract inner class BleLink(val device: BluetoothDevice, override val dialed: Boolean) : Link {
        override val id = "${if (dialed) "out" else "in"}-${counter.incrementAndGet()}"

        @Volatile
        var mtu = 23

        @Volatile
        var traffic = 0L

        @Volatile
        private var pending: CompletableDeferred<Boolean>? = null

        override val maxSegment: Int get() = (mtu - 3).coerceIn(20, 512)

        abstract fun push(segment: ByteArray): Push
        abstract fun finish()

        fun incoming(segment: ByteArray) {
            traffic++
            events.onSegment(this, segment)
        }

        fun written(ok: Boolean) {
            pending?.complete(ok)
        }

        override suspend fun write(segment: ByteArray): Boolean {
            traffic++
            repeat(MAX_BUSY_RETRIES) {
                // Set before pushing: the confirmation can arrive before push() returns.
                val done = CompletableDeferred<Boolean>()
                pending = done
                val result = try {
                    push(segment)
                } catch (e: Exception) {
                    Log.w(TAG, "Write failed: $e")
                    Push.DEAD
                }
                when (result) {
                    Push.SENT -> return done.await()
                    Push.DEAD -> return false
                    Push.BUSY -> delay(10)
                }
            }
            return false
        }

        override fun close() {
            handler.post { finish() }
        }
    }

    companion object {
        private const val TAG = "BleTransport"
        val SERVICE: UUID = UUID.fromString("A1B2C3D4-E5F6-47A8-B9C0-D1E2F3A4B5C6")
        val INBOX: UUID = UUID.fromString("A1B2C3D4-E5F6-47A8-B9C0-D1E2F3A4B5C7")
        val OUTBOX: UUID = UUID.fromString("A1B2C3D4-E5F6-47A8-B9C0-D1E2F3A4B5C8")
        private val CONFIG: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val MAX_LINKS = 7
        private const val MAX_DIALED = 5
        private const val DIAL_TIMEOUT_MS = 15_000L
        private const val SCAN_RESTART_MS = 20 * 60_000L
        private const val LOST_MS = 25_000L
        private const val MAX_BUSY_RETRIES = 300
    }
}
