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

    @Test fun `nobody listening is a quick no`() = runBlocking {
        assertFalse(FastStream.fetch("127.0.0.1", 1, ByteArray(16), 0, 500) { })
    }

    @Test fun `only addresses on a shared network are called`() {
        val mine = listOf("192.168.1.20", "10.0.0.5")
        assertEquals(listOf("192.168.1.7"), FastStream.shared(mine, listOf("192.168.1.7", "8.8.8.8", "192.168.1.20", "example.com", "10.0.1.5")))
    }
}
