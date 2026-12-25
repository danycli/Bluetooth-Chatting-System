package com.example.bluetoothchattingsystem.media

/**
 * IMA ADPCM: 16-bit speech in 4 bits per sample. Each frame carries its own starting state, so a
 * lost frame is a short gap instead of noise for the rest of the call.
 */
object Adpcm {
    private val STEPS = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107,
        118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
        1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894,
        6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )
    private val SHIFTS = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)

    class State(var predicted: Int = 0, var index: Int = 0)

    fun encode(pcm: ShortArray, count: Int, state: State): ByteArray {
        val out = ByteArray(3 + (count + 1) / 2)
        out[0] = (state.predicted shr 8).toByte()
        out[1] = state.predicted.toByte()
        out[2] = state.index.toByte()
        for (i in 0 until count) {
            val step = STEPS[state.index]
            var diff = pcm[i] - state.predicted
            var code = 0
            if (diff < 0) { code = 8; diff = -diff }
            var bit = step
            for (mask in intArrayOf(4, 2, 1)) {
                if (diff >= bit) { code = code or mask; diff -= bit }
                bit = bit shr 1
            }
            advance(state, code)
            val at = 3 + i / 2
            out[at] = (out[at].toInt() or if (i % 2 == 0) code else code shl 4).toByte()
        }
        return out
    }

    fun decode(frame: ByteArray): ShortArray {
        if (frame.size < 3) return ShortArray(0)
        val state = State(
            ((frame[0].toInt() shl 8) or (frame[1].toInt() and 0xFF)).toShort().toInt(),
            frame[2].toInt().coerceIn(0, STEPS.lastIndex)
        )
        return ShortArray((frame.size - 3) * 2) { i ->
            val pair = frame[3 + i / 2].toInt() and 0xFF
            advance(state, if (i % 2 == 0) pair and 0xF else pair shr 4)
            state.predicted.toShort()
        }
    }

    private fun advance(state: State, code: Int) {
        val step = STEPS[state.index]
        var delta = step shr 3
        if (code and 4 != 0) delta += step
        if (code and 2 != 0) delta += step shr 1
        if (code and 1 != 0) delta += step shr 2
        state.predicted = (state.predicted + if (code and 8 != 0) -delta else delta).coerceIn(-32768, 32767)
        state.index = (state.index + SHIFTS[code and 7]).coerceIn(0, STEPS.lastIndex)
    }
}
