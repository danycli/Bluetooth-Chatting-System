package com.example.bluetoothchattingsystem.media

import com.example.bluetoothchattingsystem.mesh.Crypto
import com.example.bluetoothchattingsystem.mesh.StreamPiece
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest

/**
 * The Wi-Fi road for big files. It carries the same encrypted chunks as Bluetooth, so a wrong
 * device on the network learns nothing, and a broken connection just hands back to Bluetooth.
 */
object FastStream {
    private const val END = 0
    private const val MAX_PIECE = 8 * 1024
    private const val RETRY_MS = 250L
    private const val ATTEMPT_MS = 1_500

    class Server(private val item: TransferManager.Item) {
        val token: ByteArray = Crypto.randomBytes(16)
        private val socket = ServerSocket(0)
        val port: Int get() = socket.localPort

        /** Serves one caller who knows the token. */
        suspend fun serve(waitMs: Int, onProgress: suspend (Int) -> Unit = {}): Boolean = withContext(Dispatchers.IO) {
            try {
                val deadline = System.nanoTime() + waitMs * 1_000_000L
                while (true) {
                    val left = ((deadline - System.nanoTime()) / 1_000_000).toInt()
                    if (left <= 0) return@withContext false
                    socket.soTimeout = left
                    socket.accept().use { client ->
                        client.soTimeout = 10_000
                        val input = DataInputStream(client.getInputStream())
                        val offered = ByteArray(16).also { input.readFully(it) }
                        if (!MessageDigest.isEqual(offered, token)) return@use
                        val start = input.readInt()
                        val out = DataOutputStream(BufferedOutputStream(client.getOutputStream(), 64 * 1024))
                        RandomAccessFile(item.file, "r").use { file ->
                            for (i in start.coerceAtLeast(0) until item.chunks) {
                                val bytes = TransferManager.read(file, item, i).encode()
                                out.writeInt(bytes.size)
                                out.write(bytes)
                                if (i % 256 == 0) onProgress(i)
                            }
                        }
                        out.writeInt(END)
                        out.flush()
                        input.read() // Wait for the other side to finish reading before hanging up.
                        return@withContext true
                    }
                }
                @Suppress("UNREACHABLE_CODE") false
            } catch (e: IOException) {
                false
            } finally {
                close()
            }
        }

        fun close() {
            runCatching { socket.close() }
        }
    }

    /** True when the whole rest of the file came through. */
    suspend fun fetch(
        address: String, port: Int, token: ByteArray, start: Int, connectMs: Int,
        onTrouble: (String) -> Unit = {}, onPiece: suspend (StreamPiece) -> Unit
    ): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val target = parse(address) ?: return@withContext false
                connect(InetSocketAddress(target, port), connectMs, onTrouble).use { socket ->
                    socket.soTimeout = 10_000
                    val out = DataOutputStream(socket.getOutputStream())
                    out.write(token)
                    out.writeInt(start)
                    out.flush()
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
                    while (true) {
                        val size = input.readInt()
                        if (size == END) return@withContext true
                        if (size !in 1..MAX_PIECE) return@withContext false
                        onPiece(StreamPiece.decode(ByteArray(size).also { input.readFully(it) }))
                    }
                    @Suppress("UNREACHABLE_CODE") false
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onTrouble("ended early: $e")
                false
            }
        }

    /**
     * Android can announce a new Wi-Fi Direct link before its route works. A call made too early leaves by
     * another road and never gets an answer, so this makes several short calls instead of one long one.
     */
    private suspend fun connect(target: InetSocketAddress, withinMs: Int, onTrouble: (String) -> Unit): Socket {
        val deadline = System.nanoTime() + withinMs * 1_000_000L
        while (true) {
            val left = ((deadline - System.nanoTime()) / 1_000_000).toInt().coerceAtLeast(1)
            val socket = Socket()
            try {
                socket.connect(target, left.coerceAtMost(ATTEMPT_MS))
                return socket
            } catch (e: IOException) {
                socket.close()
                if (left <= RETRY_MS) throw e
                onTrouble("not connected yet: $e")
                delay(RETRY_MS)
            }
        }
    }

    /** This phone's addresses on local networks. */
    fun localAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .take(4)
    }.getOrDefault(emptyList())

    /** Reads four plain numbers. Anything else could make Android look a name up on the internet. */
    private fun parse(address: String): InetAddress? {
        val parts = address.split('.')
        if (parts.size != 4) return null
        val bytes = parts.map { part ->
            if (part.length !in 1..3 || part.any { it !in '0'..'9' } || part.length > 1 && part[0] == '0') return null
            part.toInt().also { if (it > 255) return null }.toByte()
        }
        return InetAddress.getByAddress(bytes.toByteArray())
    }

    /** Only addresses on a network we share: never call a stranger's idea of an internet address. */
    fun shared(mine: List<String>, theirs: List<String>): List<String> =
        theirs.filter { t -> parse(t)?.isSiteLocalAddress == true && mine.any { it != t && it.substringBeforeLast('.') == t.substringBeforeLast('.') } }
}
