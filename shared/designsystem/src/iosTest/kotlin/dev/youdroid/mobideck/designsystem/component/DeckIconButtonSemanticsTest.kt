package dev.youdroid.mobideck.designsystem.component

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.runComposeUiTest
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** F22: an icon-only Deck button names its clickable node, so VoiceOver doesn't read a bare "button". */
@OptIn(ExperimentalTestApi::class)
class DeckIconButtonSemanticsTest {

    @Test
    fun `the clickable node itself carries the description - enabled or not`() = runComposeUiTest {
        setContent {
            DeckTheme {
                DeckIconButton(DeckIcons.ChevronRight, "Next page", onClick = {})
                DeckIconButton(DeckIcons.ChevronRight, "Previous page", onClick = {}, enabled = false)
            }
        }

        onNode(hasClickAction() and hasContentDescription("Next page"), useUnmergedTree = true).assertExists()
        onNode(hasClickAction() and hasContentDescription("Previous page"), useUnmergedTree = true).assertExists()
    }

    @Test
    fun `the icon is decorative so the name is read once`() = runComposeUiTest {
        setContent { DeckTheme { DeckIconButton(DeckIcons.ChevronRight, "Next page", onClick = {}) } }

        onNode(hasClickAction()).assert(SemanticsMatcher("one description") { node ->
            node.config[SemanticsProperties.ContentDescription] == listOf("Next page")
        })
        assertEquals(1, onAllNodes(hasContentDescription("Next page"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
