package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.clipboard.ClipContent
import dev.youdroid.mobideck.desktop.server.clipboard.Clipboard
import dev.youdroid.mobideck.desktop.server.clipboard.NoClipboard
import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import dev.youdroid.mobideck.desktop.server.fakes.RecordingPhoneRelayLink
import dev.youdroid.mobideck.desktop.server.fakes.RecordingReveal
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedFilePicker
import dev.youdroid.mobideck.desktop.server.fakes.TempDownloadsFolder
import dev.youdroid.mobideck.desktop.server.files.DownloadsFolder
import dev.youdroid.mobideck.desktop.server.files.RevealResult
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import dev.youdroid.mobideck.protocol.relay.ClipKind
import dev.youdroid.mobideck.protocol.relay.Mdx1
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.protocol.relay.WirePeer
import dev.youdroid.mobideck.protocol.relay.XferFile
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Ports desktop-companion/src/relay/service.test.ts, plus the window's side (RelayApi). */
class RelayEndpointTest {
    private val self = "a0000000-0000-4000-8000-00000000000a"
    private val b = WirePeer("b0000000-0000-4000-8000-00000000000b", "B")
    private val c = WirePeer("c0000000-0000-4000-8000-00000000000c", "C")
    private val id = "0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b"

    private class Setup(
        val relay: RelayEndpoint,
        val link: RecordingPhoneRelayLink,
        val clipboard: FakeClipboard,
        val dir: Path,
        val notifier: RecordingNotifier,
        val store: InMemorySettingsStore,
        val reveal: RecordingReveal,
    )

    private fun RelayTestRig.setup(
        picker: ScriptedFilePicker? = null,
        clipboard: FakeClipboard = FakeClipboard(),
        store: InMemorySettingsStore = InMemorySettingsStore(),
        wrap: (FakeClipboard) -> Clipboard = { it },
        downloads: (Path) -> DownloadsFolder = ::TempDownloadsFolder,
    ): Setup {
        val dir = tempDir("mobideck-relay-svc-")
        val notifier = RecordingNotifier()
        val reveal = RecordingReveal()
        var n = 0
        val relay = RelayEndpoint(
            platform = Platform.Mac,
            settingsStore = store,
            downloads = downloads(dir.resolve("dl")),
            clipboard = wrap(clipboard),
            filePicker = picker,
            revealer = reveal,
            notifier = notifier,
            clock = FakeClock(),
            scope = scope,
            serial = serial,
            timers = timers,
            randomId = { "0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a%02d".format(n++) },
        )
        relay.open(self)
        val link = RecordingPhoneRelayLink()
        relay.attach(link)
        return Setup(relay, link, clipboard, dir, notifier, store, reveal)
    }

    private suspend fun Setup.peers(vararg peers: WirePeer) {
        relay.onMessage(link, RelayMessage.Peers(peers.toList()))
        settle()
    }

    private fun failed(outcome: RelayOutcome): String = (outcome as RelayOutcome.Failed).message

    @Test
    fun `other needs exactly one peer - a named peer must be connected - never this computer`() = RelayTestRig().run {
        val s = setup()
        s.clipboard.copy("hi")
        val other = RelayAction.SendClipboard(RelayTarget.Other)
        assertTrue("No other computer" in failed(s.relay.runAction(other, s.link)))
        s.peers(b, c, WirePeer(self, "me"))
        assertEquals(listOf(PeerView(b.id, "B"), PeerView(c.id, "C")), s.relay.peers.value, "this computer is never its own peer")
        assertTrue("several computers" in failed(s.relay.runAction(other, s.link)))
        assertTrue("not connected" in failed(s.relay.runAction(RelayAction.SendClipboard(RelayTarget.of("d0000000-0000-4000-8000-00000000000d")), s.link)))
        assertTrue("this computer" in failed(s.relay.runAction(RelayAction.SendClipboard(RelayTarget.of(self)), s.link)))
        val ok = s.relay.runAction(RelayAction.SendClipboard(RelayTarget.of(c.id)), s.link)
        assertEquals(RelayOutcome.Ok("Sending the clipboard to C", (ok as RelayOutcome.Ok).transferId), ok)
        assertEquals(c.id, s.link.last<RelayMessage.XferOfferOut>()?.to)
        s.peers(b)
        assertTrue(s.relay.runAction(other, s.link) is RelayOutcome.Ok)
    }

    @Test
    fun `sendFiles - headless answers that it needs the app - the app opens the picker and answers at once`() = RelayTestRig().run {
        val cli = setup()
        cli.peers(b)
        assertEquals(RelayOutcome.Failed("Sending files needs the MobiDeck app on this computer."), cli.relay.runAction(RelayAction.SendFiles(RelayTarget.Other), cli.link))

        val dir = tempDir()
        val file = dir.resolve("a.txt")
        Files.writeString(file, "abc")
        val picker = ScriptedFilePicker(listOf(file))
        val app = setup(picker = picker)
        app.peers(b)
        assertEquals(RelayOutcome.Ok("Choose what to send to B on the computer"), app.relay.runAction(RelayAction.SendFiles(RelayTarget.Other), app.link))
        until { app.link.last<RelayMessage.XferOfferOut>() != null }
        assertEquals(1, picker.requests.size)
        assertEquals("Send to B", picker.requests[0].title)
        assertEquals(listOf(XferFile("a.txt", 3)), app.link.last<RelayMessage.XferOfferOut>()?.files)
    }

    @Test
    fun `a cancelled picker sends nothing`() = RelayTestRig().run {
        val picker = ScriptedFilePicker(null)
        val s = setup(picker = picker)
        s.peers(b)
        assertTrue(s.relay.runAction(RelayAction.SendFiles(RelayTarget.Other), s.link) is RelayOutcome.Ok)
        until { picker.requests.size == 1 }
        settle()
        assertTrue(s.link.ofType<RelayMessage.XferOfferOut>().isEmpty())
    }

    @Test
    fun `clipRequest failures answer xferCancel with the requestId - unsupported content is UNSUPPORTED`() = RelayTestRig().run {
        var unsupported = false
        val s = setup(wrap = { fake -> object : Clipboard by fake {
            override suspend fun read(): ClipContent = if (unsupported) ClipContent.Unsupported else fake.read()
        } })
        s.peers(b)
        s.relay.onMessage(s.link, RelayMessage.ClipRequest("r1", b.id))
        until { s.link.last<RelayMessage.XferCancel>() != null }
        val first = s.link.last<RelayMessage.XferCancel>()!!
        assertEquals(RelayWire.EMPTY_CLIPBOARD to "r1", first.reason to first.requestId)
        unsupported = true
        s.relay.onMessage(s.link, RelayMessage.ClipRequest("r2", b.id))
        until { s.link.last<RelayMessage.XferCancel>()?.requestId == "r2" }
        assertEquals(RelayWire.UNSUPPORTED, s.link.last<RelayMessage.XferCancel>()?.reason)
        unsupported = false
        s.clipboard.copyFiles(Path.of("/tmp/x"))
        s.relay.onMessage(s.link, RelayMessage.ClipRequest("r3", b.id))
        until { s.link.last<RelayMessage.XferCancel>()?.requestId == "r3" }
        assertEquals(RelayWire.UNSUPPORTED, s.link.last<RelayMessage.XferCancel>()?.reason)
    }

    @Test
    fun `a clipRequest sends the clipboard with its requestId - an image too`() = RelayTestRig().run {
        val s = setup()
        s.peers(b)
        s.clipboard.copyImage(byteArrayOf(1, 2, 3))
        s.relay.onMessage(s.link, RelayMessage.ClipRequest("r9", b.id))
        until { s.link.last<RelayMessage.XferOfferOut>() != null }
        val offer = s.link.last<RelayMessage.XferOfferOut>()!!
        assertEquals("r9", offer.requestId)
        assertEquals(XferPurpose.Clipboard, offer.purpose)
        assertEquals(listOf(XferFile(RelayWire.CLIP_IMAGE_NAME, 3)), offer.files)
    }

    @Test
    fun `no clipboard here - UNSUPPORTED`() = RelayTestRig().run {
        val dir = tempDir()
        val relay = RelayEndpoint(Platform.Mac, InMemorySettingsStore(), TempDownloadsFolder(dir), NoClipboard, scope = scope, serial = serial, timers = timers)
        relay.open(self)
        val link = RecordingPhoneRelayLink()
        relay.attach(link)
        relay.onMessage(link, RelayMessage.Peers(listOf(b)))
        settle()
        val outcome = relay.runAction(RelayAction.SendClipboard(RelayTarget.Other), link)
        assertEquals(RelayWire.UNSUPPORTED, (outcome as RelayOutcome.Failed).reason)
    }

    @Test
    fun `an xferAccept for an unknown transfer is answered with xferCancel ERROR`() = RelayTestRig().run {
        val s = setup()
        s.relay.onMessage(s.link, RelayMessage.XferAccept(id, emptyList()))
        until { s.link.last<RelayMessage.XferCancel>() != null }
        assertEquals(RelayMessage.XferCancel(id, RelayWire.ERROR), s.link.last<RelayMessage.XferCancel>())
    }

    @Test
    fun `binary frames for unknown or finished transfers are dropped - a broken frame of an active one cancels it`() = RelayTestRig().run {
        val s = setup()
        s.relay.onFrame(s.link, Mdx1.encode(id, 0, 0, "x".encodeToByteArray()))
        settle()
        assertEquals(0, s.link.sent.size)
        s.relay.onMessage(s.link, RelayMessage.XferOfferIn(id, b, XferPurpose.Files, listOf(XferFile("a", 2)), 2))
        until { s.link.last<RelayMessage.XferAccept>() != null }
        val header = Mdx1.encode(id, 0, 0, "x".encodeToByteArray()).copyOfRange(0, RelayWire.HEADER_BYTES)
        s.relay.onFrame(s.link, header) // no payload
        until { s.link.last<RelayMessage.XferCancel>() != null }
        until { s.relay.transfers.value.firstOrNull()?.state == TransferState.Cancelled }
    }

    @Test
    fun `a duplicate offer while receiving re-accepts - after done it repeats xferDone`() = RelayTestRig().run {
        val s = setup()
        val offer = RelayMessage.XferOfferIn(id, b, XferPurpose.Files, listOf(XferFile("a.txt", 2)), 2)
        s.relay.onMessage(s.link, offer)
        until { s.link.ofType<RelayMessage.XferAccept>().size == 1 }
        val other = RecordingPhoneRelayLink()
        s.relay.attach(other)
        s.relay.onMessage(other, offer)
        until { other.ofType<RelayMessage.XferAccept>().size == 1 }
        s.relay.onFrame(other, Mdx1.encode(id, 0, 0, "hi".encodeToByteArray()))
        s.relay.onMessage(other, RelayMessage.XferEnd(id, listOf("8f434346648f6b96df89dda901c5176b10a6d83961dd3c1ac88b59b2dc327aa4")))
        until { s.relay.transfers.value.firstOrNull()?.state == TransferState.Done }
        s.relay.onMessage(s.link, offer)
        until { s.link.last<RelayMessage.XferDone>() != null }
        assertEquals(RelayMessage.XferDone.Saved(id, "a.txt"), s.link.last<RelayMessage.XferDone>())
        // The same id with different files is an error, not a resume.
        s.relay.onMessage(s.link, offer.copy(files = listOf(XferFile("b.txt", 2))))
        until { s.link.last<RelayMessage.XferCancel>() != null }
        assertEquals(RelayMessage.XferCancel(id, RelayWire.ERROR), s.link.last<RelayMessage.XferCancel>())
        // The window sees the received file and can show it.
        val view = s.relay.transfers.value.single()
        assertEquals(TransferDirection.Receive to "a.txt", view.direction to view.name)
        assertTrue(view.canReveal)
        assertEquals(RevealResult.Revealed, s.relay.reveal(id))
        assertEquals(listOf(s.dir.resolve("dl").resolve("a.txt")), s.reveal.revealed)
    }

    @Test
    fun `an xferCancel while the offer is still being checked - never accepted, nothing created`() = RelayTestRig().run {
        val checking = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val s = setup(
            downloads = { root ->
                object : DownloadsFolder by TempDownloadsFolder(root) {
                    override fun freeBytes(path: Path): Long {
                        checking.countDown()
                        release.await()
                        return Long.MAX_VALUE / 4
                    }
                }
            },
        )
        s.relay.onMessage(s.link, RelayMessage.XferOfferIn(id, b, XferPurpose.Files, listOf(XferFile("a.txt", 2)), 2))
        until { checking.count == 0L }
        s.relay.onMessage(s.link, RelayMessage.XferCancel(id, RelayWire.CANCELLED))
        settle()
        release.countDown()
        settle()
        delay(50)
        assertTrue(s.link.ofType<RelayMessage.XferAccept>().isEmpty(), "a cancelled offer is never accepted")
        assertEquals(emptyList(), s.relay.transfers.value)
        assertFalse(Files.exists(partialDirOf(s.dir.resolve("dl"), id)))
    }

    @Test
    fun `finished transfers past the kept fifty are disposed - their work queues end`() = RelayTestRig().run {
        val s = setup()
        val job = scope.coroutineContext[kotlinx.coroutines.Job]!!
        val text = "hi".encodeToByteArray()
        repeat(70) { n ->
            val tid = "0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f%04x".format(n)
            s.relay.onMessage(s.link, RelayMessage.XferOfferIn(tid, b, XferPurpose.Clipboard, listOf(XferFile("clipboard.txt", 2)), 2, ClipKind.Text))
            until { s.link.ofType<RelayMessage.XferAccept>().any { it.id == tid } }
            s.relay.onFrame(s.link, Mdx1.encode(tid, 0, 0, text))
            s.relay.onMessage(s.link, RelayMessage.XferEnd(tid, listOf(sha(text))))
            until { s.link.ofType<RelayMessage.XferDone>().any { it.id == tid } }
        }
        until(5_000, "pruned queues to end") { job.children.count { it.isActive } <= RelayEndpoint.MAX_KEPT_FINISHED + 2 }
        assertTrue(s.relay.transfers.value.size <= RelayEndpoint.MAX_KEPT_FINISHED + 1)
    }

    @Test
    fun `messages from a link that is not attached are ignored - detach forgets its peers`() = RelayTestRig().run {
        val s = setup()
        val stranger = RecordingPhoneRelayLink()
        s.relay.onMessage(stranger, RelayMessage.Peers(listOf(b)))
        settle()
        assertEquals(emptyList(), s.relay.peers.value)
        s.peers(b)
        assertEquals(1, s.relay.peers.value.size)
        s.relay.detach(s.link)
        settle()
        assertEquals(emptyList(), s.relay.peers.value)
    }

    @Test
    fun `receiving turned off in settings json refuses with DISABLED`() = RelayTestRig().run {
        val store = InMemorySettingsStore(JsonDocument.Present(Json.parseToJsonElement("""{"relay":{"receiveFiles":false}}""").jsonObject))
        val s = setup(store = store)
        s.relay.onMessage(s.link, RelayMessage.XferOfferIn(id, b, XferPurpose.Files, listOf(XferFile("a", 2)), 2))
        until { s.link.last<RelayMessage.XferCancel>() != null }
        assertEquals(RelayWire.DISABLED, s.link.last<RelayMessage.XferCancel>()?.reason)
        assertFalse(s.relay.receiveSettings.value.receiveFiles)
    }

    @Test
    fun `the window sends paths and the clipboard and cancels a running transfer`() = RelayTestRig().run {
        val s = setup()
        s.peers(b)
        val dir = tempDir()
        Files.writeString(dir.resolve("x.txt"), "x")
        Files.writeString(dir.resolve(".DS_Store"), "junk")
        val sent = s.relay.sendPaths(listOf(dir.resolve("x.txt"), dir.resolve(".DS_Store")), RelayTarget.Other)
        assertTrue(sent is RelayOutcome.Ok && sent.message == "Sending to B", sent.toString())
        until { s.relay.transfers.value.size == 1 }
        val view = s.relay.transfers.value.single()
        assertEquals(TransferDirection.Send to "x.txt", view.direction to view.name)
        assertEquals(TransferState.Waiting, view.state)
        assertTrue(s.relay.cancel(view.id))
        until { s.relay.transfers.value.single().state == TransferState.Cancelled }
        assertEquals(RelayMessage.XferCancel(view.id, RelayWire.CANCELLED), s.link.last<RelayMessage.XferCancel>())
        assertFalse(s.relay.cancel(view.id), "already finished")

        assertEquals(RelayOutcome.Failed("Nothing to send.", null), s.relay.sendPaths(listOf(tempDir()), RelayTarget.Other))
        s.clipboard.copy("hello")
        assertEquals("Sending the clipboard to B", (s.relay.sendClipboard(RelayTarget.Other) as RelayOutcome.Ok).message)
    }

    @Test
    fun `receive settings are written to settings json keeping unknown keys - bad folders and broken files refused`() = RelayTestRig().run {
        val store = InMemorySettingsStore(JsonDocument.Present(Json.parseToJsonElement("""{"future":1,"relay":{"x":true}}""").jsonObject))
        val s = setup(store = store)
        // An absolute folder in the host's own spelling: the Windows build stores and shows a drive path.
        val folder = if (Platform.current() == Platform.Windows) "D:\\Data\\In" else "/Volumes/Data/In"
        val next = RelaySettings(receiveFiles = false, receiveClipboard = true, downloadDir = folder)
        assertEquals(SettingsResult.Saved, s.relay.setReceiveSettings(next))
        val written = (store.document as JsonDocument.Present).json
        assertEquals(1, written["future"]!!.jsonPrimitive.content.toInt())
        val relayJson = written["relay"] as JsonObject
        assertFalse(relayJson["receiveFiles"]!!.jsonPrimitive.boolean)
        assertEquals(folder, relayJson["downloadDir"]!!.jsonPrimitive.content)
        assertEquals(next, s.relay.receiveSettings.value)
        assertEquals(folder, s.relay.downloadFolder(next))
        assertEquals(s.dir.resolve("dl").toString(), s.relay.downloadFolder(RelaySettings()))

        assertTrue(s.relay.setReceiveSettings(next.copy(downloadDir = "relative/dir")) is SettingsResult.Failed)
        store.document = JsonDocument.Present(Json.parseToJsonElement("""{"relay":{"receiveFiles":"yes"}}""").jsonObject)
        assertTrue(s.relay.setReceiveSettings(next) is SettingsResult.Failed)
    }

    @Test
    fun `close ends everything - nothing is accepted until open again`() = RelayTestRig().run {
        val s = setup()
        s.peers(b)
        s.clipboard.copy("x")
        s.relay.sendClipboard(RelayTarget.Other)
        settle()
        s.relay.close()
        settle()
        assertEquals(emptyList(), s.relay.peers.value)
        assertEquals(emptyList(), s.relay.transfers.value)
        s.relay.attach(s.link)
        s.relay.onMessage(s.link, RelayMessage.Peers(listOf(b)))
        settle()
        assertEquals(emptyList(), s.relay.peers.value)
        s.relay.open(self)
        s.relay.attach(s.link)
        s.peers(b)
        assertEquals(1, s.relay.peers.value.size)
    }

    @Test
    fun `display names never show clipboard contents`() {
        assertEquals("report.pdf", RelayEndpoint.displayName(XferPurpose.Files, listOf("report.pdf")))
        assertEquals("Photos (3 files)", RelayEndpoint.displayName(XferPurpose.Files, listOf("Photos/a", "Photos/b", "Photos/c/d")))
        assertEquals("2 files", RelayEndpoint.displayName(XferPurpose.Files, listOf("a", "b")))
        assertEquals("Clipboard (text)", RelayEndpoint.displayName(XferPurpose.Clipboard, listOf(RelayWire.CLIP_TEXT_NAME)))
        assertEquals("Clipboard (image)", RelayEndpoint.displayName(XferPurpose.Clipboard, listOf(RelayWire.CLIP_IMAGE_NAME)))
    }
}
