package net.dork40.wire.voice

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.util.Log

private const val TAG = "wire.voice"

/**
 * The phone's microphone and speaker for one call. Both are open exactly between [open] and [close]; each belongs to
 * one thread, which releases it whatever happens. [failed] is called once when the microphone does not open.
 */
class SoundCard(private val engine: VoiceEngine, private val failed: () -> Unit) {
    @Volatile private var on = false
    @Volatile private var record: AudioRecord? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var written = 0L
    private val threads = ArrayList<Thread>()
    /** Android gives us silence, because another app has the microphone or ours may not use it now. */
    val silenced get() = runCatching { record?.activeRecordingConfiguration?.isClientSilenced == true }.getOrDefault(false)

    @Synchronized fun open() {
        if (on) return
        on = true
        threads += Thread(::microphone, "wire-voice-mic").apply { start() }
        threads += Thread(::speaker, "wire-voice-speaker").apply { start() }
    }

    /** When this returns the microphone is off. */
    @Synchronized fun close() {
        if (!on) return
        on = false
        runCatching { record?.stop() } // ends a read that waits
        runCatching { track?.pause(); track?.flush() }
        threads.forEach { it.join(2000) }
        threads.clear()
        engine.endSpurt()
        Log.i(TAG, "microphone and speaker released: ${record == null && track == null}")
    }

    private fun microphone() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val sound = ShortArray(FRAME)
        var tries = 0
        while (on) {
            val effects = ArrayList<AudioEffect>()
            try {
                val r = newRecord()
                record = r
                effects += effects(r.audioSessionId)
                r.startRecording()
                check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "the microphone does not start" }
                while (on) {
                    var have = 0
                    while (on && have < FRAME) {
                        val n = r.read(sound, have, FRAME - have)
                        check(n >= 0) { "reading the microphone failed ($n)" }
                        have += n
                    }
                    if (have == FRAME) { engine.hear(sound); tries = 0 }
                    check(!engine.watch.reopen() || silenced) { "the microphone gives only zeros" }
                }
            } catch (e: Exception) {
                if (on) Log.w(TAG, "microphone: $e")
                if (on && ++tries >= 4) { failed(); return }
            } finally {
                effects.forEach { runCatching { it.release() } }
                runCatching { record?.release() }; record = null
            }
            if (on) runCatching { Thread.sleep(300) } // the device has changed or is busy: again
        }
    }

    @SuppressLint("MissingPermission") // asked before the call; without it the constructor's failure is handled above
    private fun newRecord(): AudioRecord {
        val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(least, FRAME * 2 * 4))
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); throw IllegalStateException("the microphone does not open") }
        return r
    }

    /** Most phones do this for VOICE_COMMUNICATION anyway; asking makes sure. */
    private fun effects(session: Int): List<AudioEffect> = listOfNotNull(
        if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(session) }.getOrNull() else null,
        if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(session) }.getOrNull() else null,
        if (AutomaticGainControl.isAvailable()) runCatching { AutomaticGainControl.create(session) }.getOrNull() else null,
    ).onEach { runCatching { it.enabled = true } }.also { l ->
        Log.i(TAG, "phone sound effects: " + l.joinToString { "${it.javaClass.simpleName}=${runCatching { it.enabled }.getOrDefault(false)}" }.ifEmpty { "none" })
    }

    private fun speaker() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val sound = ShortArray(FRAME)
        while (on) {
            try {
                val least = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(maxOf(least, FRAME * 2 * 6)).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build()
                track = t
                check(t.state == AudioTrack.STATE_INITIALIZED) { "the speaker does not open" }
                // Two pieces of 20 ms are enough where the phone keeps up; each gap makes it a little more.
                var want = FRAME * 2
                t.setBufferSizeInFrames(want)
                var gaps = 0
                written = 0
                t.play()
                while (on) {
                    engine.play(sound)
                    var done = 0
                    while (on && done < FRAME) {
                        val n = t.write(sound, done, FRAME - done)
                        check(n >= 0) { "writing to the speaker failed ($n)" }
                        done += n; written += n
                    }
                    val now = t.underrunCount
                    if (now > gaps) { gaps = now; want = minOf(want + FRAME / 2, t.bufferCapacityInFrames); t.setBufferSizeInFrames(want) }
                    // When Android's sound server restarts, it brings the speaker back with its longest buffer.
                    else if (t.bufferSizeInFrames > want + FRAME) { gaps = now; t.setBufferSizeInFrames(want) }
                }
            } catch (e: Exception) {
                if (on) Log.w(TAG, "speaker: $e")
            } finally {
                runCatching { track?.release() }; track = null
            }
            if (on) runCatching { Thread.sleep(300) }
        }
    }

    /** How long a sound still takes from us to the speaker. */
    private fun ahead(): Long? = runCatching {
        val t = track ?: return null; val at = AudioTimestamp()
        if (!t.getTimestamp(at)) null else (written - at.framePosition) * 1000 / RATE - (System.nanoTime() - at.nanoTime) / 1_000_000
    }.getOrNull()

    fun describe() = "${ahead()} ms to the speaker, " + "speaker buffer ${runCatching { track?.bufferSizeInFrames }.getOrNull()} frames, gaps ${runCatching { track?.underrunCount }.getOrNull()}"
}
