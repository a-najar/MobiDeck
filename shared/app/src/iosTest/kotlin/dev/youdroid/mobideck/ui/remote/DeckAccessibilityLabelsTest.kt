package dev.youdroid.mobideck.ui.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.Computer
import dev.youdroid.mobideck.domain.remote.ComputerStatus
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.StripApp
import dev.youdroid.mobideck.domain.remote.StripItem
import dev.youdroid.mobideck.domain.remote.TouchStrip
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * F22 audit: every button on the deck screen (rail, page chevrons, touch strip) has a name of its own —
 * a content description on the clickable node, or text inside it. An icon-only button named only by
 * its child image read as a bare "button" in VoiceOver.
 */
@OptIn(ExperimentalTestApi::class)
class DeckAccessibilityLabelsTest {

    @Test
    fun `every deck button in landscape is labelled`() = runComposeUiTest {
        showDeck(widthDp = 860, heightDp = 400)

        assertEquals(emptyList(), unlabelledButtons())
        assertTrue(labelledButtons().containsAll(listOf("Next page", "Previous page", "Deck settings", "Disconnect", "Expand Touch Bar")), "found ${labelledButtons()}")
    }

    @Test
    fun `an icon-only strip key with no label is named after its icon and never its id`() = runComposeUiTest {
        showDeck(widthDp = 860, heightDp = 400)

        val labels = labelledButtons()
        assertTrue(labels.containsAll(listOf("Close", "Play pause")), "found $labels")
        assertTrue(labels.none { it == "esc" || it == "k_3f9a" }, "a wire id leaked into a label: $labels")
    }

    @Test
    fun `every deck button in portrait is labelled`() = runComposeUiTest {
        showDeck(widthDp = 400, heightDp = 860)

        assertEquals(emptyList(), unlabelledButtons())
        assertTrue(labelledButtons().containsAll(listOf("Next page", "Previous page")), "found ${labelledButtons()}")
    }

    private fun ComposeUiTest.showDeck(widthDp: Int, heightDp: Int) {
        setContent {
            DeckTheme {
                Box(Modifier.requiredSize(widthDp.dp, heightDp.dp)) {
                    RemoteDeckScreen(deckState(), NoActions)
                }
            }
        }
        waitForIdle()
    }

    /** The clickable nodes with no content description of their own and no text inside. */
    private fun ComposeUiTest.unlabelledButtons(): List<String> =
        clickableNodes().filterNot { it.hasOwnDescription() || it.hasText() }.map { it.config.toString() }

    private fun ComposeUiTest.labelledButtons(): List<String> =
        clickableNodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    private fun ComposeUiTest.clickableNodes(): List<SemanticsNode> =
        onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()

    private fun SemanticsNode.hasOwnDescription() =
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.isNotBlank() }

    private fun SemanticsNode.hasText(): Boolean =
        config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.isNotBlank() } || children.any { it.hasText() }

    private fun deckState(): RemoteDeckUiState {
        val desktop = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac")
        val keys = listOf(RemoteKey("play", 0, "Play", "⏯", null, null))
        val profile = RemoteProfile(
            name = "Streaming",
            columns = 3,
            rows = 2,
            pages = listOf(RemotePage("one", "One", keys), RemotePage("two", "Two", keys), RemotePage("three", "Three", keys)),
        )
        val strip = TouchStrip(
            app = StripApp("Music", null),
            escape = StripItem.Button("esc", "", null, null, "close", null),
            items = listOf(
                StripItem.Button("play", "Play", null, null, "play-pause", null),
                StripItem.Button("k_3f9a", "", null, null, "play-pause", null), // generated id, icon only
            ),
            controls = listOf(StripItem.Slider("volume", "Volume", null, null, "volume", value = 0.5f, step = 0.0625f)),
            functionKeys = true,
        )
        return RemoteDeckUiState(
            connection = ConnectionState.Connected(desktop, "Studio Mac", profile),
            pageIndex = 1, // both page chevrons enabled
            strip = strip,
            computers = listOf(Computer("c1", "Studio Mac", "s1", ComputerStatus.Connected, hasDeck = true, canRelay = true)),
        )
    }

    private companion object {
        val NoActions = RemoteDeckActions({}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {})
    }
}
