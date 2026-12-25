package com.example.bluetoothchattingsystem.mesh

import org.junit.Assert.*
import org.junit.Test

class CryptoTest {
    @Test
    fun `X25519 agrees with OpenSSL`() {
        // Expected values computed separately with OpenSSL through Python's cryptography package.
        val alice = X25519KeyPair.fromPrivate("77076d0a7318a57d3c16c17251b26645df4c2f92ebc0992ac177fba51db92c2a".hexToBytes())
        assertEquals("f8a9535a2d2ff605e8e144d54f4ef5c62313a2055dbb21fddd3fd9c299eb015d", alice.pub.toHex())
        val bobPub = "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f".hexToBytes()
        assertEquals("ec555394277877e3ef665c2af39d396d8572f112cc8ce2af0972cb6a3989406d", Crypto.dh(alice.priv, bobPub).toHex())
    }

    @Test
    fun `link handshake authenticates both sides and carries data both ways`() {
        val a = Identity.generate()
        val b = Identity.generate()
        val ini = NoiseHandshake.link(true, a.agreement)
        val res = NoiseHandshake.link(false, b.agreement)
        res.read(ini.write())
        assertEquals("hello from b", String(ini.read(res.write("hello from b".toByteArray()))))
        assertEquals("hello from a", String(res.read(ini.write("hello from a".toByteArray()))))
        assertTrue(ini.isComplete && res.isComplete)
        assertArrayEquals(b.agreement.pub, ini.remoteStatic)
        assertArrayEquals(a.agreement.pub, res.remoteStatic)

        val (aTx, aRx) = ini.split()
        val (bTx, bRx) = res.split()
        val out = LinkCipher(aTx)
        val into = LinkCipher(bRx)
        repeat(3) { assertEquals("m$it", String(into.decrypt(out.encrypt("m$it".toByteArray())))) }
        assertEquals("back", String(LinkCipher(aRx).decrypt(LinkCipher(bTx).encrypt("back".toByteArray()))))
    }

    @Test
    fun `link cipher rejects tampering and replay but survives loss`() {
        val key = Crypto.randomBytes(32)
        val out = LinkCipher(key)
        val into = LinkCipher(key)
        val one = out.encrypt("one".toByteArray())
        out.encrypt("lost on air".toByteArray())
        val three = out.encrypt("three".toByteArray())
        assertEquals("one", String(into.decrypt(one)))
        val bad = three.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertThrows(CryptoException::class.java) { into.decrypt(bad) }
        assertEquals("three", String(into.decrypt(three)))
        assertThrows(CryptoException::class.java) { into.decrypt(three) }
    }

    @Test
    fun `sealed message opens only for its recipient and proves its sender`() {
        val alice = Identity.generate()
        val bob = Identity.generate()
        val eve = Identity.generate()
        val sealed = NoiseHandshake.sealTo(bob.keys, alice, "secret".toByteArray())
        val (from, plain) = NoiseHandshake.openSealed(bob, sealed)
        assertEquals(alice.keys, from)
        assertEquals("secret", String(plain))
        assertThrows(CryptoException::class.java) { NoiseHandshake.openSealed(eve, sealed) }
        for (i in listOf(0, 40, 90, sealed.size - 1)) {
            val bad = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertThrows(CryptoException::class.java) { NoiseHandshake.openSealed(bob, bad) }
        }
    }

    @Test
    fun `identity survives export and announcements cannot be forged`() {
        val me = Identity.generate()
        assertEquals(me.peerId, Identity.fromSecret(me.exportSecret()).peerId)
        assertEquals(16, me.peerId.length)

        val packet = Announcement.create(me, Profile("Sara", 3), 5L)
        val opened = Announcement.open(Packet.decode(packet.encode()))
        assertEquals("Sara", opened.profile.name)
        val altered = packet.payload.copyOf().also { it[it.size - 1] = 'x'.code.toByte() }
        assertThrows(CryptoException::class.java) {
            Announcement.open(Packet(packet.type, packet.id, packet.src, packet.dst, altered))
        }
        val eve = Identity.generate()
        assertThrows(WireException::class.java) {
            Announcement.open(Packet(packet.type, packet.id, eve.peerId, packet.dst, packet.payload))
        }
    }
}
