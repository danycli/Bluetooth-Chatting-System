package com.example.bluetoothchattingsystem.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

class AudioTest {
    private fun speech(n: Int) = ShortArray(n) { i ->
        val t = i / 8000.0
        (6000 * sin(2 * PI * 220 * t) + 3000 * sin(2 * PI * 700 * t) + 1000 * sin(2 * PI * 1900 * t)).toInt().toShort()
    }

    @Test fun `speech survives the codec`() {
        val pcm = speech(8000)
        val state = Adpcm.State()
        val heard = pcm.toList().chunked(320).flatMap { Adpcm.decode(Adpcm.encode(it.toShortArray(), it.size, state)).toList() }
        val from = 640 // The codec needs a moment to adapt to the loudness.
        val signal = (from until 8000).sumOf { pcm[it].toDouble() * pcm[it] }
        val noise = (from until 8000).sumOf { val d = (pcm[it] - heard[it]).toDouble(); d * d }
        val snr = 10 * log10(signal / noise)
        assertTrue("snr $snr dB", snr > 20)
        assertEquals(163, Adpcm.encode(pcm, 320, Adpcm.State()).size)
    }

    @Test fun `a lost frame does not spoil the next one`() {
        val pcm = speech(960)
        val state = Adpcm.State()
        val frames = pcm.toList().chunked(320).map { Adpcm.encode(it.toShortArray(), it.size, state) }
        val alone = Adpcm.decode(frames[2])
        val worst = (0 until 320).maxOf { Math.abs(alone[it] - pcm[640 + it]) }
        assertTrue("worst error $worst", worst < 2500)
    }

    @Test fun `loud noise and broken frames never crash the codec`() {
        val square = ShortArray(320) { if (it / 4 % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE }
        assertEquals(320, Adpcm.decode(Adpcm.encode(square, 320, Adpcm.State())).size)
        assertEquals(0, Adpcm.decode(ByteArray(2)).size)
        Adpcm.decode(ByteArray(163) { -1 })
    }

    private fun frame(i: Int) = byteArrayOf(i.toByte())

    @Test fun `the jitter buffer sorts, waits and fills gaps`() {
        val b = JitterBuffer(prefill = 3)
        b.put(1, frame(1)); b.put(0, frame(0))
        assertNull(b.take())
        b.put(3, frame(3))
        assertArrayEquals(frame(0), b.take())
        assertArrayEquals(frame(1), b.take())
        assertEquals(0, b.take()!!.size)
        b.put(2, frame(2)) // Too late.
        assertArrayEquals(frame(3), b.take())
        assertNull(b.take())
    }

    @Test fun `the jitter buffer stays short and starts again after a pause`() {
        val b = JitterBuffer(prefill = 2, maxHeld = 5)
        for (i in 0 until 20) b.put(i, frame(i))
        assertArrayEquals(frame(15), b.take())
        repeat(4) { b.take() }
        assertNull(b.take())
        b.put(30, frame(30))
        assertNull(b.take())
        b.put(31, frame(31))
        assertArrayEquals(frame(30), b.take())
    }
}
