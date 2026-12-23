package net.dork40.wire.proto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCallsTest {
    @Test fun aCallIsTurnedDownAndNothingElseIsAnswered() {
        assertEquals("end", VoiceCalls.answer(JSONObject("{\"kind\":\"offer\",\"codecs\":[\"opus\"]}"))!!.getString("kind"))
        for (kind in listOf("end", "accept", "ping", "roster")) assertNull(VoiceCalls.answer(JSONObject().put("kind", kind)))
    }

    @Test fun theAnswerOpensAsAVoiceFrame() {
        val s = Session("ann", ByteArray(32), ByteArray(32), ByteArray(32) { 7 }, emptySet())
        val packet = s.voice(JSONObject().put("kind", "end"))
        assertEquals("voice", packet.getString("type"))
        assertEquals("end", JSONObject(String(s.open(packet, Session.AAD_VOICE))).getString("kind"))
    }
}
