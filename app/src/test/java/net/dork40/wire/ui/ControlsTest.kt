package net.dork40.wire.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ControlsTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val activity = Robolectric.buildActivity(ComponentActivity::class.java)

    private fun show(content: @Composable () -> Unit) = activity.get().setContent { content() }

    @Before fun open() { activity.setup() }

    /** A cursor left blinking would keep the next tests from ever being idle. */
    @After fun close() { show {}; compose.waitForIdle(); activity.pause().stop().destroy() }

    @Test fun aFingerHitsEveryControl() {
        show { Row { Back {}; Btn("Ok", Modifier.testTag("button")) {}; Link("New", Modifier.testTag("link")) {} } }
        for (node in listOf(compose.onNodeWithContentDescription("Back"), compose.onNodeWithTag("button"), compose.onNodeWithTag("link")))
            node.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }

    @Test fun theWholeRowSwitches() {
        var on by mutableStateOf(false)
        show { SwitchRow("Do not disturb", "Quiet", on) { on = it } }
        compose.onNodeWithText("Do not disturb").performClick()
        assertEquals(true, on)
    }

    @Test fun nextOnTheKeyboardGoesToTheNextField() {
        var sent = 0
        show {
            Column {
                Field("mira", {}, "Username", Modifier.testTag("name"), imeAction = ImeAction.Next)
                Field("", {}, "Password", Modifier.testTag("password"), password = true, imeAction = ImeAction.Done, onIme = { sent++ })
            }
        }
        compose.onNodeWithTag("name").performClick()
        compose.onNodeWithTag("name").performImeAction()
        compose.onNodeWithTag("password").assertIsFocused().performImeAction()
        assertEquals(1, sent)
    }
}
