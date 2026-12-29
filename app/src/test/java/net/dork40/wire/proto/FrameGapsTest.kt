package net.dork40.wire.proto

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameGapsTest {
    @Test fun countsAndFindsTheLongestGap() {
        val gaps = FrameGaps()
        assertEquals(0.0 to 0L, gaps.take(500))
        for (t in 1000L..1900L step 100) gaps.frame(t)
        gaps.frame(2700)
        val (fps, longest) = gaps.take(3000)
        assertEquals(5.5, fps, 0.01); assertEquals(800L, longest)
    }

    @Test fun aPictureThatIsStillMissingCounts() {
        val gaps = FrameGaps()
        gaps.frame(0); gaps.take(1000)
        assertEquals(0.0 to 6000L, gaps.take(6000))
        gaps.frame(7000)
        assertEquals("the whole standstill, not just the part since the last look", 7000L, gaps.take(7100).second)
    }
}
