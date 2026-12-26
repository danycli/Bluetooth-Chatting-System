package com.example.bluetoothchattingsystem.mesh

enum class PacketType(val code: Int) {
    ANNOUNCE(1), SEALED(2), PUBLIC(3), CHUNK(4), LIVE(5);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: throw WireException("unknown packet type $code")
    }
}

/**
 * The unit that hops across the mesh. Relays read only this header: the payload of a private
 * packet is sealed to [dst], and the payload of a broadcast is signed by its author.
 */
class Packet(
    val type: PacketType,
    val id: String,
    val src: String,
    val dst: String,
    val payload: ByteArray,
    val ttl: Int = MAX_TTL,
    /** Asks the next device to hold on to the packet until it meets the recipient. */
    val carry: Boolean = false
) {
    fun relayed() = copy(ttl = ttl - 1)

    fun copy(id: String = this.id, ttl: Int = this.ttl, carry: Boolean = this.carry) =
        Packet(type, id, src, dst, payload, ttl, carry)

    fun encode(): ByteArray = WireWriter()
        .u8(VERSION).u8(type.code).u8(ttl).u8(if (carry) 1 else 0)
        .raw(id.hexToBytes()).raw(src.hexToBytes()).raw(dst.hexToBytes())
        .raw(payload)
        .toByteArray()

    companion object {
        const val VERSION = 2
        const val MAX_TTL = 6
        const val EVERYONE = "0000000000000000"
        const val MAX_PAYLOAD = 48 * 1024

        fun newId(): String = Crypto.randomBytes(8).toHex()

        fun decode(bytes: ByteArray): Packet {
            val input = WireReader(bytes)
            if (input.u8() != VERSION) throw WireException("unsupported version")
            val type = PacketType.of(input.u8())
            val ttl = input.u8().coerceAtMost(MAX_TTL)
            val flags = input.u8()
            val id = input.raw(8).toHex()
            val src = input.raw(8).toHex()
            val dst = input.raw(8).toHex()
            return Packet(type, id, src, dst, input.rest(), ttl, flags and 1 != 0)
        }
    }
}

/** What a person shows to others. */
data class Profile(val name: String, val avatarId: Int) {
    fun write(out: WireWriter) = out.u8(avatarId).str(name.truncateUtf8(MAX_NAME_BYTES))

    companion object {
        const val MAX_NAME_BYTES = 60
        fun read(input: WireReader): Profile {
            val avatar = input.u8()
            return Profile(input.str().truncateUtf8(MAX_NAME_BYTES).cleanName(), avatar)
        }
    }
}

/** Names come from strangers' devices: no control characters, no invisible direction overrides, never blank. */
fun String.cleanName(): String =
    filterNot { it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }.trim().ifEmpty { "Unnamed" }

/** Broadcast that tells the mesh who is here and which keys reach them. */
class Announcement(val keys: PeerKeys, val profile: Profile, val sentAt: Long) {
    companion object {
        private val CONTEXT = "bchat-announce-2".toByteArray()
        /** Keys, a time and a short name. Anything bigger is not one of ours. */
        const val MAX_PAYLOAD = 300

        fun create(identity: Identity, profile: Profile, sentAt: Long): Packet {
            val body = WireWriter().raw(identity.keys.encoded()).i64(sentAt).also { profile.write(it) }.toByteArray()
            return Packet(
                PacketType.ANNOUNCE, Packet.newId(), identity.peerId, Packet.EVERYONE,
                identity.sign(CONTEXT + body) + body
            )
        }

        fun open(packet: Packet): Announcement {
            val input = WireReader(packet.payload)
            val signature = input.raw(64)
            val body = input.rest()
            val fields = WireReader(body)
            val keys = PeerKeys.decode(fields.raw(64))
            if (keys.peerId != packet.src) throw WireException("announcement does not match its source")
            if (!keys.verify(signature, CONTEXT + body)) throw CryptoException("bad announcement signature")
            val sentAt = fields.i64()
            return Announcement(keys, Profile.read(fields), sentAt)
        }
    }
}

/** Signed, readable by everyone in the mesh. */
object PublicPost {
    private val CONTEXT = "bchat-public-2".toByteArray()
    const val MAX_TEXT_BYTES = 2_000
    const val MAX_PAYLOAD = 2_400

    fun create(identity: Identity, content: Content): Packet {
        val body = identity.keys.encoded() + content.encode()
        return Packet(
            PacketType.PUBLIC, Packet.newId(), identity.peerId, Packet.EVERYONE,
            identity.sign(CONTEXT + body) + body
        )
    }

    fun open(packet: Packet): Pair<PeerKeys, Content> {
        val input = WireReader(packet.payload)
        val signature = input.raw(64)
        val body = input.rest()
        val fields = WireReader(body)
        val keys = PeerKeys.decode(fields.raw(64))
        if (keys.peerId != packet.src) throw WireException("post does not match its source")
        if (!keys.verify(signature, CONTEXT + body)) throw CryptoException("bad post signature")
        return keys to Content.decode(fields.rest())
    }
}

/** A numbered piece of an encrypted stream: a file chunk or a slice of live audio. */
class StreamPiece(val streamId: String, val index: Int, val cipher: ByteArray) {
    fun encode(): ByteArray = WireWriter().raw(streamId.hexToBytes()).u32(index).raw(cipher).toByteArray()

    fun open(key: ByteArray): ByteArray = Crypto.open(key, index.toLong() and 0xFFFFFFFFL, streamId.hexToBytes(), cipher)

    companion object {
        fun seal(streamId: String, key: ByteArray, index: Int, plain: ByteArray) =
            StreamPiece(streamId, index, Crypto.seal(key, index.toLong() and 0xFFFFFFFFL, streamId.hexToBytes(), plain))

        fun decode(bytes: ByteArray): StreamPiece {
            val input = WireReader(bytes)
            return StreamPiece(input.raw(ContentId.BYTES).toHex(), input.u32(), input.rest())
        }
    }
}
