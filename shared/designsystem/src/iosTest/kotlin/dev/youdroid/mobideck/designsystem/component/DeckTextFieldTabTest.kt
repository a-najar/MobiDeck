package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** A multi-line field must not trap keyboard users: Tab / Shift+Tab move focus, no literal tab is typed. */
@OptIn(ExperimentalTestApi::class)
class DeckTextFieldTabTest {
    /** The editable node inside the field tagged [tag] (the tag sits on the field's outer column). */
    private fun ComposeUiTest.field(tag: String) = onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))

    @Test
    fun `Tab in a multi-line field moves focus on instead of typing a tab`() = runComposeUiTest {
        var text by mutableStateOf("hello")
        setContent {
            DeckTheme {
                Column {
                    var name by remember { mutableStateOf("") }
                    DeckTextField(name, { name = it }, Modifier.testTag("name"))
                    DeckTextField(text, { text = it }, Modifier.testTag("text"), minLines = 3)
                    DeckTextField("", {}, Modifier.testTag("after"))
                }
            }
        }

        field("text").performClick()
        field("text").performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        field("after").assertIsFocused()
        assertEquals("hello", text)

        field("text").performClick()
        field("text").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
        field("name").assertIsFocused()
        assertEquals("hello", text)
    }
}
