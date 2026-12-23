package net.dork40.wire.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxTest {
    private val a = Any(); private val b = Any()

    @Test fun keepsOrderAndSendsOncePerConnection() {
        val o = Outbox()
        (1..50).forEach { o.add("$it", "m$it") }
        assertEquals((1..50).map { "m$it" }, o.take(a).map { it.second })
        assertTrue(o.take(a).isEmpty())
        o.add("51", "m51")
        assertEquals(listOf("51" to "m51"), o.take(a))
    }

    @Test fun unconfirmedMessagesGoAgainOnTheNextConnection() {
        val o = Outbox()
        o.add("1", "one"); o.add("2", "two"); o.add("3", "three")
        o.take(a); o.confirmed("1"); o.edit("3", "THREE"); o.edit("9", "ghost")
        assertEquals(listOf("2" to "two", "3" to "THREE"), o.take(b))
        o.confirmed("2"); o.confirmed("3")
        assertTrue(o.isEmpty() && o.take(Any()).isEmpty())
    }
}
