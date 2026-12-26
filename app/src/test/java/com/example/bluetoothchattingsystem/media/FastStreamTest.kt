package com.example.bluetoothchattingsystem.media

import com.example.bluetoothchattingsystem.mesh.ContentId
import com.example.bluetoothchattingsystem.mesh.Crypto
import com.example.bluetoothchattingsystem.mesh.StreamPiece
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import kotlin.random.Random

class FastStreamTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun `the rest of a file comes over a socket`() = runBlocking {
        val content = Random(3).nextBytes(1_000_003)
        val file = dir.newFile().apply { writeBytes(content) }
        val item = TransferManager.Item(ContentId.new(), "bob", Crypto.randomBytes(32), file.sha256(), content.size.toLong(), file)
        val server = FastStream.Server(item)
        val serving = async(Dispatchers.IO) { server.serve(10_000) }
        assertFalse("a wrong token gets nothing", FastStream.fetch("127.0.0.1", server.port, ByteArray(16), 0, 2_000) { error("leaked") })
        val pieces = ArrayList<StreamPiece>()
        assertTrue(FastStream.fetch("127.0.0.1", server.port, server.token, 7, 2_000) { pieces += it })
        assertTrue(serving.await())
        assertEquals((7 until item.chunks).toList(), pieces.map { it.index })
        val out = ByteArrayOutputStream()
        pieces.forEach { out.write(it.open(item.key)) }
        assertArrayEquals(content.copyOfRange(7 * 2048, content.size), out.toByteArray())
    }

    @Test fun `a link that is not ready yet is tried again`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val token = ByteArray(16) { 5 }
        val late = async(Dispatchers.IO) {
            Thread.sleep(700)
            ServerSocket(port).use { server ->
                server.soTimeout = 10_000
                server.accept().use { client ->
                    val input = DataInputStream(client.getInputStream())
                    val got = ByteArray(16).also { input.readFully(it) }
                    input.readInt()
                    DataOutputStream(client.getOutputStream()).writeInt(0)
                    input.read()
                    got
                }
            }
        }
        assertTrue(FastStream.fetch("127.0.0.1", port, token, 0, 5_000) { })
        assertArrayEquals(token, late.await())
    }

    @Test fun `nobody listening is a quick no`() = runBlocking {
        assertFalse(FastStream.fetch("127.0.0.1", 1, ByteArray(16), 0, 500) { })
    }

    @Test fun `only addresses on a shared network are called`() {
        val mine = listOf("192.168.1.20", "10.0.0.5")
        assertEquals(listOf("192.168.1.7"), FastStream.shared(mine, listOf("192.168.1.7", "8.8.8.8", "192.168.1.20", "example.com", "10.0.1.5")))
    }

    @Test fun `nothing that needs a name lookup counts as an address`() {
        val mine = listOf("192.168.1.20")
        val tricks = listOf("192.168.1.xyz", "192.168.1.256", "192.168.1.", "192.168.1.7.evil.com", "192.168.1.0x7", "192.168.1.\u0667", "192.168.1.007", "192.168.1. 7")
        assertEquals(emptyList<String>(), FastStream.shared(mine, tricks))
        assertEquals(emptyList<String>(), FastStream.shared(listOf("8.8.8.1"), listOf("8.8.8.8")))
        assertFalse(runBlocking { FastStream.fetch("localhost", 1, ByteArray(16), 0, 500) { } })
    }
}
