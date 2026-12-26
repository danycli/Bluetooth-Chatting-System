package com.example.bluetoothchattingsystem

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.bluetoothchattingsystem.data.local.MessageEntity
import com.example.bluetoothchattingsystem.data.local.MessageKind
import com.example.bluetoothchattingsystem.data.local.MessageStatus
import com.example.bluetoothchattingsystem.data.local.MessageWithAttachment
import com.example.bluetoothchattingsystem.mesh.Body
import com.example.bluetoothchattingsystem.mesh.Content
import com.example.bluetoothchattingsystem.mesh.Identity
import com.example.bluetoothchattingsystem.mesh.NoiseHandshake
import com.example.bluetoothchattingsystem.mesh.Packet
import com.example.bluetoothchattingsystem.mesh.PacketType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Sends one of everything on a real phone, through the same code the screens use. Practice mode
 * supplies the other side, so no second phone and no Bluetooth is needed.
 */
@RunWith(AndroidJUnit4::class)
class PracticeChatTest {
    private val app = ApplicationProvider.getApplicationContext<BChatApplication>()
    private val repository = app.repository
    private val before = app.settings.now

    @Before
    fun practice() = app.settings.update { it.copy(name = it.name.ifBlank { "Tester" }, onboarded = true, demo = true) }

    @After
    fun restore() {
        app.settings.update { before }
        // The test runner ends the app at once, so wait until the setting is on disk.
        app.getSharedPreferences("bchat_prefs", Context.MODE_PRIVATE).edit().commit()
    }

    /** Zara is a direct neighbour, Omar is reached through her. */
    private suspend fun idOf(name: String): String = withTimeout(20_000) {
        repository.peers.first { all -> all.values.any { it.profile.name.startsWith(name) } }
            .values.first { it.profile.name.startsWith(name) }.peerId
    }

    private suspend fun waitFor(peerId: String, what: (MessageWithAttachment) -> Boolean): MessageWithAttachment =
        withTimeout(20_000) { repository.thread(peerId, 100).first { rows -> rows.any(what) }.first(what) }

    private fun MessageEntity.sentSince(start: Long) = outgoing && sentAt >= start && status == MessageStatus.READ

    @Test
    fun textIsReadAndAnsweredAcrossAHop() {
        runBlocking {
            val omar = idOf("Omar")
            val start = System.currentTimeMillis()
            assertTrue(repository.sendText(omar, "Hello from the test"))
            waitFor(omar) { it.message.sentSince(start) }
            val answer = waitFor(omar) { !it.message.outgoing && it.message.sentAt >= start }
            assertTrue(answer.message.body.isNotBlank())
        }
    }

    @Test
    fun photoIsShrunkAndDelivered() {
        runBlocking {
            val zara = idOf("Zara")
            val source = File(app.cacheDir, "test-photo.jpg")
            val picture = Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888)
            Canvas(picture).apply {
                drawColor(Color.rgb(20, 90, 110))
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                for (i in 0 until 9) {
                    paint.color = Color.rgb(255, 220 - i * 18, 60 + i * 20)
                    drawCircle(300f + i * 300, 1000f + (i % 3 - 1) * 380, 190f, paint)
                }
            }
            source.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            val start = System.currentTimeMillis()
            assertTrue(repository.sendPhoto(zara, Uri.fromFile(source)))
            source.delete()

            val sent = waitFor(zara) { it.message.sentSince(start) && it.message.kind == MessageKind.IMAGE }.attachment!!
            assertTrue("Smaller than the original", maxOf(sent.width, sent.height) < 3000)
            assertEquals("Same shape", 1.5f, sent.width.toFloat() / sent.height, 0.01f)
            assertEquals(sent.size, File(sent.path).length())
        }
    }

    @Test
    fun fileKeepsItsNameAndContent() {
        runBlocking {
            val zara = idOf("Zara")
            val source = File(app.cacheDir, "Trip notes.txt").apply { writeText("Meet at the bridge at 9.\n".repeat(400)) }
            val start = System.currentTimeMillis()
            assertTrue(repository.sendFile(zara, Uri.fromFile(source)))
            val sent = waitFor(zara) { it.message.sentSince(start) && it.message.kind == MessageKind.FILE }.attachment!!
            assertEquals("Trip notes.txt", sent.name)
            assertEquals(source.readText(), File(sent.path).readText())
            source.delete()
        }
    }

    /** A stranger's mail can arrive in any order and more than once. */
    @Test
    fun deletedMessagesStayDeleted() {
        runBlocking {
            val stranger = Identity.generate()
            fun arrive(content: Content) = repository.engine.inject(
                Packet(PacketType.SEALED, Packet.newId(), Packet.EVERYONE, repository.myId, NoiseHandshake.sealTo(repository.identity.keys, stranger, content.encode()))
            )
            suspend fun texts() = repository.thread(stranger.peerId, 100).first().map { it.message.body }
            val now = System.currentTimeMillis()
            val takenBack = Content.new(Body.Text("taken back"), now)
            val unwanted = Content.new(Body.Text("unwanted"), now)
            arrive(Content.new(Body.Delete(takenBack.id), now))
            arrive(takenBack)
            arrive(unwanted)
            val row = waitFor(stranger.peerId) { it.message.body == "unwanted" }
            assertEquals(listOf("unwanted"), texts())
            repository.deleteForMe(row.message)
            arrive(unwanted)
            arrive(Content.new(Body.Text("last"), now))
            waitFor(stranger.peerId) { it.message.body == "last" }
            assertEquals(listOf("last"), texts())
            repository.clearThread(stranger.peerId)
        }
    }
}
