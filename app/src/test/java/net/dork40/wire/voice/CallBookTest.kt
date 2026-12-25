package net.dork40.wire.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallBookTest {
    /** One phone: what it told whom, who is connected, whose sound is on. */
    private class Phone(val me: String, val linked: MutableSet<String> = mutableSetOf()) : CallBook.Out {
        var now = 0L
        val said = ArrayList<Pair<String, Signal>>()
        val asked = ArrayList<String>()
        val sound = LinkedHashMap<String, Boolean>()
        val lines = ArrayList<String>()
        val book = CallBook({ me }, { now }, this)
        override fun signal(peer: String, signal: Signal) { said += peer to signal }
        override fun connect(peer: String) { asked += peer }
        override fun linked(peer: String) = peer in linked
        override fun join(peer: String, opus: Boolean) { sound[peer] = opus }
        override fun leave(peer: String) { sound.remove(peer) }
        override fun line(peer: String, text: String) { lines += "$peer: $text" }
        fun wait(seconds: Int) = repeat(seconds) { now += 1000; book.tick() }
        fun phase(peer: String) = book.legs[peer]?.phase
    }

    private fun talking(vararg with: String) = Phone("dora", with.toMutableSet()).also { p ->
        p.book.call(with.toList()); with.forEach { p.book.signal(it, Signal.Accept()) }; p.said.clear(); p.asked.clear() }

    @Test fun aCallThatIsAcceptedAndHungUp() {
        val p = Phone("dora", mutableSetOf("anna"))
        p.book.call(listOf("anna"))
        assertEquals(listOf("anna" to Signal.Offer()), p.said)
        assertEquals(Phase.CALLING, p.phase("anna"))
        assertTrue("no microphone while it rings", p.sound.isEmpty())
        p.wait(5); p.book.signal("anna", Signal.Accept())
        assertEquals(Phase.TALKING, p.phase("anna")); assertEquals(mapOf("anna" to true), p.sound)
        p.wait(72); p.book.hangUp()
        assertEquals("anna" to Signal.End, p.said.last())
        assertTrue(p.sound.isEmpty()); assertFalse(p.book.active)
        assertEquals(listOf("anna: Voice call, 1:12"), p.lines)
    }

    @Test fun anIncomingCallRingsUntilAnswered() {
        val p = Phone("dora", mutableSetOf("anna"))
        p.book.signal("anna", Signal.Offer())
        assertEquals(setOf("anna"), p.book.offers.keys); assertTrue(p.sound.isEmpty() && p.said.isEmpty())
        p.book.accept("anna")
        assertEquals(listOf("anna" to Signal.Accept()), p.said); assertEquals(setOf("anna"), p.sound.keys)
        assertTrue(p.book.offers.isEmpty())
        p.book.signal("anna", Signal.End)
        assertTrue(p.sound.isEmpty()); assertFalse(p.book.active); assertEquals("Call ended", p.book.ended)
    }

    @Test fun declinedOnEitherSide() {
        val p = Phone("dora", mutableSetOf("anna"))
        p.book.signal("anna", Signal.Offer()); p.book.decline("anna")
        assertEquals(listOf("anna" to Signal.End), p.said); assertTrue(p.book.offers.isEmpty())
        p.book.call(listOf("anna")); p.book.signal("anna", Signal.End)
        assertFalse(p.book.active); assertEquals("anna declined", p.book.ended)
        assertEquals("anna: anna declined the call", p.lines.last())
    }

    @Test fun nobodyAnswersFor90Seconds() {
        val p = Phone("dora", mutableSetOf("anna"))
        p.book.call(listOf("anna")); p.wait(89)
        assertEquals(Phase.CALLING, p.phase("anna"))
        p.wait(2)
        assertFalse(p.book.active); assertEquals("anna did not answer", p.book.ended); assertEquals("anna" to Signal.End, p.said.last())
        p.said.clear(); p.book.signal("anna", Signal.Accept())
        assertEquals("a late answer must not open the microphone", listOf("anna" to Signal.End), p.said); assertTrue(p.sound.isEmpty())
    }

    @Test fun aRingingCallStopsByItselfAndIsMissed() {
        val p = Phone("dora", mutableSetOf("anna"))
        p.book.signal("anna", Signal.Offer()); p.wait(86)
        assertTrue(p.book.offers.isEmpty()); assertEquals(listOf("anna: Missed voice call"), p.lines)
        p.book.signal("anna", Signal.Offer()); p.book.signal("anna", Signal.End)
        assertEquals(2, p.lines.size); assertTrue(p.book.offers.isEmpty())
    }

    @Test fun nobodyCanSwitchTheMicrophoneOnUnasked() {
        val p = Phone("dora", mutableSetOf("anna", "eve"))
        p.book.signal("eve", Signal.Accept())
        p.book.signal("eve", Signal.Offer(mesh = true))
        p.book.signal("eve", Signal.Roster(listOf("eve", "anna")))
        assertTrue(p.sound.isEmpty())
        val q = talking("anna")
        q.linked += "eve"
        q.book.signal("eve", Signal.Offer(mesh = true))
        assertEquals("nobody in the call has named her", setOf("anna"), q.sound.keys); assertEquals(setOf("eve"), q.book.offers.keys)
    }

    @Test fun bothPressCallAtTheSameTime() {
        val p = Phone("dora", mutableSetOf("anna"))
        p.book.call(listOf("anna")); p.book.signal("anna", Signal.Offer())
        assertEquals("anna" to Signal.Accept(), p.said.last()); assertEquals(Phase.TALKING, p.phase("anna"))
        p.book.signal("anna", Signal.Accept())
        assertEquals("their answer to our offer changes nothing", setOf("anna"), p.sound.keys)
        assertFalse(p.said.any { it.second == Signal.End })
    }

    @Test fun callingSomeoneWhoIsNotConnectedYet() {
        val p = Phone("dora")
        p.book.call(listOf("anna"))
        assertEquals(listOf("anna"), p.asked); assertTrue(p.said.isEmpty()); assertEquals(Phase.CONNECTING, p.phase("anna"))
        p.linked += "anna"; p.book.linkUp("anna")
        assertEquals(listOf("anna" to Signal.Offer()), p.said); assertEquals(Phase.CALLING, p.phase("anna"))
        val q = Phone("dora"); q.book.call(listOf("anna")); q.book.unreachable("anna", "anna is offline")
        assertFalse(q.book.active); assertEquals("anna is offline", q.book.ended)
    }

    @Test fun aGroupCallBecomesAMesh() {
        val p = Phone("dora", mutableSetOf("anna", "bob"))
        p.book.call(listOf("anna", "bob"))
        p.book.signal("anna", Signal.Accept()); p.said.clear()
        p.book.signal("bob", Signal.Accept())
        val roster = Signal.Roster(listOf("anna", "bob", "dora"))
        assertEquals("the one who has just come has to know first, or anna's call would surprise them", listOf("bob" to roster), p.said)
        p.wait(1)
        assertEquals(listOf("anna" to roster, "bob" to roster), p.said.drop(1)); p.book.tick(); assertEquals(3, p.said.size)
        p.book.signal("anna", Signal.End)
        assertTrue(p.book.active); assertEquals(setOf("bob"), p.sound.keys)
        p.book.signal("bob", Signal.End)
        assertFalse(p.book.active)
    }

    @Test fun whoIsAddedBySomeoneElseJoinsWithoutAsking() {
        // "dora" is lower than "zoe" and therefore calls her; "anna" is lower than "dora" and calls.
        val p = talking("bob"); p.linked += listOf("zoe", "anna")
        p.book.signal("bob", Signal.Roster(listOf("anna", "bob", "dora", "zoe")))
        assertEquals(listOf("zoe" to Signal.Offer(mesh = true)), p.said.filter { it.second is Signal.Offer })
        p.book.signal("anna", Signal.Offer(mesh = true))
        assertTrue("anna" in p.sound); assertTrue(p.said.contains("anna" to Signal.Accept()))
        p.book.signal("zoe", Signal.Accept())
        assertEquals(setOf("bob", "zoe", "anna"), p.sound.keys)
    }

    @Test fun peopleWeNeverReachedDoNotKeepTheCallAlive() {
        val p = talking("bob"); p.book.signal("bob", Signal.Roster(listOf("anna", "bob", "dora")))
        p.book.signal("bob", Signal.End)
        assertFalse(p.book.active); assertEquals("Call ended", p.book.ended)
    }

    @Test fun meshWithSomeoneNotConnectedYetAndWithAnOfferThatCameBeforeTheRoster() {
        val p = talking("bob")
        p.book.signal("bob", Signal.Roster(listOf("anna", "bob", "dora")))
        assertEquals(listOf("anna"), p.asked)
        p.linked += "anna"; p.book.linkUp("anna")
        assertTrue("the lower name calls first", p.said.none { it.second is Signal.Offer })
        p.wait(4)
        assertEquals("nobody called, so we do", listOf("anna" to Signal.Offer(mesh = true)), p.said.filter { it.second is Signal.Offer })
        val q = talking("bob"); q.linked += "anna"
        q.book.signal("anna", Signal.Offer(mesh = true)); q.book.signal("bob", Signal.Roster(listOf("anna", "bob", "dora")))
        assertTrue("anna" in q.sound); assertTrue(q.book.offers.isEmpty())
    }

    @Test fun aLostConnectionReleasesTheMicrophoneAndComesBack() {
        val p = talking("anna"); p.linked.clear(); p.asked.clear()
        p.book.linkDown("anna")
        assertEquals(Phase.RECONNECTING, p.phase("anna")); assertTrue(p.sound.isEmpty()); assertEquals(listOf("anna"), p.asked)
        p.wait(10); p.linked += "anna"; p.book.linkUp("anna")
        assertEquals(listOf("anna" to Signal.Offer()), p.said)
        p.book.signal("anna", Signal.Accept())
        assertEquals(Phase.TALKING, p.phase("anna")); assertEquals(setOf("anna"), p.sound.keys)
    }

    @Test fun bothSidesReconnectingNeedNoAnswer() {
        val p = talking("anna"); p.book.linkDown("anna"); p.said.clear()
        p.book.linkUp("anna"); p.book.signal("anna", Signal.Offer())
        assertEquals(Phase.TALKING, p.phase("anna")); assertTrue(p.said.contains("anna" to Signal.Accept()))
    }

    @Test fun aConnectionThatStaysAwayEndsTheCall() {
        val p = talking("anna"); p.linked.clear(); p.book.linkDown("anna"); p.wait(61)
        assertFalse(p.book.active); assertEquals("Connection to anna lost", p.book.ended)
        p.said.clear(); p.book.signal("anna", Signal.Offer())
        assertEquals("too late to join by itself", setOf("anna"), p.book.offers.keys); assertTrue(p.sound.isEmpty())
    }

    @Test fun aSecondCallerIsAddedOnlyWhenWanted() {
        val p = talking("anna"); p.linked += "bob"
        p.book.signal("bob", Signal.Offer())
        assertEquals(setOf("anna"), p.sound.keys)
        p.book.decline("bob"); assertEquals("bob" to Signal.End, p.said.last()); assertEquals(setOf("anna"), p.sound.keys)
        p.book.signal("bob", Signal.Offer()); p.book.accept("bob")
        assertEquals(setOf("anna", "bob"), p.sound.keys); assertTrue(p.said.any { it.second is Signal.Roster })
    }

    @Test fun duringAPhoneCallTheOthersAreToldNo() {
        val p = Phone("dora", mutableSetOf("anna")); p.book.busy = true
        p.book.signal("anna", Signal.Offer())
        assertEquals(listOf("anna" to Signal.End), p.said); assertTrue(p.book.offers.isEmpty())
        assertEquals(listOf("anna: Missed voice call (you were on the phone)"), p.lines)
    }

    @Test fun pingsAreAnsweredOnlyInACall() {
        val p = talking("anna")
        p.book.signal("anna", Signal.Ping(4.5)); assertEquals(listOf("anna" to Signal.Pong(4.5)), p.said)
        p.said.clear(); p.book.signal("eve", Signal.Ping(1.0)); assertTrue(p.said.isEmpty())
    }

    @Test fun aMicrophoneThatDoesNotOpenEndsTheCall() {
        val p = talking("anna"); p.book.hangUp("The microphone could not be opened")
        assertEquals("anna" to Signal.End, p.said.last()); assertEquals("The microphone could not be opened", p.book.ended); assertNull(p.phase("anna"))
    }

    @Test fun callTimeReadsLikeAClock() {
        assertEquals("0:07", callTime(7)); assertEquals("12:05", callTime(725)); assertEquals("1:00:09", callTime(3609))
    }
}
