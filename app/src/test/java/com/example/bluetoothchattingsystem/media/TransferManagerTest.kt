package com.example.bluetoothchattingsystem.media

import com.example.bluetoothchattingsystem.data.local.MediaState
import com.example.bluetoothchattingsystem.mesh.Body
import com.example.bluetoothchattingsystem.mesh.ContentId
import com.example.bluetoothchattingsystem.mesh.Crypto
import com.example.bluetoothchattingsystem.mesh.MediaInfo
import com.example.bluetoothchattingsystem.mesh.StreamPiece
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class TransferManagerTest {
    @get:Rule val dir = TemporaryFolder()

    /** Two managers joined by a slow road that can lose, repeat and damage chunks. */
    private inner class Pair(val test: TestScope, size: Int) {
        val content = Random(1).nextBytes(size)
        val source: File = dir.newFile().apply { writeBytes(content) }
        val target = File(dir.root, "inbox/received")
        val key = Crypto.randomBytes(32)
        val id = ContentId.new()
        var hash = source.sha256()
        var up = true
        var loss = 0.0
        var damage = false
        var sent = 0
        val states = ArrayList<MediaState>()
        val senderStates = ArrayList<MediaState>()
        var saved = 0L
        private val random = Random(7)
        private val io = StandardTestDispatcher(test.testScheduler)
        lateinit var receiver: TransferManager

        val sender: TransferManager = TransferManager(test.backgroundScope, object : Side() {
            override suspend fun offerChunk(to: String, piece: StreamPiece): Boolean {
                delay(5)
                if (!up) return false
                sent++
                if (random.nextDouble() < loss) return true
                val copy = if (damage && random.nextInt(5) == 0) StreamPiece(piece.streamId, piece.index, piece.cipher.copyOf().also { it[0] = (it[0] + 1).toByte() }) else piece
                receiver.onChunk("alice", copy)
                if (random.nextInt(10) == 0) receiver.onChunk("alice", copy)
                return true
            }
            override suspend fun send(to: String, body: Body) { if (body is Body.MediaGone) states += MediaState.FAILED }
            override suspend fun progress(id: String, state: MediaState, doneBytes: Long) { senderStates += state }
        }, io)

        private var life: Job? = null

        /** A fresh start of the app: whatever the previous one was doing ends. */
        fun newReceiver(): TransferManager {
            life?.cancel()
            test.runCurrent()
            val job = Job(test.backgroundScope.coroutineContext[Job]).also { life = it }
            return startOn(CoroutineScope(test.backgroundScope.coroutineContext + job))
        }

        private fun startOn(scope: CoroutineScope) = TransferManager(scope, object : Side() {
            override suspend fun offerChunk(to: String, piece: StreamPiece) = error("the receiver sends no chunks")
            override suspend fun send(to: String, body: Body) {
                if (!up) return
                if (body is Body.MediaPull) sender.serve(item("bob", source), body.ranges)
            }
            override suspend fun progress(id: String, state: MediaState, doneBytes: Long) { states += state; saved = doneBytes }
        }, io).also { receiver = it }

        private abstract inner class Side : TransferManager.Port {
            override fun reachable(peerId: String) = up
        }

        fun item(peer: String, file: File) = TransferManager.Item(id, peer, key, hash, content.size.toLong(), file)
        fun fetch(from: Long = 0) = receiver.receive(item("alice", target), from)
        fun pass(ms: Long) { test.advanceTimeBy(ms); test.runCurrent() }
    }

    @Test fun `a file arrives whole`() = runTest {
        val p = Pair(this, 300_001).apply { newReceiver(); fetch() }
        p.pass(20_000)
        assertEquals(MediaState.READY, p.states.last())
        assertArrayEquals(p.content, p.target.readBytes())
        assertFalse(File(p.target.path + ".part").exists())
        assertTrue("sent ${p.sent}", p.sent <= 300_001 / MediaInfo.CHUNK + 1)
    }

    @Test fun `tiny and exact sizes work`() = runTest {
        for (size in listOf(1, MediaInfo.CHUNK, MediaInfo.CHUNK * 2, MediaInfo.CHUNK + 1)) {
            val p = Pair(this, size).apply { newReceiver(); fetch() }
            p.pass(5_000)
            assertArrayEquals("size $size", p.content, p.target.readBytes())
            p.target.delete()
        }
    }

    @Test fun `lost, repeated and damaged pieces are repaired`() = runTest {
        val p = Pair(this, 200_000).apply { loss = 0.2; damage = true; newReceiver(); fetch() }
        p.pass(900_000)
        assertEquals(MediaState.READY, p.states.last())
        assertArrayEquals(p.content, p.target.readBytes())
    }

    @Test fun `it continues after the people were apart`() = runTest {
        val p = Pair(this, 400_000).apply { newReceiver(); fetch() }
        p.pass(400)
        p.up = false
        p.pass(3_600_000)
        assertEquals(MediaState.TRANSFERRING, p.states.last())
        val before = p.sent
        p.up = true
        p.receiver.onReachable("alice")
        p.pass(20_000)
        assertArrayEquals(p.content, p.target.readBytes())
        assertTrue("only the rest is sent again", p.sent - before < 400_000 / MediaInfo.CHUNK)
    }

    @Test fun `it continues after the app was restarted`() = runTest {
        val p = Pair(this, 400_000).apply { newReceiver(); fetch() }
        p.pass(500)
        p.up = false
        p.pass(100) // The sender notices and drops what it still had queued.
        val saved = p.saved
        assertTrue(saved > 0)
        val before = p.sent
        p.newReceiver()
        p.up = true
        p.fetch(saved)
        p.pass(20_000)
        assertArrayEquals(p.content, p.target.readBytes())
        assertTrue(p.sent - before <= (400_000 - saved) / MediaInfo.CHUNK + 1)
    }

    @Test fun `a file that does not match its fingerprint is refused`() = runTest {
        val p = Pair(this, 50_000).apply { hash = ByteArray(32); newReceiver(); fetch() }
        p.pass(120_000)
        assertEquals(MediaState.FAILED, p.states.last())
        assertFalse(p.target.exists())
    }

    @Test fun `a stranger cannot slip in pieces`() = runTest {
        val p = Pair(this, 50_000).apply { up = false; newReceiver(); fetch() }
        p.pass(100)
        val piece = StreamPiece.seal(p.id, p.key, 0, ByteArray(MediaInfo.CHUNK))
        assertFalse(p.receiver.onChunk("mallory", piece))
        assertFalse(p.receiver.onChunk("alice", StreamPiece.seal(p.id, p.key, 999, ByteArray(10))))
        assertFalse(p.receiver.onChunk("alice", StreamPiece.seal(p.id, p.key, 0, ByteArray(10))))
        assertTrue(p.receiver.onChunk("alice", piece))
    }

    @Test fun `a cancelled download can be started again`() = runTest {
        val p = Pair(this, 300_000).apply { newReceiver(); fetch() }
        p.pass(200)
        p.receiver.cancel(p.id)
        p.fetch()
        p.pass(30_000)
        assertArrayEquals(p.content, p.target.readBytes())
    }

    @Test fun `the other side learns when the file is gone`() = runTest {
        val p = Pair(this, 50_000).apply { newReceiver(); source.delete(); fetch() }
        p.pass(1_000)
        assertTrue(MediaState.FAILED in p.states)
    }

    @Test fun `after half a day alone it stops and can be started again where it was`() = runTest {
        val p = Pair(this, 400_000).apply { newReceiver(); fetch() }
        p.pass(400)
        p.up = false
        p.pass(TransferManager.GIVE_UP_MS + 3_600_000)
        assertEquals(MediaState.OFFERED, p.states.last())
        assertFalse(p.receiver.isReceiving(p.id))
        val before = p.sent
        assertTrue(p.saved > 0)
        p.up = true
        p.fetch(p.saved)
        p.pass(20_000)
        assertArrayEquals(p.content, p.target.readBytes())
        assertTrue("only the rest is sent again", p.sent - before < 400_000 / MediaInfo.CHUNK)
    }
}
