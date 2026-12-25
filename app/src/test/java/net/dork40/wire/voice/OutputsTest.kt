package net.dork40.wire.voice

import android.media.AudioManager
import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputsTest {
    @Test fun aHeadsetWinsUntilTheUserPicksSomethingElse() {
        val phone = setOf(Output.EARPIECE, Output.SPEAKER)
        assertEquals(Output.EARPIECE, Outputs.choose(phone, null))
        assertEquals(Output.SPEAKER, Outputs.choose(phone, Output.SPEAKER))
        assertEquals(Output.BLUETOOTH, Outputs.choose(phone + Output.BLUETOOTH, null))
        assertEquals("the headset is gone", Output.EARPIECE, Outputs.choose(phone, Output.BLUETOOTH))
        assertEquals("a tablet has no earpiece", Output.SPEAKER, Outputs.choose(setOf(Output.SPEAKER), null))
        assertNull(Outputs.choose(emptySet(), null))
    }

    @Test fun aPhoneCallHoldsOursButARingingPhoneDoesNot() {
        assertTrue(Outputs.hold(AudioManager.MODE_IN_CALL, false))
        assertFalse(Outputs.hold(AudioManager.MODE_RINGTONE, true))
        assertFalse(Outputs.hold(AudioManager.MODE_IN_COMMUNICATION, false))
        assertTrue(Outputs.hold(AudioManager.MODE_IN_COMMUNICATION, true))
    }

    @Test fun theStateIsOnePlainLine() {
        fun view(phase: Phase, started: Long?) = CallView(listOf(CallView.Person("anna", phase, false, false)), startedAt = started)
        assertEquals("Connecting…", view(Phase.CONNECTING, null).state(0))
        assertEquals("Ringing…", view(Phase.CALLING, null).state(0))
        assertEquals("1:05", view(Phase.TALKING, 1000).state(66_000))
        assertEquals("1:05 · muted", view(Phase.TALKING, 1000).copy(muted = true).state(66_000))
        assertEquals("Reconnecting…", view(Phase.RECONNECTING, 1000).state(66_000))
        assertEquals("On hold: phone call", view(Phase.TALKING, 1000).copy(held = true).state(66_000))
        assertEquals("anna declined", CallView(ended = "anna declined").state(0))
    }

    @Test fun `the speaker button goes back to what is worn`() {
        val phone = setOf(Output.EARPIECE, Output.SPEAKER)
        assertEquals(Output.SPEAKER, Outputs.speaker(phone, true))
        assertEquals(Output.EARPIECE, Outputs.speaker(phone, false))
        assertEquals(Output.BLUETOOTH, Outputs.speaker(phone + Output.BLUETOOTH, false))
        assertEquals(null, Outputs.speaker(setOf(Output.SPEAKER), false))
    }

    @Test fun `it rings on the loudspeaker whatever else is there`() {
        val types = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, 24 /* the quieter "safe" profile of the loudspeaker */, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, Outputs.loudspeaker(types) { it })
        assertEquals(null, Outputs.loudspeaker(types - AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) { it })
    }
}
