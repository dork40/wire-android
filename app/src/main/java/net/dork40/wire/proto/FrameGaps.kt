package net.dork40.wire.proto

/** Pictures of a share as they come out of the decoder: how many, and the longest time without a new one. Times in ms. */
class FrameGaps {
    private var last = -1L
    private var count = 0
    private var longest = 0L
    private var since = -1L

    @Synchronized fun frame(now: Long) {
        if (last >= 0) longest = maxOf(longest, now - last)
        if (since < 0) since = now
        last = now; count++
    }

    /** Pictures per second and the longest gap since the last call. A picture that is still missing counts as a gap already. */
    @Synchronized fun take(now: Long): Pair<Double, Long> {
        if (since < 0) return 0.0 to 0L
        val result = count * 1000.0 / maxOf(1L, now - since) to maxOf(longest, now - last)
        count = 0; longest = 0; since = now
        return result
    }
}
