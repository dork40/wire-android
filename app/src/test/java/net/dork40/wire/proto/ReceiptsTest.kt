package net.dork40.wire.proto

import org.junit.Assert.assertEquals
import org.junit.Test

class ReceiptsTest {
    @Test fun incomingMessageGetsSingleReadReceipt() {
        val r = Receipts.forIncoming("0123456789abcdef0123456789abcdef")
        assertEquals(1, r.size)
        assertEquals("message_read", r[0].getString("kind"))
        assertEquals("0123456789abcdef0123456789abcdef", r[0].getString("id"))
    }
}
