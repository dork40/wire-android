package net.dork40.wire

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsksTest {
    private val a = Asks()

    @Test fun `only people we asked or answered get a chat`() {
        assertFalse(a.agreed("ann"))
        a.open("ann"); a.waiting("Ann"); a.accept("Cat")
        assertTrue(a.agreed("Ann")); assertTrue(a.agreed("cat")); assertFalse(a.agreed("dan"))
    }

    @Test fun `a connection made for a group is not a chat`() {
        a.open("ann"); a.waiting("ann")
        assertFalse("she has not answered yet", a.opened("ann"))
        a.agreed("ann")
        assertTrue(a.opened("Ann")); assertFalse("used up", a.opened("ann")); assertFalse(a.agreed("ann"))
    }

    @Test fun `a try that failed can be repeated`() {
        a.open("ann"); a.waiting("ann"); a.agreed("ann"); a.failed("ann")
        assertFalse(a.coming("ann")); assertTrue(a.wanted("ann")); assertTrue(a.agreed("ann"))
    }

    @Test fun `a question that never got through does not count`() {
        a.open("ann"); a.error("user is offline or does not exist"); assertFalse(a.agreed("ann")); assertFalse(a.wanted("ann"))
        a.accept("ann"); a.error("requester is no longer online"); assertFalse(a.agreed("ann"))
        a.open("ann"); a.directoryLost(); assertFalse(a.agreed("ann"))
        a.open("ann"); a.waiting("ann"); a.directoryLost()
        assertTrue("she has the question and can still answer", a.agreed("ann"))
    }

    @Test fun `an error about something else does not take it back`() {
        a.open("ann"); a.error("user is offline or does not exist") // a group link to somebody offline
        a.waiting("ann"); a.error("user is offline or does not exist")
        assertTrue(a.agreed("ann"))
        a.accept("cat"); a.error("user is offline or does not exist")
        assertTrue(a.agreed("cat"))
    }
}
