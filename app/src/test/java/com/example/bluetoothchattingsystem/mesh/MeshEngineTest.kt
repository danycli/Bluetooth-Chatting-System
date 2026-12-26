package com.example.bluetoothchattingsystem.mesh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MeshEngineTest {

    private fun mesh(mtu: Int = 180, body: suspend TestScope.(FakeAir) -> Unit) = runTest {
        body(FakeAir(this, backgroundScope, mtu))
    }

    private fun TestScope.pass(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test
    fun `two neighbours exchange messages and receipts`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        air.connect(a, b); pass(2_000)
        assertEquals("b", a.engine.peers.value[b.identity.peerId]?.profile?.name)
        assertEquals(1, a.engine.peers.value[b.identity.peerId]?.hops)
        val ids = (1..20).map { a.text(b, "message $it") }
        b.text(a, "reply"); pass(3_000)
        assertEquals((1..20).map { "message $it" }, b.texts)
        assertEquals(listOf("reply"), a.texts)
        assertEquals(ids.toSet(), a.delivered.toSet())
        assertTrue(a.store.entries.isEmpty())
    }

    @Test
    fun `works at the smallest Bluetooth packet size`() = mesh(mtu = 20) { air ->
        val a = air.Node("a"); val b = air.Node("b")
        air.connect(a, b); pass(5_000)
        val long = "یہ ایک لمبا پیغام ہے ".repeat(100)
        a.text(b, long); pass(10_000)
        assertEquals(listOf(long), b.texts)
    }

    @Test
    fun `message crosses several hops and nobody else can read it`() = mesh { air ->
        val n = (0..4).map { air.Node("n$it") }
        for (i in 0..3) air.connect(n[i], n[i + 1])
        pass(5_000)
        assertEquals(4, n[0].engine.peers.value[n[4].identity.peerId]?.hops)
        val id = n[0].text(n[4], "far away"); pass(3_000)
        assertEquals(listOf("far away"), n[4].texts)
        assertEquals(listOf(id), n[0].delivered)
        for (i in 1..3) assertTrue(n[i].inbox.isEmpty())
    }

    @Test
    fun `a loop in the mesh does not duplicate or storm`() = mesh { air ->
        val n = (0..3).map { air.Node("n$it") }
        for (i in 0..3) for (j in i + 1..3) air.connect(n[i], n[j])
        pass(5_000)
        n[0].engine.postToRoom(Content.new(Body.RoomText("", 1, "n0", "hello all"), 0)); pass(3_000)
        for (i in 1..3) assertEquals(1, n[i].room.size)
        assertTrue(n.sumOf { it.engine.stats.value.relayed } < 200)
    }

    @Test
    fun `message waits until the recipient comes into range`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        val id = a.text(b, "later"); pass(60_000)
        assertEquals(1, a.store.entries.size)
        air.connect(a, b); pass(3_000)
        assertEquals(listOf("later"), b.texts)
        assertEquals(listOf(id), a.delivered)
    }

    @Test
    fun `waiting messages survive a restart`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        a.text(b, "persisted"); pass(1_000)
        val reborn = air.Node("a", a.identity, a.store); pass(100)
        air.connect(reborn, b); pass(3_000)
        assertEquals(listOf("persisted"), b.texts)
    }

    @Test
    fun `a passer-by carries the message to someone the sender never meets`() = mesh { air ->
        val a = air.Node("a"); val c = air.Node("courier"); val b = air.Node("b")
        val first = air.connect(a, c); pass(3_000)
        a.text(b, "by hand"); pass(2_000)
        first.cut(); pass(600_000)
        assertEquals(1, c.engine.stats.value.carried)
        air.connect(c, b); pass(5_000)
        assertEquals(listOf("by hand"), b.texts)
        assertEquals(a.identity.peerId, b.inbox.single().first)
        assertEquals(0, c.engine.stats.value.carried - c.store.entries.values.count { it.dst == a.identity.peerId })
        // The receipt travels back the same way.
        air.connect(c, a); pass(5_000)
        assertEquals(1, a.delivered.size)
    }

    @Test
    fun `someone who restarted their app is reached over the new link, whoever dials`() = mesh { air ->
        for (restartedDials in listOf(true, false)) for (flip in listOf(true, false)) {
            val ids = listOf(Identity.generate(), Identity.generate()).sortedBy { it.peerId }
            val a = air.Node("a", ids[if (flip) 1 else 0]); val b = air.Node("b", ids[if (flip) 0 else 1])
            air.connect(a, b); pass(60_000)
            // The old link is never reported as closed.
            val reborn = air.Node("b", b.identity, b.store)
            if (restartedDials) air.connect(reborn, a) else air.connect(a, reborn)
            pass(3_000)
            a.text(reborn, "welcome back"); pass(3_000)
            assertEquals(listOf("welcome back"), reborn.texts)
            assertEquals(1, a.engine.stats.value.links)
        }
    }

    @Test
    fun `practice people and practice posts stay on this phone`() = mesh { air ->
        val a = air.Node("a"); val bot = air.Node("bot"); val real = air.Node("real")
        a.engine.localPeers = setOf(bot.identity.peerId)
        val practice = air.connect(a, bot); pass(3_000)
        bot.engine.postToRoom(Content.new(Body.RoomText("", 1, "bot", "practice post"), 0)); pass(2_000)
        assertEquals(1, a.room.size)
        practice.cut(); a.engine.forgetRoom()
        a.text(bot, "practice message"); air.connect(a, real); pass(200_000)
        assertTrue(real.room.isEmpty())
        assertEquals(0, real.engine.stats.value.carried)
        assertTrue(a.unroutable.isEmpty())
    }

    @Test
    fun `a new link survives sending everything that was waiting`() = mesh { air ->
        val a = air.Node("a", movingClock = true); val b = air.Node("b", movingClock = true)
        repeat(5) { a.text(b, "queued $it") }
        air.connect(a, b); pass(2_000)
        assertEquals(1, a.engine.stats.value.links)
        assertEquals((0..4).map { "queued $it" }, b.texts)
        assertEquals(5, a.delivered.size)
    }

    @Test
    fun `a link that stops answering is given up so that a new one can take over`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        air.connect(a, b); pass(3_000)
        air.lossRate = 1.0
        a.text(b, "anyone there"); pass(30_000)
        assertEquals(0, a.engine.stats.value.links)
        air.lossRate = 0.0
        air.connect(a, b); pass(3_000)
        assertEquals(listOf("anyone there"), b.texts)
        assertEquals(1, a.delivered.size)
    }

    @Test
    fun `a dead link is noticed without sending anything, a quiet one is kept`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        air.connect(a, b); pass(600_000)
        assertEquals(1, a.engine.stats.value.links)
        air.lossRate = 1.0; pass(50_000)
        assertEquals(0, a.engine.stats.value.links)
    }

    @Test
    fun `lost segments are recovered by retries without duplicates`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        air.connect(a, b); pass(3_000)
        air.lossRate = 0.15
        repeat(15) { a.text(b, "m$it") }
        pass(900_000)
        assertEquals((0..14).map { "m$it" }.toSet(), b.texts.toSet())
        assertEquals(15, b.texts.size)
        assertEquals(15, a.delivered.size)
    }

    @Test
    fun `both sides keep the same link when they dial each other at once`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        air.connect(a, b); air.connect(b, a); pass(5_000)
        assertEquals(1, a.engine.stats.value.links)
        assertEquals(1, b.engine.stats.value.links)
        a.text(b, "one link"); pass(2_000)
        assertEquals(listOf("one link"), b.texts)
    }

    @Test
    fun `traffic takes another route when a relay leaves`() = mesh { air ->
        val a = air.Node("a"); val r1 = air.Node("r1"); val r2 = air.Node("r2"); val b = air.Node("b")
        val viaR1 = air.connect(a, r1); air.connect(r1, b); air.connect(a, r2); air.connect(r2, b)
        pass(70_000)
        viaR1.cut(); pass(1_000)
        a.text(b, "rerouted"); pass(3_000)
        assertEquals(listOf("rerouted"), b.texts)
    }

    @Test
    fun `peers disappear when their link goes and come back`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        val cable = air.connect(a, b); pass(3_000)
        cable.cut(); pass(1_000)
        assertTrue(a.engine.peers.value.isEmpty())
        air.connect(b, a); pass(3_000)
        assertEquals(1, a.engine.peers.value.size)
        assertEquals(2, a.seenPeers.size)
    }

    @Test
    fun `blocked people are ignored but still relayed for others`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b"); val c = air.Node("c")
        air.connect(a, b); air.connect(b, c); pass(3_000)
        b.engine.setBlocked(setOf(a.identity.peerId))
        a.text(b, "spam"); a.text(c, "through"); pass(5_000)
        assertTrue(b.texts.isEmpty())
        assertTrue(a.delivered.size == 1)
        assertEquals(listOf("through"), c.texts)
    }

    @Test
    fun `nothing is confirmed until the receiver has stored it`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        b.accept = false
        air.connect(a, b); pass(3_000)
        a.text(b, "disk full"); pass(5_000)
        assertTrue(a.delivered.isEmpty())
        b.accept = true; pass(200_000)
        assertEquals(1, a.delivered.size)
    }

    @Test
    fun `undeliverable messages expire and are reported`() = mesh { air ->
        val a = air.Node("a", config = MeshConfig(ownExpiryMs = 60_000)); val b = air.Node("b")
        val id = a.text(b, "never"); pass(70_000)
        assertEquals(listOf(id), a.expired)
        assertTrue(a.store.entries.isEmpty())
    }

    @Test
    fun `newcomers get recent room messages and a rename spreads`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b"); val c = air.Node("c")
        air.connect(a, b); pass(3_000)
        a.engine.postToRoom(Content.new(Body.RoomText("", 1, "a", "earlier"), 0)); pass(2_000)
        air.connect(b, c); pass(3_000)
        assertEquals(1, c.room.size)
        a.engine.setProfile(Profile("Ayesha", 9)); pass(2_000)
        assertEquals("Ayesha", c.engine.peers.value[a.identity.peerId]?.profile?.name)
        assertEquals(2, c.engine.peers.value[a.identity.peerId]?.hops)
    }

    @Test
    fun `chunks travel over hops and the queue pushes back`() = mesh { air ->
        val a = air.Node("a"); val r = air.Node("r"); val b = air.Node("b")
        air.connect(a, r); air.connect(r, b); pass(3_000)
        val key = Crypto.randomBytes(32); val stream = ContentId.new()
        var refused = 0
        repeat(200) { i ->
            while (!a.engine.offerChunk(b.identity.peerId, StreamPiece.seal(stream, key, i, ByteArray(2048) { i.toByte() }))) {
                refused++; pass(50)
            }
        }
        pass(30_000)
        assertTrue(refused > 0)
        assertEquals((0..199).toList(), b.pieces.map { it.index })
        assertEquals(7.toByte(), b.pieces[7].open(key)[0])
    }

    @Test
    fun `a message with no route is offered to the bridge and works when injected`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        a.text(b, "over the internet"); pass(1_000)
        val packet = Packet.decode(a.unroutable.single().encode())
        b.engine.inject(packet); pass(1_000)
        assertEquals(listOf("over the internet"), b.texts)
        a.engine.inject(b.unroutable.single()); pass(1_000)
        assertEquals(1, a.delivered.size)
    }

    @Test
    fun `garbage from a hostile device is dropped without harm`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        val cable = air.connect(a, b); pass(3_000)
        val rnd = kotlin.random.Random(3)
        repeat(500) { b.engine.onSegment(cable.atB, rnd.nextBytes(rnd.nextInt(0, 60))) }
        pass(1_000)
        a.text(b, "still fine"); pass(60_000)
        assertEquals(listOf("still fine"), b.texts)
    }

    @Test
    fun `undelivered mail is offered to the bridge again on request`() = mesh { air ->
        val a = air.Node("a"); val b = air.Node("b")
        a.text(b, "lost by the relay"); pass(60_000)
        assertEquals(1, a.unroutable.size)
        a.engine.offerAgain(); pass(1_000)
        assertEquals(2, a.unroutable.size)
        b.engine.inject(a.unroutable[1]); pass(1_000)
        assertEquals(listOf("lost by the relay"), b.texts)
    }

    @Test
    fun `a message sent while old mail is still loading goes to the bridge once`() = mesh { air ->
        val store = MemoryStore().apply { ready = CompletableDeferred() }
        val a = air.Node("a", store = store); val b = air.Node("b")
        a.text(b, "early bird"); store.ready.complete(Unit); pass(60_000)
        assertEquals(1, a.unroutable.size)
    }

    @Test
    fun `a crowd of made-up people cannot push out the real ones`() = mesh { air ->
        val config = MeshConfig(maxNodes = 40)
        val a = air.Node("a", config = config); val friend = air.Node("friend"); val liar = air.Node("liar")
        air.connect(a, liar); air.connect(liar, friend); pass(3_000)
        a.engine.known = setOf(friend.identity.peerId)
        assertTrue(friend.identity.peerId in a.engine.peers.value)
        repeat(200) { i ->
            val fake = Announcement.create(Identity.generate(), Profile("fake$i", 1), 0)
            liar.engine.inject(fake) // Ignored: being online is not being nearby.
            liar.flood(fake); pass(100)
        }
        pass(5_000)
        val people = a.engine.peers.value
        assertTrue("${people.size} remembered", people.size in 3..40)
        assertTrue(friend.identity.peerId in people && liar.identity.peerId in people)
    }

    @Test
    fun `an oversized announcement is refused`() = mesh { air ->
        val a = air.Node("a"); val liar = air.Node("liar")
        air.connect(a, liar); pass(3_000)
        val who = Identity.generate()
        val body = WireWriter().raw(who.keys.encoded()).i64(0).also { Profile("big", 1).write(it) }.raw(ByteArray(5_000)).toByteArray()
        val signed = who.sign("bchat-announce-2".toByteArray() + body) + body
        liar.flood(Packet(PacketType.ANNOUNCE, Packet.newId(), who.peerId, Packet.EVERYONE, signed)); pass(2_000)
        assertFalse(who.peerId in a.engine.peers.value)
    }
}
