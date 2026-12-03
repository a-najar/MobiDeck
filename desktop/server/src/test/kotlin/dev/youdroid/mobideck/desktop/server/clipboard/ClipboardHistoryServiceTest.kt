package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import dev.youdroid.mobideck.desktop.server.fakes.ManualLiveTimer
import dev.youdroid.mobideck.desktop.server.keystate.CoalescingKeyStateHub
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import dev.youdroid.mobideck.protocol.WireKeyState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Port of the service cases of desktop-companion/src/clipboard/history.test.ts: a FAKE clipboard,
 * virtual time for the poll timer, the real key-state hub. Nothing reads the real clipboard.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClipboardHistoryServiceTest {
    private val hub = CoalescingKeyStateHub(ManualLiveTimer(), minIntervalMs = 0)

    @AfterTest
    fun tearDown() = hub.close()

    private fun profile(keys: String): ProfileConfig =
        (parseConfigText("""{"name":"P","columns":4,"rows":1,"pages":[{"id":"main","name":"Main","keys":[$keys]}]}""") as ConfigResult.Ok).config

    private val clipKeys = profile(
        """
        {"id":"c0","slot":0,"label":"Clip 1","action":{"type":"pasteClip","index":0}},
        {"id":"c1","slot":1,"label":"Clip 2","action":{"type":"pasteClip","index":1}},
        {"id":"other","slot":2,"label":"Other","action":{"type":"text","text":"x"}}
        """,
    )

    private class Setup(val clip: FakeClipboard, val store: SettingsClipboardHistoryStore, val history: ClipboardHistoryService)

    private suspend fun TestScope.setup(enabled: Boolean = true, maxItems: Int = 8, withChangeCount: Boolean = true): Setup {
        val clip = FakeClipboard(withChangeCount = withChangeCount)
        val store = SettingsClipboardHistoryStore(InMemorySettingsStore(), clip, Dispatchers.Unconfined)
        store.saveSettings(ClipboardHistorySettings(enabled, maxItems))
        val history = ClipboardHistoryService(store, clip, hub, backgroundScope, pollMs = POLL)
        history.setProfile(clipKeys)
        return Setup(clip, store, history)
    }

    /** One tick of the poll timer (TS `timers.fire()`). */
    private fun TestScope.fire() {
        advanceTimeBy(POLL)
        runCurrent()
    }

    private fun label(id: String, text: String) = WireKeyState(id, label = text)

    @Test
    fun `finds the keys whose tap action is pasteClip`() {
        assertEquals(mapOf("c0" to 0, "c1" to 1), pasteClipKeys(clipKeys))
    }

    @Test
    fun `is off by default - never reads the clipboard and publishes nothing`() = runTest {
        val s = setup(enabled = false)
        s.clip.copy("secret")
        s.history.hold("phones", true)
        runCurrent()
        fire()
        assertEquals(0, s.clip.reads)
        assertEquals(0, s.clip.polls.size)
        assertNull(s.store.item(0))
        assertEquals(emptyList(), hub.snapshot())
        assertFalse(s.store.enabled)
    }

    @Test
    fun `only polls while a phone is connected`() = runTest {
        val s = setup()
        s.clip.copy("a")
        fire()
        assertEquals(0, s.clip.polls.size)
        s.history.hold("phones", true)
        runCurrent()
        assertEquals(1, s.clip.polls.size)
        s.history.hold("phones", false)
        fire()
        fire()
        assertEquals(1, s.clip.polls.size)
    }

    @Test
    fun `records new copies newest first and publishes short previews to pasteClip keys only`() = runTest {
        val s = setup()
        s.clip.copy("first")
        s.history.hold("phones", true)
        runCurrent()
        s.clip.copy("The second copied text is quite a bit longer")
        fire()
        assertEquals("The second copied text is quite a bit longer", s.store.item(0))
        assertEquals("first", s.store.item(1))
        assertEquals(listOf(label("c0", "The second copied text…"), label("c1", "first")), hub.snapshot())
        assertTrue(hub.snapshot().all { (it.label ?: "").length <= 24 })
    }

    @Test
    fun `skips the text read when the change count did not move`() = runTest {
        val s = setup()
        s.clip.copy("a")
        s.history.hold("phones", true)
        runCurrent()
        val reads = s.clip.reads
        fire()
        fire()
        assertEquals(reads, s.clip.reads)
        assertEquals(listOf<Long?>(1, 1), s.clip.polls.drop(1))
    }

    @Test
    fun `never keeps concealed password manager items`() = runTest {
        val s = setup()
        s.history.hold("phones", true)
        runCurrent()
        s.clip.copyConcealed("hunter2")
        fire()
        assertNull(s.store.item(0))
        assertEquals(emptyList(), hub.snapshot())
        s.clip.copy("fine")
        fire()
        assertEquals("fine", s.store.item(0))
        assertNull(s.store.item(1))
    }

    @Test
    fun `works without a change count - compares by text`() = runTest {
        val s = setup(withChangeCount = false)
        s.clip.copy("one")
        s.history.hold("phones", true)
        runCurrent()
        fire()
        assertEquals("one", s.store.item(0))
        assertNull(s.store.item(1))
        s.clip.copy("two")
        fire()
        assertEquals("two", s.store.item(0))
        assertEquals("one", s.store.item(1))
    }

    @Test
    fun `caps at maxItems and de-duplicates`() = runTest {
        val s = setup(maxItems = 2)
        s.history.hold("phones", true)
        runCurrent()
        for (t in listOf("a", "b", "c", "b")) {
            s.clip.copy(t)
            fire()
        }
        assertEquals(listOf("b", "c", null), listOf(s.store.item(0), s.store.item(1), s.store.item(2)))
    }

    @Test
    fun `ignores blank and over-long copies`() = runTest {
        val s = setup()
        s.history.hold("phones", true)
        runCurrent()
        s.clip.copy("   ")
        fire()
        s.clip.copy("x".repeat(2001))
        fire()
        assertNull(s.store.item(0))
    }

    @Test
    fun `survives a failed read and keeps polling`() = runTest {
        val s = setup()
        s.clip.failure = IllegalStateException("pasteboard busy")
        s.history.hold("phones", true)
        runCurrent()
        s.clip.failure = null
        s.clip.copy("after")
        fire()
        assertEquals("after", s.store.item(0))
    }

    @Test
    fun `turning it off forgets every item, clears the previews and stops polling`() = runTest {
        val s = setup()
        s.clip.copy("a")
        s.history.hold("phones", true)
        runCurrent()
        assertEquals(1, hub.snapshot().size)
        s.store.saveSettings(ClipboardHistorySettings(enabled = false, maxItems = 8))
        runCurrent()
        assertEquals(emptyList(), hub.snapshot())
        assertNull(s.store.item(0))
        val polls = s.clip.polls.size
        fire()
        assertEquals(polls, s.clip.polls.size)
        // Back on: starts from an empty history (nothing survived in memory), then reads the copy again.
        s.store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 8))
        runCurrent()
        assertEquals("a", s.store.item(0))
        assertNull(s.store.item(1))
    }

    @Test
    fun `lowering maxItems drops the oldest items`() = runTest {
        val s = setup()
        s.history.hold("phones", true)
        runCurrent()
        for (t in listOf("a", "b", "c")) {
            s.clip.copy(t)
            fire()
        }
        s.store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 1))
        runCurrent()
        assertEquals("c", s.store.item(0))
        assertNull(s.store.item(1))
        assertEquals(listOf(label("c0", "c")), hub.snapshot())
    }

    @Test
    fun `follows profile changes - new pasteClip keys get previews, removed ones are cleared`() = runTest {
        val s = setup()
        s.clip.copy("x")
        s.history.hold("phones", true)
        runCurrent()
        assertEquals(listOf(label("c0", "x")), hub.snapshot())
        s.history.setProfile(profile("""{"id":"n0","slot":0,"label":"New","action":{"type":"pasteClip","index":0}}"""))
        assertEquals(listOf(label("n0", "x")), hub.snapshot())
    }

    @Test
    fun `close forgets everything, clears the previews and stops polling`() = runTest {
        val s = setup()
        s.clip.copy("x")
        s.history.hold("phones", true)
        runCurrent()
        s.history.close()
        assertEquals(emptyList(), hub.snapshot())
        assertNull(s.store.item(0))
        val polls = s.clip.polls.size
        s.clip.copy("y")
        fire()
        assertEquals(polls, s.clip.polls.size)
        s.history.hold("phones", true)
        fire()
        assertEquals(polls, s.clip.polls.size, "a closed service never polls again")
    }

    @Test
    fun `a read in flight when polling stops is dropped`() = runTest {
        val clip = object : dev.youdroid.mobideck.desktop.server.clipboard.Clipboard by FakeClipboard() {
            var gate = kotlinx.coroutines.CompletableDeferred<Unit>()

            override suspend fun poll(since: Long?, maxTextChars: Int): ClipboardSnapshot {
                gate.await()
                return ClipboardSnapshot(changeCount = 1, text = "late")
            }
        }
        val store = SettingsClipboardHistoryStore(InMemorySettingsStore(), clip, Dispatchers.Unconfined)
        store.saveSettings(ClipboardHistorySettings(enabled = true))
        val history = ClipboardHistoryService(store, clip, hub, backgroundScope, pollMs = POLL)
        history.hold("phones", true)
        runCurrent()
        history.hold("phones", false)
        clip.gate.complete(Unit)
        runCurrent()
        assertNull(store.item(0))
    }

    @Test
    fun `without a clipboard it stays empty`() = runTest {
        val store = SettingsClipboardHistoryStore(InMemorySettingsStore(), NoClipboard, Dispatchers.Unconfined)
        store.saveSettings(ClipboardHistorySettings(enabled = true))
        val history = ClipboardHistoryService(store, null, hub, backgroundScope, pollMs = POLL)
        history.setProfile(clipKeys)
        history.hold("phones", true)
        fire()
        assertNull(store.item(0))
        assertNull(store.readCurrent())
        history.close()
    }

    private companion object {
        const val POLL = 1_000L
    }
}
