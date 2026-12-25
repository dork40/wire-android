package net.dork40.wire.voice

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Tells speech from background noise by how far it stands out. The desktop's rule (Vad in wire_voice.py) lets its idea of the
 * background rise while somebody speaks; on a phone, where the echo filter turns the near voice down while both talk, that
 * cut one loud piece in seven. So here the background is what the quiet tenth of the last three seconds was.
 */
class SpeechDetector {
    private val last = DoubleArray(150)
    private var count = 0
    private var hold = 0

    fun speech(sound: ShortArray): Boolean = speech(levelDb(sound))

    fun speech(level: Double): Boolean {
        last[count++ % last.size] = level
        val have = minOf(count, last.size)
        val noise = if (have > 25) maxOf(-75.0, last.copyOf(have).apply { sort() }[have / 10]) else -60.0
        if (level > noise + 6 && level > -60) hold = HOLD + 1 else if (hold > 0) hold--
        return hold > 0
    }

    companion object {
        /** Half a second, so that ends of words and short pauses are not cut off. */
        private const val HOLD = 25
        /** 0 dB is a full-scale square wave. */
        fun levelDb(sound: ShortArray): Double {
            var sum = 0.0
            for (s in sound) sum += s.toDouble() * s
            return 20 * log10(max(1.0, sqrt(sum / sound.size)) / 32768)
        }
    }
}

/**
 * Notices a microphone that has been switched off or hangs: it gives nothing but zeros for 3 s, and no quiet room does that.
 * Some phones' noise suppression does, but there the sound also comes back by itself.
 */
class MicWatch {
    @Volatile private var zeros = 0
    @Volatile private var gates = false
    private var worked = false
    private var again = false
    val dead get() = !gates && zeros >= 150
    fun hear(sound: ShortArray) {
        if (sound.all { it.toInt() == 0 }) { zeros++; return }
        if (worked && !again && zeros >= 25) gates = true
        zeros = 0; worked = true; again = false
    }
    /** It gave sound before and has stopped: worth one attempt to open it again. */
    fun reopen(): Boolean = (dead && worked).also { if (it) { worked = false; again = true } }
}

object Mixer {
    /** Adds the voices up; what would be too loud is bent instead of cut. */
    fun mix(sounds: List<Pair<ShortArray, Float>>, out: ShortArray): ShortArray {
        for (i in out.indices) {
            var v = 0f
            for ((sound, volume) in sounds) v += sound[i] * volume
            val over = abs(v) - KNEE
            if (over > 0) v = (if (v < 0) -1 else 1) * (KNEE + ROOM * tanh(over / ROOM))
            out[i] = v.toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }
    private const val KNEE = 24000f
    private const val ROOM = 8767f
}

/**
 * One microphone and one speaker, shared by everyone in the call. Knows neither the network nor Android.
 * [send] gets the partner and the plaintext of an `audio` frame. [hear] and [play] each belong to one thread.
 */
class VoiceEngine(private val send: (String, ByteArray) -> Unit) {
    private class Voice(val opus: Boolean) {
        val jitter = Jitter()
        val decoder = Opus.decoder().also { check(it != 0L) { "no Opus decoder" } }
        val sound = ShortArray(FRAME)
        var legacyCount = 0
        var raw = false
        var roundTrip: Double? = null
        var theirLoss = 0.0
        var theirJitter = 0.0
        var heardAt = 0L
        var level = -90.0
    }

    class Stats(val name: String, val received: Long, val loss: Double, val jitterMs: Double, val bufferMs: Double, val repaired: Long,
                val concealed: Long, val dropped: Long, val late: Long, val roundTripMs: Double?, val levelDb: Double, val speaking: Boolean)

    /** One short line per partner, for the log of every second. */
    fun second(): List<String> = synchronized(voices) { voices.values.map { v ->
        "round trip ${v.roundTrip?.toInt()} ms, hole ${v.jitter.longestHole()} ms, buffer ${v.jitter.target * 20} ms, waiting ${v.jitter.depth}, received ${v.jitter.received}, lost ${v.jitter.lost}, late ${v.jitter.late}, dropped ${v.jitter.dropped}, sent $sentPackets" } }

    private val voices = LinkedHashMap<String, Voice>() // guarded by itself, decoders too
    private val micLock = Any()
    private var encoder = Opus.encoder(5).also { check(it != 0L) { "no Opus encoder" } }
    private val detector = SpeechDetector()
    private var quality = 0 to 0
    private var number = 0
    private var time = 0L
    private var sending = false
    private var quiet = 0
    @Volatile var muted = false
    /** Nobody is heard, and nobody hears you. */
    @Volatile var deafened = false
    @Volatile var speaking = false; private set
    @Volatile var sentPackets = 0L; private set
    @Volatile var microphoneDb = -90.0; private set
    /** 20 ms pieces: from the microphone, of those without any sound at all, and with sound but not taken for speech. For the log. */
    @Volatile var heard = 0L; private set
    @Volatile var empty = 0L; private set
    @Volatile var noSpeech = 0L; private set

    val watch = MicWatch()

    fun add(name: String, opus: Boolean) = synchronized(voices) { voices.put(name, Voice(opus))?.let { Opus.freeDecoder(it.decoder) }; Unit }
    fun remove(name: String) = synchronized(voices) { voices.remove(name)?.let { Opus.freeDecoder(it.decoder) }; Unit }

    fun close() {
        synchronized(voices) { voices.values.forEach { Opus.freeDecoder(it.decoder) }; voices.clear() }
        synchronized(micLock) { if (encoder != 0L) Opus.freeEncoder(encoder); encoder = 0 }
    }

    fun received(name: String, data: ByteArray, now: Double = System.nanoTime() / 1e6) {
        val got = VoicePacket.read(data) ?: return
        synchronized(voices) {
            val v = voices[name] ?: return
            val p = when (got) {
                is VoicePacket.Received.Opus -> got.packet.also { v.raw = false }
                is VoicePacket.Received.Raw -> { v.raw = true; val n = v.legacyCount++; VoicePacket(n and 0xffff, n.toLong(), VoicePacket.SPEECH, data) }
            }
            if (p.flags and VoicePacket.SPEECH != 0) v.heardAt = System.nanoTime()
            v.jitter.push(p, now)
        }
    }

    fun roundTrip(name: String, ms: Double) = synchronized(voices) { voices[name]?.roundTrip = max(0.0, ms) }
    /** They say how our voice arrives. */
    fun measured(name: String, loss: Double, jitter: Double) =
        synchronized(voices) { voices[name]?.let { it.theirLoss = loss.coerceIn(0.0, 100.0); it.theirJitter = jitter.coerceIn(0.0, 1000.0) }; Unit }

    fun stats(): List<Stats> = synchronized(voices) { voices.map { (name, v) ->
        val j = v.jitter
        Stats(name, j.received, j.lossPercent(), j.jitterMs, j.target * FRAME_MS, j.repaired, j.concealed, j.dropped, j.late, v.roundTrip, v.level,
            v.level > -50 && System.nanoTime() - v.heardAt < 300_000_000L)
    } }

    /** The next 20 ms for the speaker. */
    fun play(out: ShortArray) {
        synchronized(voices) {
            for (v in voices.values) decode(v)
            if (deafened) out.fill(0) else Mixer.mix(voices.values.map { it.sound to 1f }, out)
        }
    }

    private fun decode(v: Voice) {
        val play = v.jitter.pop()
        val done = when {
            play is Play.Silence -> false
            v.raw -> if (play is Play.Opus && play.data.size == FRAME * 2) {
                (VoicePacket.read(play.data) as VoicePacket.Received.Raw).sound.copyInto(v.sound); true
            } else { for (i in v.sound.indices) v.sound[i] = (v.sound[i] / 2).toShort(); true } // the last sound once more, ever more quietly
            play is Play.Opus -> Opus.decode(v.decoder, play.data, false, v.sound) == FRAME
            play is Play.Repair -> Opus.decode(v.decoder, play.following, true, v.sound) == FRAME
            else -> Opus.decode(v.decoder, null, false, v.sound) == FRAME
        }
        if (!done) v.sound.fill(0)
        v.level = SpeechDetector.levelDb(v.sound)
    }

    /** The next 20 ms from the microphone. */
    fun hear(sound: ShortArray) = synchronized(micLock) {
        if (encoder == 0L) return
        time++
        microphoneDb = SpeechDetector.levelDb(sound)
        watch.hear(sound)
        val speech = detector.speech(sound)
        heard++; if (microphoneDb <= -89) empty++ else if (!speech) noSpeech++
        val on = speech && !muted && !deafened
        speaking = on
        if (!on) { endSpurt(); return }
        sending = true
        adapt()
        val opus = Opus.encode(encoder, sound) ?: return
        quiet = if (opus.size <= 2) quiet + 1 else 0
        // Opus describes silence with one packet per 400 ms; the ones in between say nothing.
        if (quiet % 20 <= 1) packet(VoicePacket.SPEECH, opus)
        val old = partners(false)
        if (old.isNotEmpty()) VoicePacket.raw(sound).let { raw -> old.forEach { send(it, raw) } }
    }

    /** The microphone goes off or nobody speaks any more: tell them that nothing is missing. */
    fun endSpurt() = synchronized(micLock) { if (sending) { sending = false; speaking = false; packet(VoicePacket.END, ByteArray(0)) } }

    private fun packet(flags: Int, opus: ByteArray) {
        number = (number + 1) and 0xffff
        val data = VoicePacket(number, time and 0xffffffffL, flags, opus).write()
        partners(true).forEach { send(it, data) }
        sentPackets++
    }

    private fun partners(opus: Boolean) = synchronized(voices) { voices.filterValues { it.opus == opus }.keys.toList() }

    /** For the worst path of all: everyone gets the same packets. */
    private fun adapt() {
        val wanted = synchronized(voices) {
            val loss = voices.values.maxOfOrNull { it.theirLoss } ?: 0.0
            bitrate(loss, voices.values.maxOfOrNull { it.theirJitter } ?: 0.0, voices.values.maxOfOrNull { it.roundTrip ?: 0.0 } ?: 0.0) to
                (ceil(loss).toInt() + 2).coerceIn(5, 30) // below 5 Opus adds no copies for repairs
        }
        if (wanted != quality) { quality = wanted; Opus.tune(encoder, wanted.first, wanted.second) }
    }

    companion object {
        /** The less evenly the path carries, the less is sent. The same steps as on the desktop. */
        fun bitrate(loss: Double, jitter: Double, roundTrip: Double) = when {
            loss >= 8 || roundTrip > 400 -> 32_000
            loss >= 2 || jitter > 30 -> 40_000
            loss >= 0.5 || jitter > 10 -> 48_000
            else -> 64_000
        }
    }
}
