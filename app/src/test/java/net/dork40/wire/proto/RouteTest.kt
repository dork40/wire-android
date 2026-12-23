package net.dork40.wire.proto

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteTest {
    private fun c(type: String) = "candidate:1 1 udp 2122260223 192.0.2.1 50000 typ $type generation 0"

    @Test fun labels() {
        assertEquals(Route.DIRECT, Route.of(c("host"), c("srflx")))
        assertEquals(Route.DIRECT, Route.of(c("prflx"), c("host")))
        assertEquals(Route.RELAY, Route.of(c("relay"), c("srflx")))
        assertEquals(Route.RELAY, Route.of(c("host"), c("relay")))
        assertEquals(Route.UNKNOWN, Route.of(null, c("host")))
    }

    @Test fun cellularSharesStartSmaller() {
        val lte = ShareQuality.plan("auto", 1080, 2424, cellular = true)
        assertEquals(listOf(570, 1280, 24, ShareQuality.CELLULAR_MAX_BPS), listOf(lte.width, lte.height, lte.fps, lte.maxBitrate))
        assertEquals(null, ShareQuality.plan("auto", 1080, 2424).maxBitrate)
    }
}
