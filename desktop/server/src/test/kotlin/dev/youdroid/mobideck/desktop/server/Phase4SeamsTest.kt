package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.clipboard.ClipContent
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardSnapshot
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardWrite
import dev.youdroid.mobideck.desktop.server.clipboard.NoClipboard
import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import dev.youdroid.mobideck.desktop.server.fakes.FakeRelayApi
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryClipboardHistoryStore
import dev.youdroid.mobideck.desktop.server.fakes.RecordingPhoneRelayLink
import dev.youdroid.mobideck.desktop.server.fakes.RecordingRelaySessions
import dev.youdroid.mobideck.desktop.server.fakes.RecordingReveal
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedFilePicker
import dev.youdroid.mobideck.desktop.server.fakes.TempDownloadsFolder
import dev.youdroid.mobideck.desktop.server.files.PickRequest
import dev.youdroid.mobideck.desktop.server.files.SystemDownloadsFolder
import dev.youdroid.mobideck.desktop.server.files.defaultDownloadDir
import dev.youdroid.mobideck.desktop.server.files.revealCommand
import dev.youdroid.mobideck.desktop.server.relay.NoRelayApi
import dev.youdroid.mobideck.desktop.server.relay.NoRelaySessions
import dev.youdroid.mobideck.desktop.server.relay.RelayAction
import dev.youdroid.mobideck.desktop.server.relay.RelayOutcome
import dev.youdroid.mobideck.desktop.server.relay.RelaySessions
import dev.youdroid.mobideck.desktop.server.relay.RelayTarget
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** The phase-4 fakes and stand-ins behave as their ports promise (the parallel agents rely on them). */
class Phase4SeamsTest {
    @Test
    fun fakeClipboardSkipsUnchangedPollsAndHidesConcealedText() = runTest {
        val clip = FakeClipboard()
        clip.copy("hello")
        val first = clip.poll(null, 2000)
        assertEquals(ClipboardSnapshot(changeCount = 1, text = "hello"), first)
        assertEquals(ClipboardSnapshot(changeCount = 1), clip.poll(1, 2000), "unchanged: no text read")
        clip.copyConcealed("hunter2")
        assertEquals(ClipboardSnapshot(changeCount = 2, concealed = true), clip.poll(1, 2000))
        assertNull(clip.readText())
        assertEquals(ClipContent.Unsupported, clip.read())
        clip.copy("x".repeat(10))
        assertTrue(clip.poll(null, 5).tooLong)
        assertEquals(ClipboardWrite.Written, clip.write(ClipContent.Image(byteArrayOf(1, 2))))
        assertEquals(ClipContent.Image(byteArrayOf(1, 2)), clip.read())
        assertEquals(listOf(null, 1L, 1L, null), clip.polls.toList())
    }

    @Test
    fun fakeClipboardWithoutChangeCountAlwaysReads() = runTest {
        val clip = FakeClipboard(withChangeCount = false)
        clip.copy("a")
        assertEquals(ClipboardSnapshot(text = "a"), clip.poll(null, 2000))
        assertEquals(ClipboardSnapshot(text = "a"), clip.poll(null, 2000))
        assertEquals(ClipboardWrite.Unsupported, NoClipboard.write(ClipContent.Text("x")))
    }

    @Test
    fun historyStoreKeepsTheReferenceRules() = runTest {
        val store = InMemoryClipboardHistoryStore()
        assertFalse(store.record("off: never kept"))
        assertEquals(SettingsResult.Saved, store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 2)))
        assertTrue(store.record("a"))
        assertTrue(store.record("b"))
        assertFalse(store.record("   "))
        assertTrue(store.record("a"))
        assertEquals(listOf("a", "b"), store.state.value.items)
        assertEquals("b", store.item(1))
        assertNull(store.item(-1))
        store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 1))
        assertEquals(listOf("a"), store.state.value.items)
        store.saveSettings(ClipboardHistorySettings(enabled = false, maxItems = 1))
        assertEquals(emptyList(), store.state.value.items)
        assertFalse(store.enabled)
        assertNull(store.item(0))
    }

    @Test
    fun relayFakesRecordAndStandInsRefuse() = runTest {
        val sessions = RecordingRelaySessions()
        val link = RecordingPhoneRelayLink()
        sessions.attach(link)
        sessions.onMessage(link, RelayMessage.Peers(emptyList()))
        sessions.onFrame(link, ByteArray(40))
        val press = RelayAction.SendClipboard(RelayTarget.of("other"))
        assertEquals(RelayOutcome.Ok(), sessions.runAction(press, link))
        assertEquals(5 - 1, sessions.events.size)
        assertTrue(link.send(RelayMessage.XferProgress("0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b", 1)))
        link.open = false
        assertFalse(link.sendFrame(ByteArray(33)))

        assertFalse(NoRelaySessions.available)
        assertEquals(RelayOutcome.Failed(RelaySessions.NOT_AVAILABLE), NoRelaySessions.runAction(press, null))
        assertEquals(RelayOutcome.Failed(RelaySessions.NOT_AVAILABLE), NoRelayApi().sendClipboard(RelayTarget.Other))
        assertEquals(RelayTarget.Computer("b1d0c0de-0000-4000-8000-00000000000a"), RelayTarget.of("B1D0C0DE-0000-4000-8000-00000000000A"))

        val api = FakeRelayApi()
        api.setReceiveSettings(RelaySettings(receiveFiles = false))
        assertFalse(api.receiveSettings.value.receiveFiles)
    }

    @Test
    fun fileEdgesAreFakedAndTheirCommandsAreArgvOnly() = runTest {
        val picker = ScriptedFilePicker(listOf(Path.of("/tmp/a")), null)
        assertEquals(listOf(Path.of("/tmp/a")), picker.pick(PickRequest()))
        assertNull(picker.pick(PickRequest()), "cancelled")
        val root = Files.createTempDirectory("md-downloads")
        try {
            val downloads = TempDownloadsFolder(root, free = 10)
            assertEquals(root, downloads.folder(RelaySettings()))
            assertEquals(10, downloads.freeBytes(root))
            assertTrue(SystemDownloadsFolder(root).freeBytes(root.resolve("not/yet/there")) > 0)
        } finally {
            Files.deleteIfExists(root)
        }
        assertEquals(Path.of("/Users/me/Downloads/MobiDeck"), defaultDownloadDir(Path.of("/Users/me")))
        assertEquals(Path.of("/custom"), SystemDownloadsFolder(Path.of("/Users/me")).folder(RelaySettings(downloadDir = "/custom")))
        val file = Path.of("/Users/me/Downloads/MobiDeck/a b.txt")
        assertEquals(listOf("/usr/bin/open", "-R", file.toString()), revealCommand(file, Platform.Mac))
        assertEquals(listOf("explorer.exe", "/select,$file"), revealCommand(file, Platform.Windows))
        val reveal = RecordingReveal()
        reveal.reveal(file)
        assertEquals(listOf(file), reveal.revealed.toList())
    }
}
