package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.designsystem.foundation.DeckHapticEvent
import dev.youdroid.mobideck.designsystem.foundation.DeckHaptics
import dev.youdroid.mobideck.domain.remote.ClickState
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PointerAcceleration
import dev.youdroid.mobideck.domain.remote.PointerButton
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.domain.remote.TrackpadAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadDispatchTest {

    private val calls = mutableListOf<String>()
    private val haptics = mutableListOf<DeckHapticEvent>()
    private val feel = DeckHaptics { haptics += it }
    private val actions = TrackpadActions(
        onPointerMove = { dx, dy -> calls += "move $dx $dy" },
        onScroll = { dx, dy -> calls += "scroll $dx $dy" },
        onClick = { b, s -> calls += "click ${b.wire} ${s.wire}" },
        onTypeText = { calls += "text $it" },
        onTypeKey = { k, m -> calls += "key $k $m" },
    )

    @Test
    fun `moves go through the acceleration curve and scroll is natural`() {
        TrackpadAction.Move(2f, 0f, 100).dispatchTo(actions, feel)
        TrackpadAction.Scroll(0f, -3f).dispatchTo(actions, feel)
        val (mx, my) = PointerAcceleration.pointerDelta(2f, 0f, 100)
        val (sx, sy) = PointerAcceleration.scrollDelta(0f, -3f)
        assertEquals(listOf("move $mx $my", "scroll $sx $sy"), calls)
        assertTrue("no haptics for motion", haptics.isEmpty())
    }

    @Test
    fun `clicks feel like a key, a drag grabs and releases`() {
        TrackpadAction.Click(PointerButton.Left, ClickState.Click).dispatchTo(actions, feel)
        TrackpadAction.Click(PointerButton.Left, ClickState.Down).dispatchTo(actions, feel)
        TrackpadAction.Click(PointerButton.Left, ClickState.Up).dispatchTo(actions, feel)
        assertEquals(listOf("click left click", "click left down", "click left up"), calls)
        assertEquals(listOf(DeckHapticEvent.KeyDown, DeckHapticEvent.Grab, DeckHapticEvent.KeyUp), haptics)
    }

    @Test
    fun `trackpad mode is offered only while connected and the desktop allows input`() {
        val connected = ConnectionState.Connected(DesktopEndpoint("10.0.0.2", 7710, "Mac"), "Mac", RemoteProfile("P", 1, 1, emptyList()))
        assertFalse(RemoteDeckUiState(connection = connected).canUseTrackpad)
        assertTrue(RemoteDeckUiState(connection = connected, serverFeatures = setOf(ServerFeatures.POINTER)).canUseTrackpad)
        assertTrue(RemoteDeckUiState(connection = connected, serverFeatures = setOf(ServerFeatures.KEYBOARD)).canUseTrackpad)
        assertFalse(RemoteDeckUiState(serverFeatures = setOf(ServerFeatures.POINTER)).canUseTrackpad)
    }
}
