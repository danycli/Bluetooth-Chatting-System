package com.example.bluetoothchattingsystem.bridge

import com.example.bluetoothchattingsystem.mesh.Body
import com.example.bluetoothchattingsystem.mesh.Content
import com.example.bluetoothchattingsystem.mesh.Identity
import com.example.bluetoothchattingsystem.mesh.Packet
import com.example.bluetoothchattingsystem.mesh.PacketType
import com.example.bluetoothchattingsystem.mesh.PublicPost
import com.example.bluetoothchattingsystem.mesh.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class MqttBridgeTest {
    /** Just enough of an MQTT 3.1.1 server: retained messages, single-level wildcards and QoS 1. */
    private class Broker {
        private val server = ServerSocket(0)
        val url get() = "tcp://127.0.0.1:${server.localPort}"
        val retained = ConcurrentHashMap<String, ByteArray>()
        val topics = CopyOnWriteArrayList<String>()
        val payloads = CopyOnWriteArrayList<ByteArray>()
        private val clients = CopyOnWriteArrayList<Client>()

        private inner class Client(val socket: Socket) {
            val filters = CopyOnWriteArrayList<String>()
            private val out: OutputStream = socket.getOutputStream()
            private var nextId = 1

            @Synchronized fun send(type: Int, body: ByteArray) {
                out.write(type)
                var n = body.size
                do { val b = n and 127; n = n shr 7; out.write(if (n > 0) b or 128 else b) } while (n > 0)
                out.write(body)
                out.flush()
            }

            fun deliver(topic: String, payload: ByteArray, retain: Boolean) {
                val b = ByteArrayOutputStream()
                val name = topic.toByteArray()
                b.write(name.size shr 8); b.write(name.size); b.write(name)
                val id = nextId++
                b.write(id shr 8); b.write(id); b.write(payload)
                send(0x32 or if (retain) 1 else 0, b.toByteArray())
            }

            fun run() {
                val input = DataInputStream(socket.getInputStream())
                while (true) {
                    val head = input.readUnsignedByte()
                    var size = 0
                    var shift = 0
                    do { val b = input.readUnsignedByte(); size = size or ((b and 127) shl shift); shift += 7 } while (b and 128 != 0)
                    val body = ByteArray(size).also { input.readFully(it) }
                    val data = DataInputStream(body.inputStream())
                    when (head shr 4) {
                        1 -> send(0x20, byteArrayOf(0, 0))
                        3 -> {
                            val topic = data.readUTF()
                            val id = data.readUnsignedShort()
                            val payload = data.readBytes()
                            val retain = head and 1 != 0
                            topics += topic
                            payloads += payload
                            if (retain) if (payload.isEmpty()) retained.remove(topic) else retained[topic] = payload
                            send(0x40, byteArrayOf((id shr 8).toByte(), id.toByte()))
                            clients.forEach { c -> if (c.filters.any { matches(it, topic) }) runCatching { c.deliver(topic, payload, false) } }
                        }
                        8 -> {
                            val id = data.readUnsignedShort()
                            val filter = data.readUTF()
                            filters += filter
                            send(0x90, byteArrayOf((id shr 8).toByte(), id.toByte(), 1))
                            retained.filterKeys { matches(filter, it) }.forEach { (t, p) -> deliver(t, p, true) }
                        }
                        10 -> {
                            val id = data.readUnsignedShort()
                            filters -= data.readUTF()
                            send(0xB0, byteArrayOf((id shr 8).toByte(), id.toByte()))
                        }
                        12 -> send(0xD0, ByteArray(0))
                        14 -> return
                    }
                }
            }
        }

        private fun matches(filter: String, topic: String) =
            if (filter.endsWith("/+")) topic.substringBeforeLast('/') == filter.dropLast(2) else filter == topic

        fun dropEveryone() = clients.forEach { runCatching { it.socket.close() } }

        init {
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val client = Client(server.accept())
                        clients += client
                        thread(isDaemon = true) { runCatching { client.run() }; clients -= client; runCatching { client.socket.close() } }
                    }
                }
            }
        }

        fun close() { runCatching { server.close() }; dropEveryone() }
    }

    private val broker = Broker()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val alice = "a1".repeat(8)
    private val bob = "b0".repeat(8)

    @After fun tearDown() { scope.cancel(); broker.close() }

    private inner class Phone(id: String) {
        val got = CopyOnWriteArrayList<Packet>()
        val bridge = MqttBridge(id, scope, { broker.url }, { got += it })
        fun online() = apply { bridge.start(); eventually("online") { bridge.state.value == BridgeState.ONLINE } }
    }

    private fun packet(text: String, dst: String = bob) = Packet(PacketType.SEALED, Packet.newId(), alice, dst, text.toByteArray())

    private fun post(room: String, text: String = "hi") =
        PublicPost.create(Identity.generate(), Content.new(Body.RoomText(room, 1, "A", text), System.currentTimeMillis()))

    private fun eventually(what: String, seconds: Int = 15, check: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!check()) {
            if (System.currentTimeMillis() > end) throw AssertionError("never happened: $what")
            Thread.sleep(20)
        }
    }

    @Test fun `mail waits for someone who is offline and is then removed`() {
        val a = Phone(alice).online()
        a.bridge.mail(packet("one")); a.bridge.mail(packet("two"))
        eventually("stored") { broker.retained.size == 2 }
        assertTrue("the server must not learn who it is for", broker.topics.none { bob in it || alice in it })
        for (bytes in broker.payloads.map { it.toHex() }) assertFalse("nor who wrote it", alice in bytes || bob in bytes)
        val b = Phone(bob).online()
        eventually("collected") { b.got.size == 2 }
        assertEquals(setOf("one", "two"), b.got.map { String(it.payload) }.toSet())
        eventually("emptied") { broker.retained.isEmpty() }
        assertTrue(a.got.isEmpty())
    }

    @Test fun `mail written before the connection is up still goes out`() {
        val a = Phone(alice)
        a.bridge.start()
        a.bridge.mail(packet("early"))
        eventually("stored") { broker.retained.size == 1 }
    }

    @Test fun `it comes back after the connection breaks`() {
        val a = Phone(alice).online()
        val b = Phone(bob).online()
        broker.dropEveryone()
        eventually("noticed") { b.bridge.state.value != BridgeState.ONLINE }
        a.bridge.mail(packet("after"))
        eventually("arrived", 30) { b.got.any { String(it.payload) == "after" } }
    }

    @Test fun `area posts reach only people in that area`() {
        val a = Phone(alice).online()
        val b = Phone(bob).online()
        val c = Phone("c0".repeat(8)).online()
        b.bridge.setArea("ttsg1"); c.bridge.setArea("ttsg2")
        Thread.sleep(500)
        a.bridge.postToArea("ttsg1", post("ttsg1"))
        eventually("heard") { b.got.size == 1 }
        b.bridge.setArea("")
        Thread.sleep(300)
        a.bridge.postToArea("ttsg1", post("ttsg1"))
        Thread.sleep(500)
        assertEquals(1, b.got.size)
        assertTrue(c.got.isEmpty())
    }

    @Test fun `nothing is sent while it is off`() {
        val a = Phone(alice)
        a.bridge.mail(packet("no"))
        Thread.sleep(300)
        assertTrue(broker.topics.isEmpty())
        a.online().bridge.stop()
        assertEquals(BridgeState.OFF, a.bridge.state.value)
        a.bridge.mail(packet("still no"))
        Thread.sleep(300)
        assertFalse(broker.topics.any { it.contains("/in/") })
    }

    @Test fun `mail that arrives while connected is removed too, and so is junk`() {
        val a = Phone(alice).online()
        val b = Phone(bob).online()
        a.bridge.mail(packet("live"))
        eventually("arrived") { b.got.size == 1 }
        eventually("emptied") { broker.retained.isEmpty() }
        broker.retained["${MqttBridge.ROOT}/in/${MqttBridge.mailbox(bob)}/junk"] = byteArrayOf(2, 1, 1)
        b.bridge.stop()
        b.online()
        eventually("junk emptied") { broker.retained.isEmpty() }
        assertEquals(1, b.got.size)
        assertEquals(bob, b.got[0].dst)
    }

    @Test fun `only posts written for this area come in`() {
        val a = Phone(alice).online()
        val b = Phone(bob).online()
        b.bridge.setArea("ttsg1")
        Thread.sleep(500)
        a.bridge.postToArea("ttsg1", post("")) // Meant to look like someone nearby wrote it.
        a.bridge.postToArea("ttsg1", packet("mail in the wrong place"))
        a.bridge.postToArea("ttsg1", post("ttsg1", "x".repeat(5_000)))
        a.bridge.postToArea("ttsg1", post("ttsg1", "fine"))
        eventually("the good one") { b.got.isNotEmpty() }
        assertEquals("fine", (PublicPost.open(b.got.single()).second.body as Body.RoomText).text)
    }
}
