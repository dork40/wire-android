package net.dork40.wire.voice

import net.dork40.wire.proto.Session
import net.dork40.wire.proto.WireCrypto.unb64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** Packets recorded from the desktop code by tools/make_voice_vectors.py. */
class VoiceVectorsTest {
    private val v = JSONObject(javaClass.getResource("/voice.json")!!.readText())
    private val packets = v.getJSONArray("packets").let { a -> (0 until a.length()).map { unb64(a.getString(it)) } }
    private val session = Session("bob", ByteArray(32), ByteArray(32), unb64(v.getString("key")))

    @Test fun desktopPacketsAreReadAndWrittenTheSame() {
        packets.forEachIndexed { i, raw ->
            val p = (VoicePacket.read(raw) as VoicePacket.Received.Opus).packet
            assertEquals("numbers go up by one", i + 1, p.number)
            assertArrayEquals(raw, p.write())
        }
        val last = (VoicePacket.read(packets.last()) as VoicePacket.Received.Opus).packet
        assertEquals("muting ends the talk spurt", VoicePacket.END, last.flags)
        assertEquals(0, last.opus.size)
    }

    @Test fun brokenPacketsAndRawSoundOfOldClients() {
        assertNull(VoicePacket.read(ByteArray(0)))
        assertNull(VoicePacket.read(packets[0].copyOf(9)))
        assertNull(VoicePacket.read(ByteArray(50) { 1 }))
        val raw = ByteArray(1920).also { it[0] = 0xA5.toByte(); it[1] = 0x57; it[2] = 0x32; it[4] = 1 }
        val sound = (VoicePacket.read(raw) as VoicePacket.Received.Raw).sound
        assertEquals("little endian, also when it starts like a packet", 1, sound[2].toInt())
        assertArrayEquals(raw, VoicePacket.raw(sound))
    }

    @Test fun desktopSignalsOpenAndMeanTheSame() {
        val list = v.getJSONArray("signals")
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            assertEquals("voice", o.getJSONObject("packet").getString("type"))
            val frame = JSONObject(String(session.open(o.getJSONObject("packet"), Session.AAD_VOICE)))
            assertTrue(o.getJSONObject("frame").similar(frame))
            val signal = Signal.read(frame)!!
            assertTrue("$signal", frame.similar(signal.frame()))
        }
    }

    @Test fun aSealedDesktopSoundPacketOpens() {
        assertArrayEquals(packets[0], session.open(v.getJSONObject("audio"), Session.AAD_AUDIO))
        val ours = session.audio(packets[0])
        assertEquals("audio", ours.getString("type"))
        assertArrayEquals(packets[0], session.open(ours, Session.AAD_AUDIO))
    }

    @Test fun theDesktopVoiceComesOutOfTheSpeaker() {
        val engine = VoiceEngine({ _, _ -> })
        engine.add("bob", opus = true)
        var now = 0.0
        val out = ArrayList<Short>()
        val frame = ShortArray(FRAME)
        for (p in packets) {
            engine.received("bob", p, now)
            engine.play(frame); out += frame.toList(); now += 20.0
        }
        val said = voice(100)
        // Opus delays by 312 samples at this setting; the level is what counts here.
        assertEquals(loudness(said.toList()), loudness(out), loudness(said.toList()) * 0.15)
        assertTrue("same pitch", share(out, 220.0) + share(out, 440.0) + share(out, 660.0) > 0.8)
        engine.close()
    }
}

/** Same made-up voice as in tools/make_voice_vectors.py. */
fun voice(frames: Int, pitch: Double = 220.0) = ShortArray(frames * FRAME) { n ->
    val w = 2 * PI * pitch * n / RATE
    (if (n / 9600 % 3 == 2) 0.0 else 6000 * (sin(w) + 0.5 * sin(2 * w) + 0.3 * sin(3 * w))).toInt().toShort()
}

fun loudness(sound: List<Short>) = sqrt(sound.sumOf { it.toDouble() * it } / sound.size)

/** How much of the sound's energy has this pitch, 0 to 1, in pieces of 50 ms. */
fun share(sound: List<Short>, pitch: Double): Double {
    var part = 0.0; var all = 1e-9
    for (piece in sound.chunked(RATE / 20)) {
        var re = 0.0; var im = 0.0
        piece.forEachIndexed { n, s -> val w = 2 * PI * pitch * n / RATE; re += s * kotlin.math.cos(w); im += s * sin(w); all += s.toDouble() * s }
        part += 2 * (re * re + im * im) / piece.size
    }
    return part / all
}
