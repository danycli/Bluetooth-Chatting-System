package com.example.bluetoothchattingsystem.mesh

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.rfc7748.X25519
import org.bouncycastle.math.ec.rfc8032.Ed25519
import java.security.MessageDigest
import java.security.SecureRandom

class CryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal object Crypto {
    val random = SecureRandom()

    fun randomBytes(count: Int) = ByteArray(count).also { random.nextBytes(it) }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    fun dh(priv: ByteArray, pub: ByteArray): ByteArray {
        val out = ByteArray(32)
        // Returns false when the peer sent a low-order point, which would make the secret predictable.
        if (!X25519.calculateAgreement(priv, 0, pub, 0, out, 0)) throw CryptoException("weak public key")
        return out
    }

    fun seal(key: ByteArray, nonce: Long, ad: ByteArray, plain: ByteArray): ByteArray = aead(true, key, nonce, ad, plain)
    fun open(key: ByteArray, nonce: Long, ad: ByteArray, cipher: ByteArray): ByteArray = aead(false, key, nonce, ad, cipher)

    private fun aead(encrypt: Boolean, key: ByteArray, nonce: Long, ad: ByteArray, input: ByteArray): ByteArray {
        try {
            val iv = ByteArray(12)
            for (i in 0 until 8) iv[4 + i] = (nonce ushr (8 * i)).toByte()
            val engine = ChaCha20Poly1305()
            engine.init(encrypt, AEADParameters(KeyParameter(key), 128, iv, ad))
            val out = ByteArray(engine.getOutputSize(input.size))
            val n = engine.processBytes(input, 0, input.size, out, 0)
            engine.doFinal(out, n)
            return out
        } catch (e: Exception) {
            throw CryptoException("AEAD failed", e)
        }
    }

    fun hkdf2(salt: ByteArray, ikm: ByteArray): Pair<ByteArray, ByteArray> {
        val gen = HKDFBytesGenerator(SHA256Digest())
        gen.init(HKDFParameters(ikm, salt, null))
        val out = ByteArray(64)
        gen.generateBytes(out, 0, 64)
        return out.copyOfRange(0, 32) to out.copyOfRange(32, 64)
    }
}

class X25519KeyPair(val priv: ByteArray, val pub: ByteArray) {
    companion object {
        fun fromPrivate(priv: ByteArray): X25519KeyPair {
            val pub = ByteArray(32)
            X25519.generatePublicKey(priv, 0, pub, 0)
            return X25519KeyPair(priv, pub)
        }

        fun generate(): X25519KeyPair {
            val priv = ByteArray(32)
            X25519.generatePrivateKey(Crypto.random, priv)
            return fromPrivate(priv)
        }
    }
}

/** What others need to know to reach and authenticate a person. The id is a hash of both keys. */
class PeerKeys(val agreement: ByteArray, val signing: ByteArray) {
    init {
        if (agreement.size != 32 || signing.size != 32) throw WireException("bad key size")
    }

    private val digest: ByteArray by lazy { Crypto.sha256(agreement, signing) }

    /** 16 hex characters. Stable for the life of the install, unlike a Bluetooth address. */
    val peerId: String by lazy { digest.copyOf(8).toHex() }

    /** Longer digest in groups, for two people to compare aloud. */
    val safetyNumber: String by lazy { digest.copyOf(16).toHex().chunked(4).joinToString(" ") }

    fun encoded(): ByteArray = agreement + signing

    fun verify(signature: ByteArray, message: ByteArray): Boolean = try {
        signature.size == 64 && Ed25519.verify(signature, 0, signing, 0, message, 0, message.size)
    } catch (e: Exception) {
        false
    }

    override fun equals(other: Any?) = other is PeerKeys && other.encoded().contentEquals(encoded())
    override fun hashCode() = encoded().contentHashCode()

    companion object {
        fun decode(bytes: ByteArray): PeerKeys {
            if (bytes.size != 64) throw WireException("bad key length")
            return PeerKeys(bytes.copyOfRange(0, 32), bytes.copyOfRange(32, 64))
        }
    }
}

/** This device's long-term identity. */
class Identity(val agreement: X25519KeyPair, private val signingSeed: ByteArray) {
    val keys: PeerKeys
    val peerId: String get() = keys.peerId

    init {
        val signingPub = ByteArray(32)
        Ed25519.generatePublicKey(signingSeed, 0, signingPub, 0)
        keys = PeerKeys(agreement.pub, signingPub)
    }

    fun sign(message: ByteArray): ByteArray {
        val signature = ByteArray(64)
        Ed25519.sign(signingSeed, 0, message, 0, message.size, signature, 0)
        return signature
    }

    /** 64 secret bytes. Must only ever be written encrypted. */
    fun exportSecret(): ByteArray = agreement.priv + signingSeed

    companion object {
        fun generate() = Identity(X25519KeyPair.generate(), Crypto.randomBytes(32))
        fun fromSecret(secret: ByteArray): Identity {
            require(secret.size == 64) { "bad identity secret" }
            return Identity(X25519KeyPair.fromPrivate(secret.copyOfRange(0, 32)), secret.copyOfRange(32, 64))
        }
    }
}

/**
 * Noise Protocol handshake (revision 34) with 25519, ChaChaPoly and SHA256.
 *
 * XX sets up each Bluetooth link: mutual authentication plus fresh keys for every connection.
 * X is a one-shot seal to a known public key: it lets a message be carried by strangers who
 * cannot read it, and still proves who wrote it.
 */
class NoiseHandshake private constructor(
    private val pattern: List<List<Token>>,
    protocolName: String,
    private val initiator: Boolean,
    private val s: X25519KeyPair,
    private var rs: ByteArray?,
    prologue: ByteArray
) {
    private enum class Token { E, S, EE, ES, SE, SS }

    private var h: ByteArray
    private var ck: ByteArray
    private var k: ByteArray? = null
    private var n = 0L
    private var e: X25519KeyPair? = null
    private var re: ByteArray? = null
    private var step = 0

    val remoteStatic: ByteArray? get() = rs
    val isComplete: Boolean get() = step == pattern.size
    val isMyTurn: Boolean get() = !isComplete && (step % 2 == 0) == initiator

    init {
        val name = protocolName.toByteArray(Charsets.US_ASCII)
        h = if (name.size <= 32) name.copyOf(32) else Crypto.sha256(name)
        ck = h
        mixHash(prologue)
    }

    private fun mixHash(data: ByteArray) { h = Crypto.sha256(h, data) }

    private fun mixKey(ikm: ByteArray) {
        val (newCk, newK) = Crypto.hkdf2(ck, ikm)
        ck = newCk
        k = newK
        n = 0
    }

    private fun encryptAndHash(plain: ByteArray): ByteArray {
        val key = k
        val out = if (key == null) plain else Crypto.seal(key, n++, h, plain)
        mixHash(out)
        return out
    }

    private fun decryptAndHash(data: ByteArray): ByteArray {
        val key = k
        val out = if (key == null) data else Crypto.open(key, n++, h, data)
        mixHash(data)
        return out
    }

    private fun mixDh(token: Token) {
        val (mine, theirs) = when (token) {
            Token.EE -> e!!.priv to re!!
            Token.SS -> s.priv to rs!!
            Token.ES -> if (initiator) e!!.priv to rs!! else s.priv to re!!
            Token.SE -> if (initiator) s.priv to re!! else e!!.priv to rs!!
            else -> error("not a DH token")
        }
        mixKey(Crypto.dh(mine, theirs))
    }

    fun write(payload: ByteArray = ByteArray(0)): ByteArray {
        check(isMyTurn) { "not our turn" }
        val out = WireWriter()
        for (token in pattern[step]) when (token) {
            Token.E -> {
                e = X25519KeyPair.generate().also { out.raw(it.pub); mixHash(it.pub) }
            }
            Token.S -> out.raw(encryptAndHash(s.pub))
            else -> mixDh(token)
        }
        out.raw(encryptAndHash(payload))
        step++
        return out.toByteArray()
    }

    fun read(message: ByteArray): ByteArray {
        check(!isComplete && !isMyTurn) { "unexpected message" }
        val input = WireReader(message)
        for (token in pattern[step]) when (token) {
            Token.E -> re = input.raw(32).also { mixHash(it) }
            Token.S -> rs = decryptAndHash(input.raw(if (k == null) 32 else 48))
            else -> mixDh(token)
        }
        val payload = decryptAndHash(input.rest())
        step++
        return payload
    }

    /** Transport keys as (send, receive). */
    fun split(): Pair<ByteArray, ByteArray> {
        check(isComplete) { "handshake not finished" }
        val (a, b) = Crypto.hkdf2(ck, ByteArray(0))
        return if (initiator) a to b else b to a
    }

    companion object {
        private val XX = listOf(
            listOf(Token.E),
            listOf(Token.E, Token.EE, Token.S, Token.ES),
            listOf(Token.S, Token.SE)
        )
        private val X = listOf(listOf(Token.E, Token.ES, Token.S, Token.SS))
        private val LINK_PROLOGUE = "bchat-link-2".toByteArray()
        private val SEAL_PROLOGUE = "bchat-seal-2".toByteArray()

        fun link(initiator: Boolean, self: X25519KeyPair) =
            NoiseHandshake(XX, "Noise_XX_25519_ChaChaPoly_SHA256", initiator, self, null, LINK_PROLOGUE)

        private fun oneWay(initiator: Boolean, self: X25519KeyPair, recipient: ByteArray): NoiseHandshake {
            val state = NoiseHandshake(
                X, "Noise_X_25519_ChaChaPoly_SHA256", initiator, self,
                if (initiator) recipient else null, SEAL_PROLOGUE
            )
            state.mixHash(recipient) // pre-message: the recipient's static key is known up front
            return state
        }

        fun sealTo(recipient: PeerKeys, sender: Identity, plain: ByteArray): ByteArray =
            oneWay(true, sender.agreement, recipient.agreement).write(sender.keys.signing + plain)

        /** Returns the proven sender and the plaintext, or throws. */
        fun openSealed(self: Identity, message: ByteArray): Pair<PeerKeys, ByteArray> {
            val state = oneWay(false, self.agreement, self.agreement.pub)
            val body = state.read(message)
            if (body.size < 32) throw CryptoException("sealed body too short")
            return PeerKeys(state.remoteStatic!!, body.copyOfRange(0, 32)) to body.copyOfRange(32, body.size)
        }
    }
}

/** One direction of an established link. The counter travels in clear, so a lost frame costs one frame, not the link. */
class LinkCipher(private val key: ByteArray) {
    private var next = 1L
    private var lastSeen = 0L

    fun encrypt(plain: ByteArray): ByteArray {
        val counter = next++
        check(counter <= 0xFFFFFFFFL) { "link key exhausted" }
        return WireWriter().u32(counter.toInt()).raw(Crypto.seal(key, counter, EMPTY, plain)).toByteArray()
    }

    fun decrypt(frame: ByteArray): ByteArray {
        val input = WireReader(frame)
        val counter = input.u32().toLong() and 0xFFFFFFFFL
        if (counter <= lastSeen) throw CryptoException("replayed frame")
        val plain = Crypto.open(key, counter, EMPTY, input.rest())
        lastSeen = counter
        return plain
    }

    private companion object { val EMPTY = ByteArray(0) }
}
