package com.example.bluetoothchattingsystem.mesh

import java.io.ByteArrayOutputStream

/** Thrown when bytes from the radio do not decode. Callers drop the packet; they never crash. */
class WireException(message: String) : Exception(message)

/** Length-prefixed binary writer, so user text can never collide with a field separator. */
class WireWriter {
    private val out = ByteArrayOutputStream()

    fun u8(value: Int) = apply { out.write(value and 0xFF) }
    fun u16(value: Int) = apply { u8(value shr 8); u8(value) }
    fun u32(value: Int) = apply { u16(value ushr 16); u16(value) }
    fun i64(value: Long) = apply { u32((value ushr 32).toInt()); u32(value.toInt()) }
    fun raw(bytes: ByteArray) = apply { out.write(bytes, 0, bytes.size) }

    fun blob(bytes: ByteArray) = apply {
        require(bytes.size <= 0xFFFF) { "field too large: ${bytes.size}" }
        u16(bytes.size)
        raw(bytes)
    }

    fun str(value: String) = blob(value.toByteArray(Charsets.UTF_8))
    fun toByteArray(): ByteArray = out.toByteArray()
}

class WireReader(private val bytes: ByteArray) {
    private var pos = 0
    val remaining: Int get() = bytes.size - pos

    fun u8(): Int {
        if (remaining < 1) throw WireException("unexpected end of data")
        return bytes[pos++].toInt() and 0xFF
    }

    fun u16(): Int = (u8() shl 8) or u8()
    fun u32(): Int = (u16() shl 16) or u16()
    fun i64(): Long = (u32().toLong() shl 32) or (u32().toLong() and 0xFFFFFFFFL)

    fun raw(count: Int): ByteArray {
        if (count < 0 || count > remaining) throw WireException("bad length $count of $remaining")
        return bytes.copyOfRange(pos, pos + count).also { pos += count }
    }

    fun blob(): ByteArray = raw(u16())
    fun str(): String = String(blob(), Charsets.UTF_8)
    fun rest(): ByteArray = raw(remaining)
}

private const val HEX = "0123456789abcdef"

fun ByteArray.toHex(): String = buildString(size * 2) {
    for (b in this@toHex) {
        append(HEX[(b.toInt() shr 4) and 0xF])
        append(HEX[b.toInt() and 0xF])
    }
}

fun String.hexToBytes(): ByteArray {
    if (length % 2 != 0) throw WireException("odd hex length")
    return ByteArray(length / 2) { i ->
        val hi = Character.digit(this[i * 2], 16)
        val lo = Character.digit(this[i * 2 + 1], 16)
        if (hi < 0 || lo < 0) throw WireException("not hex")
        ((hi shl 4) or lo).toByte()
    }
}

/** Cuts a string to at most [maxBytes] of UTF-8 without splitting a character. */
fun String.truncateUtf8(maxBytes: Int): String {
    var used = 0
    var i = 0
    while (i < length) {
        val cp = codePointAt(i)
        val size = when {
            cp < 0x80 -> 1
            cp < 0x800 -> 2
            cp < 0x10000 -> 3
            else -> 4
        }
        if (used + size > maxBytes) break
        used += size
        i += Character.charCount(cp)
    }
    return substring(0, i)
}
