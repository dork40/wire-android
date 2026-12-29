package net.dork40.wire.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class VoiceEngineTest {
    private fun frames(sound: ShortArray) = (0 until sound.size / FRAME).map { sound.copyOfRange(it * FRAME, (it + 1) * FRAME) }

    /** One side speaks, the other listens, with this share of packets lost. Returns what was heard and the listener. */
    private fun talk(loss: Double, count: Int = 500): Pair<List<Short>, VoiceEngine> {
        val random = Random(7); var now = 0.0
        val listener = VoiceEngine({ _, _ -> }); listener.add("anna", true)
        val speaker = VoiceEngine({ _, data -> if (random.nextDouble() >= loss) listener.received("anna", data, now) })
        speaker.add("bob", true)
        speaker.measured("bob", loss * 100, 5.0)
        val out = ArrayList<Short>(); val frame = ShortArray(FRAME)
        for (f in frames(voice(count))) { speaker.hear(f); listener.play(frame); out += frame.toList(); now += 20 }
        return out to listener
    }

    @Test fun aVoiceSurvivesLoss() {
        val clean = talk(0.0).first
        for (loss in listOf(0.0, 0.02, 0.05)) {
            val (heard, listener) = talk(loss)
            val s = listener.stats().single()
            assertEquals(loss * 100, s.loss, 2.5)
            assertEquals("level at $loss", loudness(clean), loudness(heard), loudness(clean) * 0.1)
            val pitch = listOf(220.0, 440.0, 660.0).sumOf { share(heard, it) }
            assertTrue("pitch at $loss: $pitch", pitch > 0.75)
            // Whole syllables (two of three 200 ms parts) must not have silent 20 ms pieces in them.
            val quiet = heard.chunked(FRAME).withIndex().count { (i, f) -> i > 50 && i % 30 in 3..17 && loudness(f) < 300 }
            assertTrue("$quiet silent pieces at $loss", quiet <= 1)
        }
    }

    @Test fun muteAndDeafenSendNothingAtAll() {
        val sent = ArrayList<ByteArray>()
        val e = VoiceEngine({ _, data -> sent += data }); e.add("bob", true)
        frames(voice(20)).forEach(e::hear)
        assertTrue(sent.size >= 19)
        for (switch in listOf<(Boolean) -> Unit>({ e.muted = it }, { e.deafened = it })) {
            sent.clear(); switch(true)
            frames(voice(50)).forEach(e::hear)
            assertEquals("only the end of the talk spurt", 1, sent.size)
            assertEquals(VoicePacket.END, (VoicePacket.read(sent[0]) as VoicePacket.Received.Opus).packet.flags)
            switch(false)
            frames(voice(5)).forEach(e::hear)
            assertTrue(sent.size > 3)
        }
    }

    @Test fun deafenPlaysNothing() {
        val e = VoiceEngine({ _, _ -> }); e.add("anna", true)
        val s = VoiceEngine({ _, d -> e.received("anna", d, 0.0) }); s.add("bob", true)
        e.deafened = true
        val out = ShortArray(FRAME)
        frames(voice(20)).forEach { s.hear(it); e.play(out); assertTrue(out.all { v -> v.toInt() == 0 }) }
    }

    @Test fun everyoneInTheCallGetsTheSameNumbersAndOldClientsRawSound() {
        val sent = HashMap<String, ArrayList<ByteArray>>()
        val e = VoiceEngine({ to, data -> sent.getOrPut(to) { ArrayList() } += data })
        e.add("bob", true); e.add("carl", true); e.add("old", false)
        frames(voice(10)).forEach(e::hear)
        assertEquals(sent["bob"]!!.map { it.toList() }, sent["carl"]!!.map { it.toList() })
        assertTrue(sent["old"]!!.isNotEmpty() && sent["old"]!!.all { it.size == 1920 })
        e.remove("bob"); sent.clear()
        frames(voice(3)).forEach(e::hear)
        assertTrue("bob" !in sent)
    }

    @Test fun twoVoicesAtOnceAreMixedWithoutOverflow() {
        val e = VoiceEngine({ _, _ -> }); e.add("a", true); e.add("b", true)
        val a = VoiceEngine({ _, d -> e.received("a", d, 0.0) }).also { it.add("x", true) }
        val b = VoiceEngine({ _, d -> e.received("b", d, 0.0) }).also { it.add("x", true) }
        val out = ShortArray(FRAME); val all = ArrayList<Short>()
        frames(voice(60, 220.0)).zip(frames(voice(60, 330.0))).forEach { (x, y) -> a.hear(x); b.hear(y); e.play(out); all += out.toList() }
        assertTrue(share(all, 220.0) > 0.2 && share(all, 330.0) > 0.2)
        val loud = ShortArray(FRAME) { if (it % 100 < 50) 32000 else -32000 }
        val mixed = Mixer.mix(listOf(loud to 1f, loud to 2f), ShortArray(FRAME))
        assertTrue(mixed[10] > 30000 && mixed[60] < -30000)
    }

    @Test fun aBadLineGetsFewerBitsAndMoreRepair() {
        assertEquals(64000, VoiceEngine.bitrate(0.0, 0.0, 0.0))
        assertEquals(48000, VoiceEngine.bitrate(0.5, 0.0, 0.0))
        assertEquals(40000, VoiceEngine.bitrate(2.0, 0.0, 0.0))
        assertEquals(32000, VoiceEngine.bitrate(9.0, 0.0, 0.0))
        assertEquals(32000, VoiceEngine.bitrate(0.0, 0.0, 500.0))
    }

    @Test fun aMicrophoneWithoutAnySoundIsNoticed() {
        val m = MicWatch()
        repeat(149) { m.hear(ShortArray(FRAME)) }; assertTrue(!m.dead)
        m.hear(ShortArray(FRAME)); assertTrue("3 s of nothing but zeros", m.dead)
        m.hear(ShortArray(FRAME) { 1 }); assertTrue("a quiet room still has some noise", !m.dead)
    }

    @Test fun aMicrophoneThatStopsIsOpenedAgainOnce() {
        val m = MicWatch()
        repeat(200) { m.hear(ShortArray(FRAME)) }
        assertTrue("it never gave sound: switched off by the user, opening it again would only bring up Android's question", !m.reopen())
        m.hear(ShortArray(FRAME) { 1 }); assertTrue(!m.reopen())
        repeat(150) { m.hear(ShortArray(FRAME)) }; assertTrue(m.reopen())
        repeat(500) { m.hear(ShortArray(FRAME)); assertTrue("once is enough", !m.reopen()) }
        assertTrue(m.dead)
    }

    @Test fun aPhoneThatSilencesQuietRoomsIsNoDeadMicrophone() {
        val m = MicWatch(); val quiet = ShortArray(FRAME); val voice = ShortArray(FRAME) { 1 }
        m.hear(voice); repeat(40) { m.hear(quiet) }; m.hear(voice) // its noise suppression gives zeros between words
        repeat(500) { m.hear(quiet) }
        assertTrue(!m.dead); assertTrue(!m.reopen())
    }

    @Test fun silenceIsNotSent() {
        var sent = 0
        val e = VoiceEngine({ _, _ -> sent++ }); e.add("bob", true)
        repeat(200) { e.hear(ShortArray(FRAME)) }
        assertEquals(0, sent)
    }

    /** What a Pixel's microphone gives while both talk on the loudspeaker: loud words, then quieter ones, and hardly a real pause. */
    @Test fun `a quieter word after loud ones is still speech`() {
        val d = SpeechDetector()
        repeat(100) { d.speech(-70.0) }
        repeat(20) { repeat(25) { d.speech(-28.0) }; repeat(10) { d.speech(-60.0) } }
        repeat(30) { d.speech(-60.0) }
        assertTrue((1..20).all { d.speech(-51.0) })
    }

    @Test fun `steady noise and a quiet room are not speech for long`() {
        val d = SpeechDetector()
        assertTrue((1..500).none { d.speech(-68.0) })
        repeat(200) { d.speech(-45.0) } // a fan starts
        assertTrue((1..500).none { d.speech(-45.0 + it % 3) })
    }
}
