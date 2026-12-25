package net.dork40.wire

import org.junit.Assert.assertEquals
import org.junit.Test

class SoundsTest {
    @Test fun `several messages in a row ping once`() {
        val g = PingGate(4_000)
        assertEquals(listOf(true, false, false, true, false), listOf(0L, 300, 3_900, 4_000, 7_900).map(g::pass))
    }

    @Test fun `the chat on screen stays quiet and so does Do not disturb`() {
        assertEquals(Alert.NOTHING, Alert.of(foreground = true, chatOnScreen = true, dnd = false))
        assertEquals(Alert.PING, Alert.of(foreground = true, chatOnScreen = false, dnd = false))
        // The chat was open when the app went to the background.
        assertEquals(Alert.NOTIFICATION, Alert.of(foreground = false, chatOnScreen = true, dnd = false))
        for (front in listOf(true, false)) assertEquals(Alert.NOTHING, Alert.of(front, chatOnScreen = false, dnd = true))
    }
}
