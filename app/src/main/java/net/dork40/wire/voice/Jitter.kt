package net.dork40.wire.voice

import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** What to play for the next 20 ms. */
sealed interface Play {
    class Opus(val data: ByteArray) : Play
    /** The frame is missing, but this packet, the one after it, has a coarse copy. */
    class Repair(val following: ByteArray) : Play
    data object Conceal : Play
    data object Silence : Play
}

/**
 * Holds packets back just long enough that they can be played evenly, and says what to do about missing ones.
 * The rules of the desktop clients (JitterBuffer in wire_voice.py, jitter.rs).
 */
class Jitter {
    private val packets = TreeMap<Long, ByteArray>()
    private var next: Long? = null
    private var waited = 0
    private var missing = 0
    private var tooDeep = 0
    private var background = false
    private var ended = false
    private var highest: Int? = null
    /** Arrival to arrival minus time of sending. The clocks differ, so only differences count. */
    private val delays = ArrayDeque<Pair<Double, Double>>()
    private var lastDelay: Double? = null

    var jitterMs = 0.0; private set
    var target = 1; private set
    var received = 0L; private set
    var lost = 0L; private set
    var late = 0L; private set
    var repaired = 0L; private set
    var concealed = 0L; private set
    var dropped = 0L; private set
    val depth get() = packets.size
    private var hole = 0
    private var longest = 0
    /** The longest hole in the middle of speech since the last question, in milliseconds. For the log. */
    fun longestHole(): Int { val l = maxOf(longest, hole); longest = 0; return l * 20 }

    /** [now] in milliseconds. */
    fun push(p: VoicePacket, now: Double) {
        val ahead = highest?.let { (p.number - it).toShort().toInt() } ?: 1
        when {
            ahead == 0 -> return
            ahead > 1 -> lost += ahead - 1
            ahead < 0 -> lost = max(0, lost - 1) // it was taken for lost
        }
        if (ahead > 0) highest = p.number
        received++
        measure(p.time, now)
        ended = p.flags and VoicePacket.END != 0
        if (p.opus.isEmpty()) return
        next?.let { n ->
            if (background && p.time != n) {
                // The first one after a pause. Our clock has gone on meanwhile; begin anew here.
                next = null
                packets.headMap(p.time).clear()
            } else if (p.time < n) { late++; return }
        }
        packets[p.time] = p.opus
        while (packets.size > ROOM) { packets.pollFirstEntry(); dropped++ }
    }

    private fun measure(time: Long, now: Double) {
        val delay = now - time * FRAME_MS
        lastDelay?.let { jitterMs += (abs(delay - it) - jitterMs) / 16 } // RFC 3550
        lastDelay = delay
        // Only the last seconds: the clocks of two sound cards drift apart.
        delays.addLast(now to delay)
        while (delays.size > MOST_DELAYS || now - delays.first().first > MEMORY_MS) delays.removeFirst()
        if (delays.size < 5) return
        val sorted = DoubleArray(delays.size) { delays[it].second }.also { it.sort() }
        val spread = sorted[(sorted.size - 1) * 97 / 100] - sorted[0]
        // A late packet is worse than 20 ms more delay, so an uneven path gets one frame to spare.
        target = min(LONGEST, 1 + (if (spread > 15) 1 else 0) + ceil(max(0.0, spread - 4) / FRAME_MS).toInt())
    }

    /** Call it every 20 ms. */
    fun pop(): Play = next().also {
        if (received == 0L || ended || background || it is Play.Opus || it is Play.Repair) { longest = maxOf(longest, hole); hole = 0 } else hole++
    }

    private fun next(): Play {
        var at = next ?: begin() ?: return Play.Silence
        // Too much waits: after a stall, or because their clock is faster. One frame less per tick is hardly heard.
        tooDeep = if (packets.size > target) tooDeep + 1 else 0
        if (packets.size > target + 4 || tooDeep >= 25) {
            tooDeep = 0; dropped++
            at = max(at, packets.pollFirstEntry()!!.key + 1)
        }
        // Their clock has jumped. Nobody waits minutes for the frames in between.
        packets.firstEntry()?.let { if (it.key > at + ROOM) at = it.key }
        next = at + 1
        packets.remove(at)?.let {
            missing = 0
            background = it.size <= NOISE_ONLY
            return Play.Opus(it)
        }
        missing++
        if (packets.isEmpty()) {
            if (ended || missing > GIVE_UP) { next = null; return Play.Silence }
            // Nothing newer is here, so it is late and not lost. Wait for it: from now on there is one frame more.
            if (!background) { next = at; concealed++ }
            return Play.Conceal
        }
        packets[at + 1]?.let { repaired++; return Play.Repair(it) }
        concealed++
        return Play.Conceal
    }

    /** Starts when enough is there, or when the first one has waited as long: a single word is played as well. */
    private fun begin(): Long? {
        if (packets.isEmpty()) { waited = 0; return null }
        val first = packets.firstKey()
        waited++
        if (packets.lastKey() - first + waited < target) return null
        waited = 0; missing = 0; next = first
        return first
    }

    fun lossPercent(): Double = if (received + lost == 0L) 0.0 else 100.0 * lost / (received + lost)

    private companion object {
        /**
         * The desktops stop at 10. Mobile data with little signal holds sound back for 0.3 to 0.5 s again and again; with 10 each of
         * those was a hole. It only gets this long while the line is like that.
         */
        const val LONGEST = 20
        const val ROOM = 40
        /** After this many missing pieces: silence, and begin anew. */
        const val GIVE_UP = 10
        const val MEMORY_MS = 4000.0
        const val MOST_DELAYS = 1000
        /** Opus sends this little when it only describes the background noise, and then mostly nothing. */
        const val NOISE_ONLY = 2
    }
}
