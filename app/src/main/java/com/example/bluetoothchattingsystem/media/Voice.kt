package com.example.bluetoothchattingsystem.media

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.TreeMap

/** Records voice notes, keeping the loudness curve to draw as a waveform. */
class VoiceRecorder(private val context: Context, private val scope: CoroutineScope) {
    data class State(val elapsedMs: Long = 0, val levels: List<Int> = emptyList())
    class Take(val file: File, val durationMs: Int, val waveform: ByteArray)

    private val _state = MutableStateFlow<State?>(null)
    /** Null while not recording. */
    val state: StateFlow<State?> = _state.asStateFlow()

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    private var meter: Job? = null

    fun start(): Boolean {
        if (recorder != null) return false
        val target = File(context.cacheDir, "take-${System.currentTimeMillis()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16_000)
            r.setAudioChannels(1)
            r.setAudioEncodingBitRate(24_000) // About 3 KB per second: clear speech that Bluetooth moves faster than real time.
            r.setOutputFile(target.path)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            Log.w("VoiceRecorder", "Could not start recording", e)
            r.release()
            target.delete()
            return false
        }
        recorder = r
        file = target
        startedAt = SystemClock.elapsedRealtime()
        _state.value = State()
        meter = scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(80)
                val level = runCatching { r.maxAmplitude }.getOrDefault(0)
                // Loudness is heard on a logarithmic scale.
                val height = if (level <= 0) 0 else (20 * kotlin.math.log10(level / 32768.0) + 50).coerceIn(0.0, 50.0).times(2).toInt()
                _state.value = _state.value?.let { State(SystemClock.elapsedRealtime() - startedAt, it.levels + height) }
            }
        }
        return true
    }

    /** Null when the take was too short or failed. */
    fun stop(): Take? {
        val r = recorder ?: return null
        val levels = _state.value?.levels.orEmpty()
        val length = SystemClock.elapsedRealtime() - startedAt
        val ok = runCatching { r.stop() }.isSuccess
        end()
        val target = file ?: return null
        if (!ok || length < 600) {
            target.delete()
            return null
        }
        return Take(target, length.toInt(), squeeze(levels, BARS))
    }

    fun cancel() {
        val r = recorder ?: return
        runCatching { r.stop() }
        end()
        file?.delete()
    }

    private fun end() {
        meter?.cancel()
        runCatching { recorder?.release() }
        recorder = null
        _state.value = null
    }

    companion object {
        const val BARS = 40

        fun squeeze(levels: List<Int>, bars: Int): ByteArray = ByteArray(bars) { i ->
            if (levels.isEmpty()) 0 else {
                val from = i * levels.size / bars
                val to = maxOf(from + 1, (i + 1) * levels.size / bars)
                levels.subList(from, minOf(to, levels.size)).max().toByte()
            }
        }
    }
}

/** Plays one voice note at a time. */
class VoicePlayer(context: Context, private val scope: CoroutineScope) {
    data class State(val id: String, val playing: Boolean, val positionMs: Int, val durationMs: Int)

    private val focus = AudioFocus(context)
    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()
    private var player: MediaPlayer? = null
    private var ticker: Job? = null

    /** Play, pause or resume. False when the file cannot be played. */
    fun toggle(id: String, path: String): Boolean {
        val current = _state.value
        val p = player
        if (p != null && current?.id == id) {
            if (p.isPlaying) p.pause() else p.start()
            _state.value = current.copy(playing = p.isPlaying)
            if (p.isPlaying) follow(id)
            return true
        }
        stop()
        val fresh = MediaPlayer()
        return try {
            fresh.setAudioAttributes(AudioFocus.SPEECH)
            fresh.setDataSource(path)
            fresh.prepare()
            fresh.setOnCompletionListener { stop() }
            focus.request { stop() }
            fresh.start()
            player = fresh
            _state.value = State(id, true, 0, fresh.duration)
            follow(id)
            true
        } catch (e: Exception) {
            Log.w("VoicePlayer", "Could not play", e)
            fresh.release()
            false
        }
    }

    private fun follow(id: String) {
        ticker?.cancel()
        ticker = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val p = player ?: break
                if (!p.isPlaying) break
                _state.value = State(id, true, p.currentPosition, p.duration)
                delay(60)
            }
        }
    }

    fun seek(id: String, fraction: Float) {
        val p = player ?: return
        val s = _state.value?.takeIf { it.id == id } ?: return
        p.seekTo((s.durationMs * fraction.coerceIn(0f, 1f)).toInt())
        _state.value = s.copy(positionMs = p.currentPosition)
    }

    fun stop() {
        ticker?.cancel()
        runCatching { player?.release() }
        player = null
        _state.value = null
        focus.release()
    }
}

class AudioFocus(context: Context) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var held: AudioFocusRequest? = null

    fun request(onLost: () -> Unit) {
        release()
        if (Build.VERSION.SDK_INT < 26) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(SPEECH)
            .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onLost() }
            .build()
        audio.requestAudioFocus(request)
        held = request
    }

    fun release() {
        if (Build.VERSION.SDK_INT >= 26) held?.let { audio.abandonAudioFocusRequest(it) }
        held = null
    }

    companion object {
        val SPEECH: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}

/** Puts frames back in order and decides when to wait, play or skip. */
class JitterBuffer(private val prefill: Int = 4, private val maxHeld: Int = 40) {
    private val frames = TreeMap<Int, ByteArray>()
    private var next = -1
    private var primed = false

    @Synchronized
    fun put(index: Int, frame: ByteArray) {
        if (next >= 0 && index < next) return // Too late, its moment has passed.
        frames[index] = frame
        while (frames.size > maxHeld) next = frames.pollFirstEntry()!!.key + 1
    }

    /** The next frame, an empty array for a gap, or null when there is nothing to play yet. */
    @Synchronized
    fun take(): ByteArray? {
        if (!primed) {
            if (frames.size < prefill) return null
            primed = true
            next = frames.firstKey()
        }
        val first = frames.firstEntry()
        if (first == null) {
            primed = false
            return null
        }
        if (first.key == next) {
            frames.remove(next)
            next++
            return first.value
        }
        next++
        return ByteArray(0)
    }
}

/** Push-to-talk: microphone to frames, and frames to speaker. */
class LiveVoice(private val context: Context, private val scope: CoroutineScope) {
    private val focus = AudioFocus(context)
    private var recording: Job? = null
    private var playing: Job? = null

    /** [onFrame] receives 40 ms of encoded speech at a time, numbered from zero. */
    @SuppressLint("MissingPermission")
    fun talk(onFrame: suspend (Int, ByteArray) -> Unit): Boolean {
        if (recording?.isActive == true) return false
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val mic = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 8)
            )
        } catch (e: Exception) {
            return false
        }
        if (mic.state != AudioRecord.STATE_INITIALIZED) {
            mic.release()
            return false
        }
        recording = scope.launch(Dispatchers.IO) {
            try {
                mic.startRecording()
                val state = Adpcm.State()
                val pcm = ShortArray(FRAME)
                var index = 0
                while (isActive) {
                    var got = 0
                    while (got < FRAME) {
                        val n = mic.read(pcm, got, FRAME - got)
                        if (n <= 0) return@launch
                        got += n
                    }
                    onFrame(index++, Adpcm.encode(pcm, FRAME, state))
                }
            } finally {
                runCatching { mic.stop() }
                mic.release()
            }
        }
        return true
    }

    suspend fun hush() {
        recording?.cancelAndJoin()
        recording = null
    }

    fun play(buffer: JitterBuffer) {
        playing?.cancel()
        focus.request { }
        playing = scope.launch(Dispatchers.IO) {
            val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack(
                AudioFocus.SPEECH,
                AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
                maxOf(min, FRAME * 4), AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            try {
                track.play()
                val silence = ShortArray(FRAME)
                while (isActive) {
                    val frame = buffer.take()
                    if (frame == null) {
                        delay(15)
                        continue
                    }
                    val pcm = if (frame.isEmpty()) silence else Adpcm.decode(frame)
                    track.write(pcm, 0, pcm.size)
                }
            } finally {
                runCatching { track.stop() }
                track.release()
                focus.release()
            }
        }
    }

    fun stopPlaying() {
        playing?.cancel()
        playing = null
    }

    private companion object {
        const val RATE = 16_000
        const val FRAME = 640
    }
}
