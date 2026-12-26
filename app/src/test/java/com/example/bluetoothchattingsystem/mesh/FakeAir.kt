package com.example.bluetoothchattingsystem.mesh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlin.random.Random

/** Pretend radio: ordered byte pipes between engines, with a limited segment size and optional loss. */
class FakeAir(private val test: TestScope, private val scope: CoroutineScope, private val mtu: Int = 180) {
    var lossRate = 0.0
    private val random = Random(42)
    private var counter = 0
    private val cables = ArrayList<Cable>()

    inner class Cable(val a: Node, val b: Node) {
        var up = true
        val atA = End(this, a, dialed = true)
        val atB = End(this, b, dialed = false)
        fun cut() {
            if (!up) return
            up = false
            a.engine.onLinkDown(atA)
            b.engine.onLinkDown(atB)
        }
    }

    inner class End(private val cable: Cable, val owner: Node, override val dialed: Boolean) : Link {
        override val id = "${owner.name}-${counter++}"
        override val maxSegment get() = mtu
        override suspend fun write(segment: ByteArray): Boolean {
            delay(2)
            if (!cable.up) return false
            if (random.nextDouble() >= lossRate) {
                val other = if (this === cable.atA) cable.atB else cable.atA
                other.owner.engine.onSegment(other, segment.copyOf())
            }
            return true
        }
        override fun close() = cable.cut()
    }

    fun connect(a: Node, b: Node): Cable = Cable(a, b).also {
        cables += it
        a.engine.onLinkUp(it.atA)
        b.engine.onLinkUp(it.atB)
    }

    inner class Node(
        val name: String,
        val identity: Identity = Identity.generate(),
        val store: MemoryStore = MemoryStore(),
        config: MeshConfig = MeshConfig(),
        /** Lets the clock move while the engine works, as it does on a phone. */
        movingClock: Boolean = false
    ) : MeshListener {
        private var reads = 0L
        val inbox = ArrayList<Pair<String, Content>>()
        val room = ArrayList<Pair<String, Content>>()
        val delivered = ArrayList<String>()
        val expired = ArrayList<String>()
        val pieces = ArrayList<StreamPiece>()
        val unroutable = ArrayList<Packet>()
        val seenPeers = ArrayList<MeshPeer>()
        var accept = true
        val engine = MeshEngine(
            identity, Profile(name, 1), store, this, scope,
            wallClock = { test.currentTime }, ticks = { test.currentTime + if (movingClock) reads++ else 0 }, config = config
        ).also { it.start() }

        val texts get() = inbox.mapNotNull { (it.second.body as? Body.Text)?.text }
        override suspend fun onContent(from: PeerKeys, content: Content): Boolean {
            if (!accept) return false
            if (inbox.none { it.second.id == content.id }) inbox += from.peerId to content
            return true
        }
        override suspend fun onDelivered(contentId: String) { delivered += contentId }
        override suspend fun onExpired(contentId: String) { expired += contentId }
        override suspend fun onRoomPost(from: PeerKeys, content: Content) { room += from.peerId to content }
        override suspend fun onChunk(from: String, piece: StreamPiece) { pieces += piece }
        override fun onLive(from: String, piece: StreamPiece) { pieces += piece }
        override suspend fun onPeerSeen(peer: MeshPeer) { seenPeers += peer }
        override fun onNoRoute(packet: Packet) { unroutable += packet }

        /** Sends a packet to every neighbour as if it were passing through, whatever is in it. */
        fun flood(packet: Packet) {
            val method = MeshEngine::class.java.getDeclaredMethod("flood", Packet::class.java, Class.forName(MeshEngine::class.java.name + "\$LinkState"))
            method.isAccessible = true
            method.invoke(engine, packet, null)
        }

        suspend fun text(to: Node, text: String): String {
            val content = Content.new(Body.Text(text), test.currentTime)
            engine.send(to.identity.keys, content)
            return content.id
        }
    }
}

class MemoryStore : CourierStore {
    val entries = LinkedHashMap<String, CourierEntry>()
    /** Loading waits for this, to try what happens meanwhile. */
    var ready = CompletableDeferred(Unit)
    override suspend fun loadAll(): List<CourierEntry> { ready.await(); return entries.values.toList() }
    override suspend fun put(entry: CourierEntry) { entries[entry.key] = entry }
    override suspend fun remove(keys: List<String>) { keys.forEach { entries.remove(it) } }
}
