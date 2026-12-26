package com.example.bluetoothchattingsystem.media

import com.example.bluetoothchattingsystem.data.local.MediaState
import com.example.bluetoothchattingsystem.mesh.Body
import com.example.bluetoothchattingsystem.mesh.CryptoException
import com.example.bluetoothchattingsystem.mesh.MediaInfo
import com.example.bluetoothchattingsystem.mesh.StreamPiece
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.BitSet
import kotlin.coroutines.CoroutineContext

/**
 * Moves files in small encrypted chunks. The receiver is in charge: it asks for the pieces it lacks,
 * so lost pieces, a dropped link or a restart only mean asking again.
 *
 * State lives on [scope], whose dispatcher must run one task at a time.
 */
class TransferManager(
    private val scope: CoroutineScope,
    private val port: Port,
    private val io: CoroutineContext = Dispatchers.IO
) {
    interface Port {
        suspend fun offerChunk(to: String, piece: StreamPiece): Boolean
        suspend fun send(to: String, body: Body)
        fun reachable(peerId: String): Boolean
        suspend fun progress(id: String, state: MediaState, doneBytes: Long)
    }

    class Item(val id: String, val peerId: String, val key: ByteArray, val sha256: ByteArray, val size: Long, val file: File) {
        val chunks: Int get() = ((size + MediaInfo.CHUNK - 1) / MediaInfo.CHUNK).toInt()
        val part: File get() = File(file.path + ".part")
        fun lengthOf(index: Int): Int = minOf(MediaInfo.CHUNK.toLong(), size - index.toLong() * MediaInfo.CHUNK).toInt()
    }

    private inner class Incoming(val item: Item) {
        val have = BitSet(item.chunks)
        val asked = LinkedHashSet<Int>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        var fast = false
        var file: RandomAccessFile? = null
        var saved = 0
        var restarted = false
        var job: Job? = null
    }

    private class Outgoing(val item: Item) {
        val wanted = LinkedHashSet<Int>()
        var top = 0
        var job: Job? = null
    }

    private val incoming = HashMap<String, Incoming>()
    private val outgoing = HashMap<String, Outgoing>()

    // region Receiving

    /** Starts or resumes. [doneBytes] is what an earlier run already saved in one piece from the start. */
    fun receive(item: Item, doneBytes: Long = 0) {
        scope.launch {
            incoming[item.id]?.let { it.wake.trySend(Unit); return@launch }
            val state = Incoming(item)
            incoming[item.id] = state
            state.job = launch {
                try {
                    withContext(io) {
                        item.file.parentFile?.mkdirs()
                        val kept = if (item.part.exists()) minOf(item.part.length(), doneBytes) / MediaInfo.CHUNK else 0
                        state.have.set(0, kept.toInt())
                        state.file = RandomAccessFile(item.part, "rw")
                    }
                    fetch(state)
                } catch (e: java.io.IOException) {
                    port.progress(item.id, MediaState.FAILED, 0)
                } finally {
                    if (incoming[item.id] === state) incoming.remove(item.id)
                    runCatching { state.file?.close() }
                }
            }
        }
    }

    private suspend fun fetch(state: Incoming) {
        val item = state.item
        port.progress(item.id, MediaState.TRANSFERRING, state.have.nextClearBit(0).toLong() * MediaInfo.CHUNK)
        var patience = STALL_MS
        var quiet = 0L
        while (true) {
            if (state.have.cardinality() >= item.chunks) {
                if (finish(state)) return
                continue
            }
            if (!state.fast && port.reachable(item.peerId) && state.asked.size <= LOW_WATER) ask(state)
            val before = state.have.cardinality()
            val waited = patience
            val woken = withTimeoutOrNull(patience) { state.wake.receive() } != null
            if (state.have.cardinality() > before) {
                patience = STALL_MS
                quiet = 0
            } else if (!woken && !port.reachable(item.peerId)) {
                // Their side is gone. After half a day a tap starts it again, from where it stopped.
                quiet += waited
                patience = MAX_STALL_MS
                state.asked.clear()
                if (quiet >= GIVE_UP_MS) {
                    port.progress(item.id, MediaState.OFFERED, minOf(state.have.nextClearBit(0).toLong() * MediaInfo.CHUNK, item.size))
                    return
                }
            } else if (state.asked.isNotEmpty()) {
                // Nothing came for a while: assume the requested pieces are lost, and slow down each time.
                state.asked.clear()
                patience = (patience * 2).coerceAtMost(MAX_STALL_MS)
            }
            val solid = state.have.nextClearBit(0)
            if (solid - state.saved >= SAVE_EVERY) {
                state.saved = solid
                port.progress(item.id, MediaState.TRANSFERRING, minOf(solid.toLong() * MediaInfo.CHUNK, item.size))
            }
        }
    }

    private suspend fun ask(state: Incoming) {
        val ranges = ArrayList<IntRange>()
        var room = WINDOW - state.asked.size
        var i = state.have.nextClearBit(0)
        while (room > 0 && i < state.item.chunks && ranges.size < MAX_RANGES) {
            if (i in state.asked || state.have[i]) { i++; continue }
            val start = i
            while (i < state.item.chunks && room > 0 && !state.have[i] && i !in state.asked) {
                state.asked += i
                i++
                room--
            }
            ranges += start until i
        }
        if (ranges.isNotEmpty()) port.send(state.item.peerId, Body.MediaPull(state.item.id, ranges))
    }

    /** Called for every chunk, whichever way it came. False when it is not wanted. */
    suspend fun onChunk(from: String, piece: StreamPiece): Boolean {
        val state = incoming[piece.streamId] ?: return false
        val item = state.item
        val file = state.file ?: return false
        if (item.peerId != from || piece.index !in 0 until item.chunks || state.have[piece.index]) return false
        val plain = try {
            piece.open(item.key)
        } catch (e: CryptoException) {
            return false
        }
        if (plain.size != item.lengthOf(piece.index)) return false
        try {
            withContext(io) {
                synchronized(file) {
                    file.seek(piece.index.toLong() * MediaInfo.CHUNK)
                    file.write(plain)
                }
            }
        } catch (e: java.io.IOException) {
            state.job?.cancel()
            port.progress(item.id, MediaState.FAILED, 0)
            return false
        }
        state.have.set(piece.index)
        state.asked.remove(piece.index)
        state.wake.trySend(Unit)
        return true
    }

    private suspend fun finish(state: Incoming): Boolean {
        val item = state.item
        val good = withContext(io) {
            state.file?.fd?.sync()
            item.part.sha256().contentEquals(item.sha256)
        }
        if (good) {
            withContext(io) {
                state.file?.close()
                item.file.delete()
                if (!item.part.renameTo(item.file)) throw java.io.IOException("could not store the file")
            }
            port.progress(item.id, MediaState.READY, item.size)
            port.send(item.peerId, Body.MediaDone(item.id))
            return true
        }
        if (state.restarted) {
            withContext(io) { item.part.delete() }
            port.progress(item.id, MediaState.FAILED, 0)
            return true
        }
        state.restarted = true
        state.have.clear()
        state.asked.clear()
        state.saved = 0
        return false
    }

    /** While a faster road delivers the chunks, do not ask for them over Bluetooth as well. */
    fun setFast(id: String, on: Boolean) {
        scope.launch {
            incoming[id]?.let {
                it.fast = on
                it.asked.clear()
                it.wake.trySend(Unit)
            }
        }
    }

    fun missingFrom(id: String): Int? = incoming[id]?.have?.nextClearBit(0)

    fun isReceiving(id: String): Boolean = id in incoming

    // endregion
    // region Sending

    fun serve(item: Item, ranges: List<IntRange>) {
        scope.launch {
            val state = outgoing.getOrPut(item.id) { Outgoing(item) }
            for (range in ranges.take(MAX_RANGES)) for (i in range) {
                if (i in 0 until item.chunks && state.wanted.size < WINDOW * 2) state.wanted += i
            }
            if (state.job?.isActive != true) state.job = launch { push(state) }
        }
    }

    private suspend fun push(state: Outgoing) {
        val item = state.item
        val file = try {
            withContext(io) { RandomAccessFile(item.file, "r") }
        } catch (e: java.io.IOException) {
            outgoing.remove(item.id)
            port.send(item.peerId, Body.MediaGone(item.id))
            return
        }
        file.use {
            while (true) {
                val index = state.wanted.firstOrNull() ?: break
                state.wanted.remove(index)
                val piece = withContext(io) { read(file, item, index) }
                while (!port.offerChunk(item.peerId, piece)) {
                    if (!port.reachable(item.peerId)) {
                        state.wanted.clear() // They will ask again when they are back.
                        return
                    }
                    delay(25)
                }
                if (index >= state.top) {
                    state.top = index + 1
                    if (state.top % SAVE_EVERY == 0) {
                        port.progress(item.id, MediaState.TRANSFERRING, minOf(state.top.toLong() * MediaInfo.CHUNK, item.size))
                    }
                }
            }
        }
    }

    fun cancel(id: String) {
        scope.launch {
            incoming.remove(id)?.let { it.job?.cancel(); it.item.part.delete() }
            outgoing.remove(id)?.job?.cancel()
        }
    }

    fun cancelAll() {
        scope.launch { (incoming.keys + outgoing.keys).forEach { cancel(it) } }
    }

    fun onReachable(peerId: String) {
        scope.launch {
            incoming.values.filter { it.item.peerId == peerId }.forEach { it.asked.clear(); it.wake.trySend(Unit) }
        }
    }

    // endregion

    companion object {
        private const val WINDOW = 96
        private const val LOW_WATER = 40
        private const val MAX_RANGES = 40
        private const val SAVE_EVERY = 12
        private const val STALL_MS = 8_000L
        private const val MAX_STALL_MS = 60_000L
        const val GIVE_UP_MS = 12 * 3600_000L

        fun read(file: RandomAccessFile, item: Item, index: Int): StreamPiece {
            val plain = ByteArray(item.lengthOf(index))
            file.seek(index.toLong() * MediaInfo.CHUNK)
            file.readFully(plain)
            return StreamPiece.seal(item.id, item.key, index, plain)
        }
    }
}

fun File.sha256(): ByteArray {
    val md = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            md.update(buffer, 0, n)
        }
    }
    return md.digest()
}
