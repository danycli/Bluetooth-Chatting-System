package com.example.bluetoothchattingsystem.mesh

object ContentId {
    const val BYTES = 12
    fun new(): String = Crypto.randomBytes(BYTES).toHex()
}

/** What one person says to another. [id] stays the same across retries, so nothing shows up twice. */
class Content(val id: String, val sentAt: Long, val body: Body) {

    fun encode(): ByteArray {
        val out = WireWriter().raw(id.hexToBytes()).i64(sentAt)
        when (body) {
            is Body.Text -> out.u8(1).str(body.text)
            is Body.Edit -> out.u8(2).raw(body.target.hexToBytes()).str(body.text)
            is Body.Delete -> out.u8(3).raw(body.target.hexToBytes())
            is Body.Ack -> out.u8(4).raw(body.target.hexToBytes())
            is Body.Read -> out.u8(5).u16(body.targets.size).also { o -> body.targets.forEach { o.raw(it.hexToBytes()) } }
            is Body.MediaOffer -> out.u8(6).also { body.media.write(it) }
            is Body.MediaPull -> out.u8(7).raw(body.target.hexToBytes()).u16(body.ranges.size).also { o ->
                body.ranges.forEach { o.u32(it.first).u16(it.last - it.first + 1) }
            }
            is Body.MediaDone -> out.u8(8).raw(body.target.hexToBytes())
            is Body.MediaGone -> out.u8(9).raw(body.target.hexToBytes())
            is Body.LiveStart -> out.u8(10).raw(body.streamId.hexToBytes()).raw(body.key)
            is Body.LiveStop -> out.u8(11).raw(body.streamId.hexToBytes())
            is Body.RoomText -> out.u8(12).str(body.room).u8(body.avatarId).str(body.name.truncateUtf8(Profile.MAX_NAME_BYTES)).str(body.text)
            is Body.FastAsk -> out.u8(13).raw(body.target.hexToBytes()).u8(body.addresses.size).also { o -> body.addresses.forEach { o.str(it) } }
            is Body.FastOffer -> out.u8(14).raw(body.target.hexToBytes()).u16(body.port).raw(body.token)
                .str(body.network).str(body.passphrase).u8(body.addresses.size).also { o -> body.addresses.forEach { o.str(it) } }
        }
        return out.toByteArray()
    }

    companion object {
        const val MAX_TEXT_BYTES = 16 * 1024
        const val MAX_READ_TARGETS = 200

        fun new(body: Body, sentAt: Long) = Content(ContentId.new(), sentAt, body)

        fun decode(bytes: ByteArray): Content {
            val input = WireReader(bytes)
            fun id() = input.raw(ContentId.BYTES).toHex()
            val id = id()
            val sentAt = input.i64()
            val body = when (val kind = input.u8()) {
                1 -> Body.Text(input.str())
                2 -> Body.Edit(id(), input.str())
                3 -> Body.Delete(id())
                4 -> Body.Ack(id())
                5 -> Body.Read(List(input.u16()) { id() })
                6 -> Body.MediaOffer(MediaInfo.read(input))
                7 -> {
                    val target = id()
                    Body.MediaPull(target, List(input.u16()) {
                        val start = input.u32()
                        val count = input.u16()
                        if (start < 0 || count == 0 || start > Int.MAX_VALUE - count) throw WireException("bad range")
                        start until start + count
                    })
                }
                8 -> Body.MediaDone(id())
                9 -> Body.MediaGone(id())
                10 -> Body.LiveStart(id(), input.raw(32))
                11 -> Body.LiveStop(id())
                12 -> Body.RoomText(input.str(), input.u8(), input.str().cleanName(), input.str())
                13 -> Body.FastAsk(id(), List(input.u8()) { input.str() })
                14 -> Body.FastOffer(id(), input.u16(), input.raw(16), input.str(), input.str(), List(input.u8()) { input.str() })
                else -> throw WireException("unknown content kind $kind")
            }
            return Content(id, sentAt, body)
        }
    }
}

sealed interface Body {
    /** Kept and retried until the other device confirms it. */
    val reliable: Boolean get() = false

    data class Text(val text: String) : Body { override val reliable get() = true }
    data class Edit(val target: String, val text: String) : Body { override val reliable get() = true }
    data class Delete(val target: String) : Body { override val reliable get() = true }
    data class Ack(val target: String) : Body
    data class Read(val targets: List<String>) : Body { override val reliable get() = true }
    data class MediaOffer(val media: MediaInfo) : Body { override val reliable get() = true }
    data class MediaPull(val target: String, val ranges: List<IntRange>) : Body
    data class MediaDone(val target: String) : Body { override val reliable get() = true }
    data class MediaGone(val target: String) : Body
    class LiveStart(val streamId: String, val key: ByteArray) : Body
    data class LiveStop(val streamId: String) : Body
    /** [room] is empty for everyone nearby, or a geohash prefix for a wider area. */
    data class RoomText(val room: String, val avatarId: Int, val name: String, val text: String) : Body

    /** The receiver of a big file asks whether it can come over Wi-Fi instead. */
    data class FastAsk(val target: String, val addresses: List<String>) : Body

    /** Where to fetch it: on a shared network at [addresses], or on a direct Wi-Fi [network] the sender opened. */
    class FastOffer(
        val target: String, val port: Int, val token: ByteArray,
        val network: String, val passphrase: String, val addresses: List<String>
    ) : Body
}

enum class MediaKind(val code: Int) {
    IMAGE(1), VOICE(2), FILE(3);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: FILE
    }
}

/** Everything the receiver needs to fetch a file and check it arrived intact. */
class MediaInfo(
    val kind: MediaKind,
    val key: ByteArray,
    val sha256: ByteArray,
    val size: Long,
    val name: String,
    val mime: String,
    val durationMs: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val waveform: ByteArray = ByteArray(0)
) {
    val chunkCount: Int get() = ((size + CHUNK - 1) / CHUNK).toInt()

    fun write(out: WireWriter) = out
        .u8(kind.code).raw(key).raw(sha256).i64(size)
        .str(name.truncateUtf8(180)).str(mime.truncateUtf8(120))
        .u32(durationMs).u16(width).u16(height).blob(waveform)

    companion object {
        const val CHUNK = 2048
        const val MAX_SIZE = 100L * 1024 * 1024

        fun read(input: WireReader): MediaInfo {
            val info = MediaInfo(
                MediaKind.of(input.u8()), input.raw(32), input.raw(32), input.i64(),
                input.str().safeFileName(), input.str(), input.u32().coerceAtLeast(0), input.u16(), input.u16(), input.blob()
            )
            if (info.size !in 1..MAX_SIZE) throw WireException("bad media size ${info.size}")
            return info
        }
    }
}

/** A sender picks the file name, so it must never be able to pick a path. */
fun String.safeFileName(): String =
    substringAfterLast('/').substringAfterLast('\\')
        .filterNot { it.isISOControl() || it in "<>:\"|?*" || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
        .trim().trimStart('.')
        .ifEmpty { "file" }
