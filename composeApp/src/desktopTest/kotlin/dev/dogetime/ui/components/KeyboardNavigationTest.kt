package dev.dogetime.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class KeyboardNavigationTest {

    // App-wide state: each test starts with the keyboard not in use.
    @BeforeTest
    fun reset() {
        KeyboardInUse.active = false
    }

    /** A 2×2 grid of buttons, the top-left one focused, under the app's keyboard navigation. */
    @Composable
    private fun Grid(onFocusVisible: (String, Boolean) -> Unit) {
        val first = remember { FocusRequester() }
        CompositionLocalProvider(LocalKeyNavigation provides true) {
            Box(Modifier.keyboardNavigation()) {
                Column {
                    for (row in 0..1) Row {
                        for (column in 0..1) {
                            val tag = "$row$column"
                            val interactions = remember { MutableInteractionSource() }
                            onFocusVisible(tag, interactions.collectIsFocusVisible())
                            Box(
                                Modifier
                                    .size(80.dp)
                                    .testTag(tag)
                                    .then(if (tag == "00") Modifier.focusRequester(first) else Modifier)
                                    .clickable(interactionSource = interactions, indication = null) {},
                            ) { Text(tag) }
                        }
                    }
                }
            }
        }
        androidx.compose.runtime.LaunchedEffect(Unit) { first.requestFocus() }
    }

    @Test
    fun arrowKeysMoveTheFocus() = runComposeUiTest {
        setContent { Grid { _, _ -> } }
        onNodeWithTag("00").assertIsFocused()
        onNodeWithTag("00").performKeyInput { pressKey(Key.DirectionRight) }
        onNodeWithTag("01").assertIsFocused()
        onNodeWithTag("01").performKeyInput { pressKey(Key.DirectionDown) }
        onNodeWithTag("11").assertIsFocused()
        onNodeWithTag("11").performKeyInput { pressKey(Key.DirectionLeft) }
        onNodeWithTag("10").assertIsFocused()
        onNodeWithTag("10").performKeyInput { pressKey(Key.DirectionUp) }
        onNodeWithTag("00").assertIsFocused()
    }

    @Test
    fun focusShowsOnlyWhileTheKeyboardIsInUse() = runComposeUiTest {
        val visible = mutableMapOf<String, Boolean>()
        setContent { Grid { tag, shown -> visible[tag] = shown } }
        waitForIdle()
        // Focused from the start, but no key pressed yet: nothing shows.
        assertFalse(visible.getValue("00"))

        onNodeWithTag("00").performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertTrue(visible.getValue("01"))
        assertEquals(listOf("01"), visible.filterValues { it }.keys.toList())

        // A click puts the keyboard away: the focus stays, but no longer shows.
        onRoot().performMouseInput { click() }
        waitForIdle()
        assertTrue(visible.values.none { it })
    }
}
