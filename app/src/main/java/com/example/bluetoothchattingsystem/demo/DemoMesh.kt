package com.example.bluetoothchattingsystem.demo

import com.example.bluetoothchattingsystem.mesh.Body
import com.example.bluetoothchattingsystem.mesh.Content
import com.example.bluetoothchattingsystem.mesh.ContentId
import com.example.bluetoothchattingsystem.mesh.CourierEntry
import com.example.bluetoothchattingsystem.mesh.CourierStore
import com.example.bluetoothchattingsystem.mesh.Crypto
import com.example.bluetoothchattingsystem.mesh.Identity
import com.example.bluetoothchattingsystem.mesh.Link
import com.example.bluetoothchattingsystem.mesh.LinkEvents
import com.example.bluetoothchattingsystem.mesh.MeshEngine
import com.example.bluetoothchattingsystem.mesh.MeshListener
import com.example.bluetoothchattingsystem.mesh.PeerKeys
import com.example.bluetoothchattingsystem.mesh.Profile
import com.example.bluetoothchattingsystem.mesh.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pretend people for trying the app alone. They run the real mesh over in-memory links, so
 * encryption, hops and receipts behave exactly as they do between phones.
 */
class DemoMesh(private val mine: LinkEvents) {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val wires = ArrayList<Wire>()

    companion object {
        private fun identityOf(name: String) = Identity.fromSecret(Crypto.sha256("demo-$name-1".toByteArray()) + Crypto.sha256("demo-$name-2".toByteArray()))
        private const val ZARA = "Zara (demo)"
        private const val OMAR = "Omar (demo)"
        fun peerIds(): Set<String> = setOf(identityOf(ZARA).peerId, identityOf(OMAR).peerId)
    }

    fun start() {
        val zara = Bot(ZARA, 3, listOf("Hey! This is a practice chat.", "Your message arrived with no internet involved.", "Try editing or deleting a message."))
        val omar = Bot(OMAR, 5, listOf("Got it. I'm one hop further away, so Zara passed that along.", "She can't read it, though."))
        Wire(mine, zara.engine)
        Wire(zara.engine, omar.engine)
        scope.launch {
            delay(5_000)
            // The same id all day, so starting the app again does not repeat the post.
            val now = System.currentTimeMillis()
            val id = Crypto.sha256("demo-post-${now / 86_400_000}".toByteArray()).copyOf(ContentId.BYTES).toHex()
            omar.engine.postToRoom(Content(id, now, Body.RoomText("", 5, OMAR, "Anyone else at the library?")))
        }
    }

    fun stop() {
        wires.forEach { it.cut() }
        scope.cancel()
    }

    private inner class Bot(name: String, avatar: Int, private val lines: List<String>) : MeshListener {
        private val identity = identityOf(name)
        private var said = 0
        val engine = MeshEngine(identity, Profile(name, avatar), NoStore, this, scope).also { it.start() }

        override suspend fun onContent(from: PeerKeys, content: Content): Boolean {
            if (content.body is Body.Text || content.body is Body.MediaOffer) scope.launch {
                delay(900)
                engine.send(from, Content.new(Body.Read(listOf(content.id)), System.currentTimeMillis()))
                if (content.body !is Body.Text) return@launch
                delay(1_200)
                engine.send(from, Content.new(Body.Text(lines[said++ % lines.size]), System.currentTimeMillis()))
            }
            return true
        }

        override suspend fun onDelivered(contentId: String) = Unit
    }

    private object NoStore : CourierStore {
        override suspend fun loadAll() = emptyList<CourierEntry>()
        override suspend fun put(entry: CourierEntry) = Unit
        override suspend fun remove(keys: List<String>) = Unit
    }

    private inner class Wire(private val a: LinkEvents, private val b: LinkEvents) {
        @Volatile private var up = true
        private val atA = End(true)
        private val atB = End(false)

        init {
            wires += this
            a.onLinkUp(atA)
            b.onLinkUp(atB)
        }

        fun cut() {
            if (!up) return
            up = false
            a.onLinkDown(atA)
            b.onLinkDown(atB)
        }

        private inner class End(override val dialed: Boolean) : Link {
            override val id = "demo-${System.identityHashCode(this)}"
            override val maxSegment = 180
            override suspend fun write(segment: ByteArray): Boolean {
                if (!up) return false
                if (dialed) b.onSegment(atB, segment) else a.onSegment(atA, segment)
                return true
            }
            override fun close() = cut()
        }
    }
}
