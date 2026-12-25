package com.example.bluetoothchattingsystem.mesh

import java.io.ByteArrayOutputStream

/** A byte pipe to one nearby device. Bluetooth provides these; tests use in-memory ones. */
interface Link {
    val id: String
    /** True when this device opened the connection. */
    val dialed: Boolean
    /** Largest write the link takes right now. Grows once the MTU has been negotiated. */
    val maxSegment: Int
    /** Suspends until the write was handed over. False means the link is dead. */
    suspend fun write(segment: ByteArray): Boolean
    fun close()
}

interface LinkEvents {
    fun onLinkUp(link: Link)
    fun onSegment(link: Link, segment: ByteArray)
    fun onLinkDown(link: Link)
}

/**
 * Cuts frames into pieces that fit one Bluetooth write. The one-byte header carries start and end
 * marks and a six-bit counter: a lost piece spoils its own frame and nothing after it.
 */
class SegmentWriter {
    private var seq = 0

    fun split(frame: ByteArray, maxSegment: Int): Sequence<ByteArray> = sequence {
        val room = (maxSegment - 1).coerceAtLeast(1)
        var pos = 0
        do {
            val end = minOf(pos + room, frame.size)
            var header = seq
            if (pos == 0) header = header or START
            if (end == frame.size) header = header or END
            seq = (seq + 1) and SEQ_MASK
            val out = ByteArray(end - pos + 1)
            out[0] = header.toByte()
            frame.copyInto(out, 1, pos, end)
            yield(out)
            pos = end
        } while (pos < frame.size)
    }

    internal companion object {
        const val START = 0x80
        const val END = 0x40
        const val SEQ_MASK = 0x3F
    }
}

class SegmentReader(private val maxFrame: Int = 64 * 1024) {
    private val buffer = ByteArrayOutputStream()
    private var active = false
    private var expected = 0

    /** Returns a whole frame once its last piece arrives. */
    fun accept(segment: ByteArray): ByteArray? {
        if (segment.isEmpty()) return null
        val header = segment[0].toInt() and 0xFF
        val seq = header and SegmentWriter.SEQ_MASK
        if (header and SegmentWriter.START != 0) {
            buffer.reset()
            active = true
        } else if (!active || seq != expected) {
            active = false
            return null
        }
        expected = (seq + 1) and SegmentWriter.SEQ_MASK
        if (buffer.size() + segment.size - 1 > maxFrame) {
            active = false
            buffer.reset()
            return null
        }
        buffer.write(segment, 1, segment.size - 1)
        if (header and SegmentWriter.END == 0) return null
        active = false
        return buffer.toByteArray().also { buffer.reset() }
    }
}
