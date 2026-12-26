package com.example.bluetoothchattingsystem.bridge

import com.example.bluetoothchattingsystem.mesh.Body
import com.example.bluetoothchattingsystem.mesh.Budget
import com.example.bluetoothchattingsystem.mesh.Packet
import com.example.bluetoothchattingsystem.mesh.PacketType
import com.example.bluetoothchattingsystem.mesh.PublicPost
import com.example.bluetoothchattingsystem.mesh.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingDeque

enum class BridgeState { OFF, CONNECTING, ONLINE }

/**
 * Carries packets over the internet when no phone nearby can. The server sees sealed mail and hashed
 * mailbox names, never who wrote it. Mail waits in the recipient's mailbox until they collect it.
 */
class MqttBridge(
    private val myId: String,
    private val scope: CoroutineScope,
    /** Gives the server address to use, or null when it must not connect yet. */
    private val endpoint: suspend () -> String?,
    private val onPacket: (Packet) -> Unit,
    private val log: (String) -> Unit = {}
) {
    private val _state = MutableStateFlow(BridgeState.OFF)
    val state: StateFlow<BridgeState> = _state.asStateFlow()

    private val inbox = "$ROOT/in/${mailbox(myId)}/"
    private val outbox = LinkedBlockingDeque<Pair<String, MqttMessage>>(600)
    private val postBudget = Budget(perSecond = 2.0, burst = 60)
    private var job: Job? = null

    @Volatile private var client: MqttClient? = null
    @Volatile private var area = ""

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            var wait = 2_000L
            while (isActive) {
                if (client?.isConnected == true) {
                    drain()
                    delay(500)
                    continue
                }
                _state.value = BridgeState.CONNECTING
                try {
                    val url = endpoint()
                    if (url != null) {
                        connect(url)
                        _state.value = BridgeState.ONLINE
                        wait = 2_000L
                        continue
                    }
                } catch (e: Exception) {
                    log("bridge connection failed: $e")
                    closeClient()
                }
                delay(wait)
                wait = (wait * 2).coerceAtMost(120_000)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        val old = client
        client = null
        _state.value = BridgeState.OFF
        scope.launch { close(old) }
    }

    /** Listen to a wider area's room, or to none with an empty string. */
    fun setArea(geohash: String) {
        val before = area
        area = geohash
        scope.launch {
            val c = client?.takeIf { it.isConnected } ?: return@launch
            runCatching {
                if (before.isNotEmpty() && before != geohash) c.unsubscribe("$ROOT/area/$before")
                if (geohash.isNotEmpty()) c.subscribe("$ROOT/area/$geohash", 1)
            }.onFailure { log("could not change area: $it") }
        }
    }

    fun mail(packet: Packet) {
        if (job == null || packet.type != PacketType.SEALED) return
        val key = MessageDigest.getInstance("SHA-256").digest(packet.payload).copyOf(8).toHex()
        put("$ROOT/in/${mailbox(packet.dst)}/$key", byteArrayOf(MAIL_VERSION) + packet.payload, keep = true)
    }

    fun postToArea(geohash: String, packet: Packet) {
        if (job == null) return
        put("$ROOT/area/$geohash", packet.encode(), keep = false)
    }

    private fun put(topic: String, payload: ByteArray, keep: Boolean) {
        val message = MqttMessage(payload).apply { qos = 1; isRetained = keep }
        while (!outbox.offerLast(topic to message)) outbox.pollFirst()
        scope.launch { drain() }
    }

    @Synchronized
    private fun drain() {
        while (true) {
            val c = client?.takeIf { it.isConnected } ?: return
            val next = outbox.pollFirst() ?: return
            try {
                c.publish(next.first, next.second)
            } catch (e: Exception) {
                log("publish failed: $e")
                outbox.offerFirst(next)
                return
            }
        }
    }

    private fun connect(url: String) {
        val c = MqttClient(url, "bchat-" + MqttClient.generateClientId().takeLast(12), MemoryPersistence())
        c.timeToWait = 20_000
        c.setCallback(object : MqttCallback {
            override fun connectionLost(cause: Throwable?) {
                _state.value = BridgeState.CONNECTING
            }

            override fun messageArrived(topic: String, message: MqttMessage) {
                val bytes = message.payload
                if (bytes.isEmpty()) return // A slot we emptied ourselves.
                val mail = topic.startsWith(inbox)
                // Collected, or not worth keeping: either way it must not come back at every start.
                if (mail) outbox.offerLast(topic to MqttMessage(ByteArray(0)).apply { qos = 1; isRetained = true })
                try {
                    val packet = if (mail) openMail(bytes) else openPost(topic, bytes)
                    if (packet != null) onPacket(packet)
                } catch (e: Exception) {
                    log("ignored a bad packet from the bridge")
                }
            }

            override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
        })
        client = c
        c.connect(MqttConnectOptions().apply {
            isCleanSession = true
            connectionTimeout = 30
            keepAliveInterval = 60
        })
        c.subscribe("$inbox+", 1)
        if (area.isNotEmpty()) c.subscribe("$ROOT/area/$area", 1)
    }

    private fun openMail(bytes: ByteArray): Packet? {
        if (bytes[0] != MAIL_VERSION || bytes.size > Packet.MAX_PAYLOAD + 1) return null
        // Who wrote it is inside the sealed part, so the envelope names nobody.
        return Packet(PacketType.SEALED, Packet.newId(), Packet.EVERYONE, myId, bytes.copyOfRange(1, bytes.size))
    }

    /** Anyone on the internet can write here, so only signed posts for this very area pass, and not too many. */
    private fun openPost(topic: String, bytes: ByteArray): Packet? {
        val here = area
        if (here.isEmpty() || topic != "$ROOT/area/$here" || bytes.size > PublicPost.MAX_PAYLOAD + 64) return null
        if (!postBudget.take(System.nanoTime() / 1_000_000)) return null
        val packet = Packet.decode(bytes)
        if (packet.type != PacketType.PUBLIC) return null
        return packet.takeIf { (PublicPost.open(it).second.body as? Body.RoomText)?.room == here }
    }

    private fun closeClient() {
        close(client)
        client = null
    }

    private fun close(c: MqttClient?) {
        runCatching { c?.disconnectForcibly(500, 500) }
        runCatching { c?.close(true) }
    }

    companion object {
        const val ROOT = "bchat2"
        const val HOST = "broker.hivemq.com"
        const val TLS_PORT = 8883
        private const val MAIL_VERSION: Byte = 3

        /** The server learns that a mailbox exists. Only someone who already knows the id can tell whose it is. */
        fun mailbox(peerId: String): String =
            MessageDigest.getInstance("SHA-256").digest("bchat-mailbox:$peerId".toByteArray()).copyOf(16).toHex()
    }
}
