package net.dork40.wire.proto

import org.junit.Assert.assertEquals
import org.junit.Test

class WebpFormatTest {
    @Test fun api30UsesNewFormats() {
        assertEquals("WEBP_LOSSLESS" to 80, FileTransfer.webpFormat(30, true))
        assertEquals("WEBP_LOSSY" to 90, FileTransfer.webpFormat(35, false))
    }

    @Test fun api29FallsBackToLegacyWebp() {
        assertEquals("WEBP" to 100, FileTransfer.webpFormat(29, true))
        assertEquals("WEBP" to 90, FileTransfer.webpFormat(29, false))
    }
}
