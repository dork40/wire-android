package net.dork40.wire.proto

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareLinesTest {
    @Test fun offerLineBecomesEndedOnLoad() {
        assertEquals("bob's screen share ended.", ShareLines.staleOnLoad(ShareLines.offered("bob", 1920, 1080)))
        assertEquals("bob's screen share ended.", ShareLines.staleOnLoad(ShareLines.offered("bob", null, null)))
    }
    @Test fun otherLinesUntouched() {
        assertEquals("You and bob are now friends.", ShareLines.staleOnLoad("You and bob are now friends."))
    }
}
