package net.dork40.wire.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class JitterTest {
    private fun packet(n: Int, time: Long = n.toLong(), flags: Int = VoicePacket.SPEECH) =
        VoicePacket(n and 0xffff, time, flags, ByteBuffer.allocate(4).putInt(n).array())

    /** Sends 20 ms packets with these delays (null is lost) and plays every 20 ms. */
    private fun run(count: Int, delay: (Int) -> Double?): Pair<List<Play>, Jitter> {
        val arrivals = ArrayDeque((0 until count).mapNotNull { n -> delay(n)?.let { n * 20.0 + it to n } }.sortedBy { it.first })
        val jitter = Jitter()
        val played = (0 until count + 30).map { tick ->
            val now = tick * 20.0 + 10
            while (arrivals.isNotEmpty() && arrivals.first().first <= now) arrivals.removeFirst().let { (at, n) -> jitter.push(packet(n), at) }
            jitter.pop()
        }
        return played to jitter
    }

    private fun numbers(played: List<Play>) = played.filterIsInstance<Play.Opus>().map { ByteBuffer.wrap(it.data).int }

    @Test fun anEvenPathPlaysEverythingWithOneFrameOfDelay() {
        val (played, jitter) = run(200) { 3.0 }
        assertEquals((0 until 200).toList(), numbers(played))
        assertTrue(played.take(200).all { it is Play.Opus })
        assertEquals(1, jitter.target)
    }

    @Test fun anUnevenPathGetsMoreDelayAndThenNoGaps() {
        val (played, jitter) = run(500) { 5.0 + it * 7919 % 61 }
        assertTrue("${jitter.target}", jitter.target in 3..6)
        assertTrue(played.subList(250, 490).count { it !is Play.Opus } <= 2)
    }

    @Test fun aLostPacketIsRepairedFromTheNextOne() {
        val (played, jitter) = run(200) { n -> if (n % 20 == 7) null else 5.0 + n * 31 % 40 }
        assertTrue("${jitter.repaired}", jitter.repaired >= 7)
        assertEquals(5.0, jitter.lossPercent(), 1.0)
        assertTrue(numbers(played).zipWithNext().all { (a, b) -> a < b })
    }

    @Test fun afterAStallTheDelayComesBackDown() {
        val (_, jitter) = run(500) { if (it in 100 until 125) (125 - it) * 20.0 else 5.0 }
        assertTrue(jitter.dropped > 0)
        assertEquals(1, jitter.target)
        assertEquals(Play.Silence, jitter.pop())
    }

    @Test fun aPauseIsSilenceAndNotLoss() {
        val jitter = Jitter()
        for (n in 0 until 10) { jitter.push(packet(n), n * 20.0); jitter.pop() }
        jitter.push(VoicePacket(10, 10, VoicePacket.END, ByteArray(0)), 200.0)
        repeat(100) { assertEquals(Play.Silence, jitter.pop()) }
        jitter.push(packet(11, 110), 2200.0)
        assertTrue(jitter.pop() is Play.Opus)
        assertEquals(0L, jitter.lost + jitter.concealed)
    }

    @Test fun duplicatesAndHostileNumbersDoNoHarm() {
        val jitter = Jitter()
        jitter.push(packet(1), 0.0); jitter.push(packet(1), 0.0)
        assertEquals(1L, jitter.received)
        for (n in 2 until 2000) {
            val t = (n * 2_654_435_761L) and 0xffffffffL
            jitter.push(VoicePacket((t and 0xffff).toInt(), t, 0xff, ByteArray(5)), 0.0); jitter.pop()
            assertTrue(jitter.depth <= 24)
        }
        var heard = 0
        for (n in 70_000 until 70_200) { jitter.push(packet(n), n * 20.0); if (jitter.pop() is Play.Opus) heard++ }
        assertTrue("$heard", heard > 150)
    }

    /** Seen on a Pixel at -112 dBm: everything stands still for 0.35 s and then comes at once, every second. */
    @Test fun mobileDataInBurstsIsPlayedWithoutHolesAfterAWhile() {
        val j = Jitter(); var holes = 0; val held = ArrayDeque<VoicePacket>()
        for (i in 0 until 1000) {
            held.addLast(VoicePacket(i and 0xffff, i.toLong(), VoicePacket.SPEECH, ByteArray(40)))
            if (i % 50 >= 18) while (held.isNotEmpty()) j.push(held.removeFirst(), i * 20.0)
            val p = j.pop()
            if (i > 300 && (p is Play.Conceal || p is Play.Silence)) holes++
        }
        assertTrue("$holes pieces missing", holes <= 5)
        // And it gets short again on a good line.
        for (i in 1000 until 2000) { j.push(VoicePacket(i and 0xffff, i.toLong(), VoicePacket.SPEECH, ByteArray(40)), i * 20.0); j.pop() }
        assertTrue("${j.depth} waiting", j.depth <= 3)
    }
}
