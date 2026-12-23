package net.dork40.wire

import net.dork40.wire.proto.ShareQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareQualityTest {
    @Test fun autoIsDefaultAndKeepsFullPixelResolution() {
        val p = ShareQuality.plan("auto", 1080, 2424)
        assertTrue(p.auto); assertEquals("auto", p.name)
        assertEquals(854, p.width); assertEquals(1920, p.height)
        assertTrue(ShareQuality.plan("anything", 1080, 2424).auto)
    }
    @Test fun manualIsFixed720() {
        val p = ShareQuality.plan("manual", 1080, 2424)
        assertEquals(570, p.width); assertEquals(1280, p.height); assertEquals(30, p.fps)
    }
    @Test fun neverUpscalesAndStaysEven() {
        val p = ShareQuality.plan("auto", 721, 1281)
        assertEquals(720, p.width); assertEquals(1280, p.height)
    }
    @Test fun startsHigherOnWifiThanOnMobileData() {
        assertEquals(4_000_000, ShareQuality.plan("auto", 1080, 2424).startBitrate)
        val mobile = ShareQuality.plan("auto", 1080, 2424, cellular = true)
        assertTrue(mobile.startBitrate < mobile.maxBitrate!!)
    }
}
