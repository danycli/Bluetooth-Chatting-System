package com.example.bluetoothchattingsystem.data

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import androidx.test.core.app.ApplicationProvider
import com.example.bluetoothchattingsystem.data.local.ChatDatabase
import com.example.bluetoothchattingsystem.data.local.MediaState
import com.example.bluetoothchattingsystem.data.local.MessageStatus
import com.example.bluetoothchattingsystem.data.local.MessageWithAttachment
import com.example.bluetoothchattingsystem.mesh.Body
import com.example.bluetoothchattingsystem.mesh.Content
import com.example.bluetoothchattingsystem.mesh.Identity
import com.example.bluetoothchattingsystem.mesh.MediaInfo
import com.example.bluetoothchattingsystem.mesh.MediaKind
import com.example.bluetoothchattingsystem.mesh.NoiseHandshake
import com.example.bluetoothchattingsystem.mesh.Packet
import com.example.bluetoothchattingsystem.mesh.PacketType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** The whole app below the screens, in practice mode: real mesh, database and files. */
@RunWith(RobolectricTestRunner::class)
class ChatRepositoryTest {
    /** Stands in for the phone's keystore, which doesn't exist on a computer. */
    private class PhoneKeystore : Provider("AndroidKeyStore", 1.0, "for tests") {
        init {
            put("KeyStore.AndroidKeyStore", Store::class.java.name)
            put("KeyGenerator.AES", Maker::class.java.name)
        }

        class Maker : KeyGeneratorSpi() {
            private var alias = ""
            override fun engineInit(random: SecureRandom?) = Unit
            override fun engineInit(size: Int, random: SecureRandom?) = Unit
            override fun engineInit(spec: AlgorithmParameterSpec, random: SecureRandom?) { alias = (spec as KeyGenParameterSpec).keystoreAlias }
            override fun engineGenerateKey(): SecretKey = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES").also { keys[alias] = it }
        }

        class Store : KeyStoreSpi() {
            override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
            override fun engineDeleteEntry(alias: String) { keys.remove(alias) }
            override fun engineContainsAlias(alias: String) = keys.containsKey(alias)
            override fun engineSize() = keys.size
            override fun engineAliases() = Collections.enumeration(keys.keys)
            override fun engineIsKeyEntry(alias: String) = keys.containsKey(alias)
            override fun engineIsCertificateEntry(alias: String) = false
            override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
            override fun engineGetCertificate(alias: String): Certificate? = null
            override fun engineGetCertificateAlias(cert: Certificate): String? = null
            override fun engineGetCreationDate(alias: String): Date? = null
            override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>?) = Unit
            override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>?) = Unit
            override fun engineSetCertificateEntry(alias: String, cert: Certificate) = Unit
            override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
            override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        }

        companion object { val keys = ConcurrentHashMap<String, SecretKey>() }
    }

    init { if (Security.getProvider("AndroidKeyStore") == null) Security.addProvider(PhoneKeystore()) }

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings = Settings(app)
    private val repository by lazy { ChatRepository(app, ChatDatabase.open(app), settings).also { it.start() } }

    private fun practice(test: suspend () -> Unit) {
        settings.update { it.copy(name = "Tester", onboarded = true, demo = true) }
        runBlocking { test() }
    }

    private suspend fun idOf(name: String): String = withTimeout(20_000) {
        repository.peers.first { all -> all.values.any { it.profile.name.startsWith(name) } }.values.first { it.profile.name.startsWith(name) }.peerId
    }

    private suspend fun waitFor(peerId: String, what: (MessageWithAttachment) -> Boolean): MessageWithAttachment =
        withTimeout(20_000) { repository.thread(peerId, 100).first { it.any(what) }.first(what) }

    private fun arrive(from: Identity, content: Content) = repository.engine.inject(
        Packet(PacketType.SEALED, Packet.newId(), Packet.EVERYONE, repository.myId, NoiseHandshake.sealTo(repository.identity.keys, from, content.encode()))
    )

    private suspend fun texts(peerId: String) = repository.thread(peerId, 100).first().map { it.message.body }

    @Test fun `a message crosses a hop, is read and answered, also after deleting all chats`() = practice {
        for (round in 1..2) {
            val omar = idOf("Omar")
            assertTrue("sending in round $round", repository.sendText(omar, "hello $round"))
            waitFor(omar) { it.message.body == "hello $round" && it.message.status == MessageStatus.READ }
            waitFor(omar) { !it.message.outgoing }
            repository.clearAllThreads()
            assertEquals("left over in round $round", emptyList<String>(), texts(omar))
        }
    }

    @Test fun `what was deleted does not come back`() = practice {
        val stranger = Identity.generate()
        val now = System.currentTimeMillis()
        val takenBack = Content.new(Body.Text("taken back"), now)
        val unwanted = Content.new(Body.Text("unwanted"), now)
        arrive(stranger, Content.new(Body.Delete(takenBack.id), now))
        arrive(stranger, takenBack)
        arrive(stranger, unwanted)
        val row = waitFor(stranger.peerId) { it.message.body == "unwanted" }
        assertEquals(listOf("unwanted"), texts(stranger.peerId))
        repository.deleteForMe(row.message)
        arrive(stranger, unwanted)
        arrive(stranger, Content.new(Body.Text("second"), now))
        waitFor(stranger.peerId) { it.message.body == "second" }
        assertEquals(listOf("second"), texts(stranger.peerId))
        // Taking back works only on one's own messages.
        val second = waitFor(stranger.peerId) { true }.message.id
        arrive(Identity.generate(), Content.new(Body.Delete(second), now))
        repository.clearThread(stranger.peerId)
        arrive(stranger, unwanted)
        arrive(stranger, Content.new(Body.Text("third"), now))
        waitFor(stranger.peerId) { it.message.body == "third" }
        assertEquals(listOf("third"), texts(stranger.peerId))
    }

    @Test fun `files load by themselves only from people one has written to`() = practice {
        val sender = Identity.generate()
        val now = System.currentTimeMillis()
        fun file(name: String) = Content.new(Body.MediaOffer(MediaInfo(MediaKind.FILE, ByteArray(32), ByteArray(32), 5_000, name, "text/plain", 0, 0, 0, ByteArray(0))), now)
        suspend fun stateOf(name: String) = repository.thread(sender.peerId, 100).first().first { it.attachment?.name == name }.attachment!!.state
        arrive(sender, file("one.txt"))
        waitFor(sender.peerId) { it.attachment != null }
        delay(300)
        assertEquals(MediaState.OFFERED, stateOf("one.txt"))
        assertTrue(repository.sendText(sender.peerId, "send me more"))
        for (i in 2..6) arrive(sender, file("$i.txt"))
        waitFor(sender.peerId) { it.attachment?.name == "6.txt" }
        withTimeout(10_000) { while ((2..6).count { stateOf("$it.txt") == MediaState.TRANSFERRING } != 3) delay(20) }
        delay(300)
        assertEquals("three at a time", listOf(true, true, true, false, false), (2..6).map { stateOf("$it.txt") == MediaState.TRANSFERRING })
        repository.cancelDownload(waitFor(sender.peerId) { it.attachment?.name == "2.txt" }.message.id)
        withTimeout(10_000) { while (stateOf("5.txt") != MediaState.TRANSFERRING) delay(20) }
        assertEquals(MediaState.OFFERED, stateOf("2.txt"))
    }

    @Test fun `erasing leaves nothing behind`() = practice {
        val zara = idOf("Zara")
        assertTrue(repository.sendText(zara, "secret"))
        waitFor(zara) { it.message.status == MessageStatus.READ }
        withTimeout(20_000) { repository.eraseEverything() }
        assertFalse(app.getDatabasePath(ChatDatabase.NAME).exists())
        assertTrue(app.getSharedPreferences("bchat_identity", Context.MODE_PRIVATE).all.isEmpty())
        assertTrue(PhoneKeystore.keys.isEmpty())
        assertEquals("", settings.now.name)
        assertFalse(settings.now.onboarded)
    }
}
