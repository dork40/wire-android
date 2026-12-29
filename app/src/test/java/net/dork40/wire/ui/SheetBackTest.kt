package net.dork40.wire.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SheetBackTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun backClosesTheSheetFirstAndOnlyThenLeavesTheScreen() {
        var open by mutableStateOf(true)
        var left = 0
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            BackHandler { left++ }
            Sheet(open, { open = false }) { BasicText("Safety number") }
        }
        compose.onNodeWithText("Safety number").assertExists()

        activity.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()
        assertEquals("the screen under the sheet stays", 0, left)
        compose.onNodeWithText("Safety number").assertDoesNotExist()

        activity.onBackPressedDispatcher.onBackPressed()
        assertEquals(1, left)
    }
}
