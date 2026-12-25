package net.dork40.wire.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class CallViewTest {
    private fun view(vararg people: CallView.Person, startedAt: Long? = null, muted: Boolean = false, held: Boolean = false) =
        CallView(people.toList(), startedAt = startedAt, muted = muted, held = held)
    private fun one(phase: Phase, interrupted: Boolean = false) = CallView.Person("bob", phase, interrupted, false)

    @Test fun oneLineSaysWhereTheCallStands() {
        assertEquals("Connecting…", view(one(Phase.CONNECTING)).state(0))
        assertEquals("Ringing…", view(one(Phase.CALLING)).state(0))
        assertEquals("1:05", view(one(Phase.TALKING), startedAt = 1000).state(66_000))
        assertEquals("1:05 · muted", view(one(Phase.TALKING), startedAt = 1000, muted = true).state(66_000))
        assertEquals("Reconnecting…", view(one(Phase.TALKING, interrupted = true), startedAt = 1000).state(66_000))
        assertEquals("Reconnecting…", view(one(Phase.RECONNECTING), startedAt = 1000).state(66_000))
        assertEquals("Connected again, ringing anna…", view(CallView.Person("anna", Phase.RECONNECTING, false, false, askedAgain = true), startedAt = 1000).state(66_000))
        assertEquals("On hold: phone call", view(one(Phase.TALKING), startedAt = 1000, held = true).state(66_000))
        assertEquals("Call ended", CallView(ended = "Call ended").state(0))
    }

    @Test fun theOneWhoIsLeftMayStillBeRinging() {
        assertEquals("the first one has hung up, the second has not answered yet", "Ringing…", view(one(Phase.CALLING), startedAt = 1000).state(66_000))
        assertEquals("1:05", view(one(Phase.TALKING), one(Phase.RECONNECTING), startedAt = 1000).state(66_000))
    }
}
