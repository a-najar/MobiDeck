package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.fakes.FakeFrontmostApp
import dev.youdroid.mobideck.desktop.server.fakes.ManualLiveTimer
import dev.youdroid.mobideck.desktop.server.fakes.RecordingKeyStateHub
import dev.youdroid.mobideck.desktop.server.fakes.RecordingLevelControl
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateUpdate
import dev.youdroid.mobideck.desktop.server.strip.SliderId
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.WireKeyState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** The phase-3 fakes behave as their ports promise (builders rely on them). */
class Phase3SeamsTest {
    @Test
    fun recordingHubReplacesClearsAndSnapshotsWithReplaceFirst() {
        val hub = RecordingKeyStateHub()
        val heard = mutableListOf<ServerMessage.KeyState>()
        hub.subscribe { heard += it }
        hub.set(listOf(KeyStateUpdate(WireKeyState("cpu", caption = "12%")), KeyStateUpdate(WireKeyState("art", image = "h"), byteArrayOf(1))))
        assertEquals(byteArrayOf(1).toList(), hub.imageBytes("h")?.toList())
        hub.set(listOf(KeyStateUpdate.clear("art")))
        assertNull(hub.imageBytes("h"))
        assertEquals(listOf("cpu"), hub.snapshot().map { it.id })
        val snapshot = hub.snapshotMessages(setOf("cpu")).single()
        assertTrue(snapshot.replace)
        assertEquals(JsonPrimitive("12%"), snapshot.keys.single().jsonObject["caption"])
        assertEquals(2, heard.size)
        hub.clearAll()
        assertEquals(emptyList(), hub.snapshot())
    }

    @Test
    fun manualTimerRunsDueTasksInOrderAndSkipsCancelled() {
        val timer = ManualLiveTimer()
        val ran = mutableListOf<String>()
        timer.schedule(1_000) { ran += "a"; timer.schedule(500) { ran += "c" } }
        timer.schedule(1_200) { ran += "b" }
        timer.schedule(100) { ran += "never" }.cancel()
        timer.advanceBy(1_499)
        assertEquals(listOf("a", "b"), ran)
        timer.advanceBy(1)
        assertEquals(listOf("a", "b", "c"), ran)
        assertEquals(0, timer.pending)
    }

    @Test
    fun levelControlAndFrontmostFakesAreDryRuns() = runTest {
        val levels = RecordingLevelControl()
        val readings = mutableListOf<Map<SliderId, Double>>()
        levels.emit(mapOf(SliderId.Volume to 0.1)) // not started: dropped
        levels.start { readings += it }
        levels.emit(mapOf(SliderId.Volume to 0.4))
        assertEquals(0.7, levels.apply(SliderId.Volume, 0.7, 0.4))
        assertEquals(listOf(mapOf(SliderId.Volume to 0.4)), readings)
        assertEquals(listOf(SliderId.Volume to 0.7), levels.applied)

        val front = FakeFrontmostApp()
        val apps = mutableListOf<String>()
        front.start { apps += it.name }
        front.bringToFront("Safari", "com.apple.Safari")
        front.bringToFront(FrontmostAppInfo("Safari", "com.apple.Safari"))
        front.bringToFront("Xcode")
        assertEquals(listOf("Safari", "Xcode"), apps)
    }
}
