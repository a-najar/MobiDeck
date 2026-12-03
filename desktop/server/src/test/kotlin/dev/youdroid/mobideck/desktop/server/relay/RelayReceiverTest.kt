package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.clipboard.ClipContent
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardWrite
import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import dev.youdroid.mobideck.desktop.server.fakes.RecordingPhoneRelayLink
import dev.youdroid.mobideck.protocol.relay.ClipKind
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.protocol.relay.ResumeOffset
import dev.youdroid.mobideck.protocol.relay.WirePeer
import dev.youdroid.mobideck.protocol.relay.XferFile
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.launch

/** Ports desktop-companion/src/relay/receiver.test.ts: the real file system in temp folders; free space and the clock injected. */
class RelayReceiverTest {
    private val id = "0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b"
    private val from = WirePeer("b1d0c0de-0000-4000-8000-000000000001", "MacBook Pro")
    private val at = LocalDateTime.of(2026, 12, 2, 14, 30)

    private fun offerOf(vararg files: Pair<String, ByteArray>, purpose: XferPurpose = XferPurpose.Files, clip: ClipKind? = null) =
        RelayMessage.XferOfferIn(id, from, purpose, files.map { XferFile(it.first, it.second.size.toLong()) }, files.sumOf { it.second.size.toLong() }, clip)

    private class Setup(val downloadDir: Path, val link: RecordingPhoneRelayLink, val notifier: RecordingNotifier, val receiver: RelayReceiver)

    private fun RelayTestRig.setup(
        offer: RelayMessage.XferOfferIn,
        downloadDir: Path = tempDir("mobideck-recv-").resolve("MobiDeck"),
        clipboard: FakeClipboard? = null,
        platform: Platform = Platform.Mac,
        fs: RelayFs = NioRelayFs,
    ): Setup {
        val link = RecordingPhoneRelayLink()
        val notifier = RecordingNotifier()
        val receiver = RelayReceiver(offer, link, env(fs = fs), downloadDir, platform, clipboard, notifier) { at }
        return Setup(downloadDir, link, notifier, receiver)
    }

    /** Sends a file in chunks of [size] from [from]. */
    private fun send(receiver: RelayReceiver, link: RecordingPhoneRelayLink, index: Int, file: ByteArray, from: Int = 0, size: Int = 256 * 1024) {
        var offset = from
        while (offset < file.size) {
            receiver.onChunk(link, RelayChunk.of(id, index.toLong(), offset.toLong(), file.copyOfRange(offset, minOf(file.size, offset + size))))
            offset += size
        }
    }

    private fun settings(dir: Path, files: Boolean = true, clipboard: Boolean = true) = ReceiveSettings(files, clipboard, dir)

    private fun check(offer: RelayMessage.XferOfferIn, settings: ReceiveSettings, clipboard: FakeClipboard? = null, free: Long = 1L shl 40) =
        checkIncomingOffer(offer, settings, NioRelayFs, { free }, clipboard)

    private fun reasonOf(check: OfferCheck) = (check as? OfferCheck.Refused)?.reason

    // ---- checkIncomingOffer ----

    @Test
    fun `settings off - DISABLED (files and clipboard separately)`() = RelayTestRig().run {
        val dir = tempDir()
        val files = offerOf("a.txt" to bytes(5, 1))
        val clip = offerOf("clipboard.txt" to bytes(5, 1), purpose = XferPurpose.Clipboard, clip = ClipKind.Text)
        val clipboard = FakeClipboard()
        assertEquals(RelayWire.DISABLED, reasonOf(check(files, settings(dir, files = false))))
        assertEquals(OfferCheck.Ok, check(clip, settings(dir, files = false), clipboard))
        assertEquals(RelayWire.DISABLED, reasonOf(check(clip, settings(dir, clipboard = false), clipboard)))
        assertEquals(OfferCheck.Ok, check(files, settings(dir, clipboard = false)))
    }

    @Test
    fun `needs free space for total plus 64 MiB (NO_SPACE) via the injected statfs`() = RelayTestRig().run {
        val dir = tempDir().resolve("dl")
        val offer = offerOf("a.bin" to bytes(1000, 1))
        assertEquals(RelayWire.NO_SPACE, reasonOf(check(offer, settings(dir), free = 1000 + 64L * MiB - 1)))
        assertEquals(OfferCheck.Ok, check(offer, settings(dir), free = 1000 + 64L * MiB))
        assertTrue(Files.isDirectory(dir), "the download folder is created")
    }

    @Test
    fun `limits and paths - TOO_LARGE - BAD_PATH - clipboard shape size and support`() = RelayTestRig().run {
        val dir = tempDir()
        val base = offerOf()
        assertEquals(RelayWire.BAD_PATH, reasonOf(check(base.copy(files = listOf(XferFile("../x", 1)), total = 1), settings(dir))))
        val big = (1L shl 31) + 1
        assertEquals(RelayWire.TOO_LARGE, reasonOf(check(base.copy(files = listOf(XferFile("x", big)), total = big), settings(dir))))
        fun textClip(size: Long, path: String = "clipboard.txt") = base.copy(purpose = XferPurpose.Clipboard, clip = ClipKind.Text, files = listOf(XferFile(path, size)), total = size)
        assertEquals(RelayWire.TOO_LARGE, reasonOf(check(textClip(16L * MiB + 1), settings(dir), FakeClipboard())))
        assertEquals(RelayWire.BAD_PATH, reasonOf(check(textClip(10, "notes.txt"), settings(dir), FakeClipboard())))
        assertEquals(RelayWire.UNSUPPORTED, reasonOf(check(textClip(10), settings(dir))), "no clipboard adapter")
        val image = textClip(10, "clipboard.png").copy(clip = ClipKind.Image)
        assertEquals(OfferCheck.Ok, check(image, settings(dir), FakeClipboard()))
        assertEquals(RelayWire.ERROR, reasonOf(check(textClip(10).copy(total = 11), settings(dir), FakeClipboard())))
    }

    // ---- the receiver ----

    @Test
    fun `receives a folder - progress every MiB - verified - placed under computer and date - partials gone`() = RelayTestRig().run {
        val a = bytes(2 * MiB + 17, 1)
        val b = bytes(300, 2)
        val s = setup(offerOf("Trip/a.bin" to a, "Trip/sub/b.txt" to b))
        s.receiver.begin()
        assertEquals(RelayMessage.XferAccept(id, listOf(ResumeOffset(0, 0), ResumeOffset(1, 0))), s.link.sent[0])
        send(s.receiver, s.link, 0, a)
        send(s.receiver, s.link, 1, b)
        until { s.receiver.received == (a.size + b.size).toLong() }
        assertEquals(listOf(MiB.toLong(), 2L * MiB, (a.size + b.size).toLong()), s.link.ofType<RelayMessage.XferProgress>().map { it.received }, "at least every MiB, and at the end")
        s.receiver.onEnd(s.link, listOf(sha(a), sha(b)))
        until { s.receiver.state == ReceiverState.Done }
        val folder = "MacBook Pro 2026-12-02 14.30"
        assertEquals(RelayMessage.XferDone.Saved(id, folder), s.link.last<RelayMessage.XferDone>())
        assertContentEquals(a, Files.readAllBytes(s.downloadDir.resolve(folder).resolve("Trip/a.bin")))
        assertContentEquals(b, Files.readAllBytes(s.downloadDir.resolve(folder).resolve("Trip/sub/b.txt")))
        assertFalse(Files.exists(partialDirOf(s.downloadDir, id)))
        assertEquals(listOf(RelayNotice("MobiDeck", "2 files from MacBook Pro")), s.notifier.notices)
        assertEquals(s.downloadDir.resolve(folder), s.receiver.savedPath)
        assertEquals("Received", s.receiver.status())
    }

    @Test
    fun `never overwrites - a single file gets (2) (3) before the extension`() = RelayTestRig().run {
        val file = bytes(10, 3)
        val downloadDir = tempDir().resolve("MobiDeck")
        Files.createDirectories(downloadDir)
        Files.writeString(downloadDir.resolve("report.pdf"), "old")
        Files.writeString(downloadDir.resolve("report (2).pdf"), "older")
        val s = setup(offerOf("report.pdf" to file), downloadDir)
        s.receiver.begin()
        send(s.receiver, s.link, 0, file)
        s.receiver.onEnd(s.link, listOf(sha(file)))
        until { s.receiver.state == ReceiverState.Done }
        assertEquals("report (3).pdf", s.receiver.saved)
        assertEquals("old", Files.readString(downloadDir.resolve("report.pdf")))
        assertContentEquals(file, Files.readAllBytes(downloadDir.resolve("report (3).pdf")))
    }

    @Test
    fun `a folder that exists already gets (2) too`() = RelayTestRig().run {
        val downloadDir = tempDir().resolve("MobiDeck")
        Files.createDirectories(downloadDir.resolve("MacBook Pro 2026-12-02 14.30"))
        val x = bytes(5, 1)
        val s = setup(offerOf("d/x" to x), downloadDir)
        s.receiver.begin()
        send(s.receiver, s.link, 0, x)
        s.receiver.onEnd(s.link, listOf(sha(x)))
        until { s.receiver.state == ReceiverState.Done }
        assertEquals("MacBook Pro 2026-12-02 14.30 (2)", s.receiver.saved)
    }

    /** Answers "free" for every name in the download folder: the name was taken after the check. */
    private fun racingFs(downloadDir: Path): RelayFs = object : RelayFs by NioRelayFs {
        override fun stat(path: Path): FileInfo? =
            if (path.parent == downloadDir && !path.fileName.toString().startsWith(".")) null else NioRelayFs.stat(path)
    }

    @Test
    fun `a file name taken after the check is numbered - the verified file is never lost`() = RelayTestRig().run {
        val file = bytes(10, 3)
        val downloadDir = tempDir().resolve("MobiDeck")
        Files.createDirectories(downloadDir)
        Files.writeString(downloadDir.resolve("photo.jpg"), "other transfer")
        val s = setup(offerOf("photo.jpg" to file), downloadDir, fs = racingFs(downloadDir))
        s.receiver.begin()
        send(s.receiver, s.link, 0, file)
        s.receiver.onEnd(s.link, listOf(sha(file)))
        until { s.receiver.isFinished }
        assertEquals(ReceiverState.Done, s.receiver.state)
        assertEquals("photo (2).jpg", s.receiver.saved)
        assertEquals("other transfer", Files.readString(downloadDir.resolve("photo.jpg")))
        assertContentEquals(file, Files.readAllBytes(downloadDir.resolve("photo (2).jpg")))
    }

    @Test
    fun `a folder name taken after the check is numbered - two transfers are never merged`() = RelayTestRig().run {
        val downloadDir = tempDir().resolve("MobiDeck")
        Files.createDirectories(downloadDir.resolve("MacBook Pro 2026-12-02 14.30"))
        val x = bytes(5, 1)
        val s = setup(offerOf("d/x" to x), downloadDir, fs = racingFs(downloadDir))
        s.receiver.begin()
        send(s.receiver, s.link, 0, x)
        s.receiver.onEnd(s.link, listOf(sha(x)))
        until { s.receiver.isFinished }
        assertEquals("MacBook Pro 2026-12-02 14.30 (2)", s.receiver.saved)
        assertFalse(Files.exists(downloadDir.resolve("MacBook Pro 2026-12-02 14.30").resolve("d")))
    }

    /** Holds `mkdirs` of the partial folder (begin() preparing storage) until [release]. */
    private class GatedFs(private val partial: Path) : RelayFs by NioRelayFs {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)

        override fun mkdirs(path: Path) {
            if (path == partial && entered.count > 0) {
                entered.countDown()
                release.await()
            }
            NioRelayFs.mkdirs(path)
        }
    }

    @Test
    fun `cancelled while storage is prepared - never accepts and leaves no partial data`() = RelayTestRig().run {
        val downloadDir = tempDir().resolve("MobiDeck")
        val gate = GatedFs(partialDirOf(downloadDir, id))
        val s = setup(offerOf("a" to bytes(100, 1)), downloadDir, fs = gate)
        val begun = scope.launch(serial) { s.receiver.begin() }
        until { gate.entered.count == 0L }
        s.receiver.onCancel(RelayWire.CANCELLED)
        gate.release.countDown()
        begun.join()
        assertEquals(ReceiverState.Cancelled, s.receiver.state)
        assertTrue(s.link.ofType<RelayMessage.XferAccept>().isEmpty())
        until(2_000, "cleanup") { !Files.exists(partialDirOf(downloadDir, id)) }
    }

    @Test
    fun `a re-offer while storage is prepared waits for the real offsets - one accept, on the new link`() = RelayTestRig().run {
        val file = bytes(100, 1)
        val downloadDir = tempDir().resolve("MobiDeck")
        val offer = offerOf("a" to file)
        // 60 bytes already on disk from before a restart.
        val partial = partialDirOf(downloadDir, id)
        Files.createDirectories(partial)
        Files.writeString(partial.resolve("offer.json"), manifestOf(offer))
        Files.write(partial.resolve("0"), file.copyOfRange(0, 60))
        val gate = GatedFs(partial)
        val s = setup(offer, downloadDir, fs = gate)
        val begun = scope.launch(serial) { s.receiver.begin() }
        until { gate.entered.count == 0L }
        val again = RecordingPhoneRelayLink()
        s.receiver.reoffer(again)
        settle()
        assertTrue(again.ofType<RelayMessage.XferAccept>().isEmpty(), "no accept from 0 before the offsets are known")
        gate.release.countDown()
        begun.join()
        assertEquals(listOf(RelayMessage.XferAccept(id, listOf(ResumeOffset(0, 60)))), again.ofType<RelayMessage.XferAccept>())
        assertTrue(s.link.ofType<RelayMessage.XferAccept>().isEmpty())
    }

    @Test
    fun `hash mismatch - xferDone HASH_MISMATCH - partial data deleted - nothing placed`() = RelayTestRig().run {
        val file = bytes(1000, 4)
        val s = setup(offerOf("a.bin" to file))
        s.receiver.begin()
        send(s.receiver, s.link, 0, file)
        s.receiver.onEnd(s.link, listOf(sha("something else".encodeToByteArray())))
        until { s.receiver.state == ReceiverState.Failed }
        assertEquals(RelayMessage.XferDone.Failed(id, RelayWire.HASH_MISMATCH), s.link.last<RelayMessage.XferDone>())
        until(2_000, "partial cleanup") { !Files.exists(partialDirOf(s.downloadDir, id)) }
        assertEquals(emptyList(), s.downloadDir.toFile().list()!!.filter { it != PARTIAL_DIR })
        assertEquals(0, s.notifier.notices.size)
        assertEquals("The data arrived damaged", s.receiver.status())
    }

    @Test
    fun `resumes from partial data on disk (e g after a restart) and verifies the whole file`() = RelayTestRig().run {
        val file = bytes(700_000, 5)
        val offer = offerOf("big.bin" to file)
        val first = setup(offer)
        first.receiver.begin()
        send(first.receiver, first.link, 0, file.copyOfRange(0, 524_288))
        until { first.receiver.received == 524_288L }
        first.receiver.dispose() // the process "stops"
        settle()

        val second = setup(offer, first.downloadDir)
        second.receiver.begin()
        assertEquals(RelayMessage.XferAccept(id, listOf(ResumeOffset(0, 524_288))), second.link.sent[0])
        send(second.receiver, second.link, 0, file, from = 524_288)
        second.receiver.onEnd(second.link, listOf(sha(file)))
        until { second.receiver.state == ReceiverState.Done }
        assertContentEquals(file, Files.readAllBytes(first.downloadDir.resolve("big.bin")))
    }

    @Test
    fun `partial data from a different offer under the same id is discarded`() = RelayTestRig().run {
        val first = setup(offerOf("x.bin" to bytes(900, 1)))
        first.receiver.begin()
        send(first.receiver, first.link, 0, bytes(900, 1).copyOfRange(0, 500))
        until { first.receiver.received == 500L }
        first.receiver.dispose()
        settle()
        val second = setup(offerOf("x.bin" to bytes(1000, 6)), first.downloadDir)
        second.receiver.begin()
        assertEquals(RelayMessage.XferAccept(id, listOf(ResumeOffset(0, 0))), second.link.sent[0])
    }

    @Test
    fun `after a re-offer a resent chunk below what is held is skipped (not an error)`() = RelayTestRig().run {
        val file = bytes(600_000, 7)
        val s = setup(offerOf("f.bin" to file))
        s.receiver.begin()
        send(s.receiver, s.link, 0, file.copyOfRange(0, 300_000), size = 100_000)
        until { s.receiver.received == 300_000L }
        val next = RecordingPhoneRelayLink()
        s.receiver.reoffer(next)
        until { next.last<RelayMessage.XferAccept>() != null }
        assertEquals(listOf(ResumeOffset(0, 300_000)), next.last<RelayMessage.XferAccept>()?.resume)
        // An old chunk overlapping what is held (250k..350k), then the rest.
        s.receiver.onChunk(next, RelayChunk.of(id, 0, 250_000, file.copyOfRange(250_000, 350_000)))
        send(s.receiver, next, 0, file, from = 350_000, size = 100_000)
        s.receiver.onEnd(next, listOf(sha(file)))
        until { s.receiver.state == ReceiverState.Done }
    }

    @Test
    fun `a gap - an unknown index or a chunk past the declared size cancels with ERROR and cleans up`() = RelayTestRig().run {
        val bad = listOf(
            RelayChunk.of(id, 0, 10, ByteArray(5)), // gap
            RelayChunk.of(id, 3, 0, ByteArray(5)), // unknown index
            RelayChunk.of(id, 0, 0, ByteArray(101)), // past the size
        )
        for (chunk in bad) {
            val s = setup(offerOf("a" to bytes(100, 1)))
            s.receiver.begin()
            s.receiver.onChunk(s.link, chunk)
            until { s.receiver.state == ReceiverState.Failed }
            assertEquals(RelayMessage.XferCancel(id, RelayWire.ERROR), s.link.last<RelayMessage.XferCancel>())
            until(2_000, "cleanup") { !Files.exists(partialDirOf(s.downloadDir, id)) }
        }
    }

    @Test
    fun `a dropped link pauses - after the resume window PEER_GONE and the partial data is deleted`() = RelayTestRig().run {
        val s = setup(offerOf("a" to bytes(100, 1)))
        s.receiver.begin()
        s.receiver.onChunk(s.link, RelayChunk.of(id, 0, 0, bytes(100, 1).copyOfRange(0, 50)))
        until { s.receiver.received == 50L }
        s.receiver.linkLost(s.link)
        assertEquals(ReceiverState.Paused, s.receiver.state)
        timers.fire()
        until { s.receiver.state == ReceiverState.Failed }
        assertEquals(RelayWire.PEER_GONE, s.receiver.reason)
        until(2_000, "cleanup") { !Files.exists(partialDirOf(s.downloadDir, id)) }
        assertTrue(s.link.ofType<RelayMessage.XferCancel>().isEmpty(), "nobody to tell")
    }

    @Test
    fun `a cancel from the other side deletes the partial data`() = RelayTestRig().run {
        val s = setup(offerOf("a" to bytes(100, 1)))
        s.receiver.begin()
        s.receiver.onChunk(s.link, RelayChunk.of(id, 0, 0, bytes(100, 1).copyOfRange(0, 50)))
        s.receiver.onCancel(RelayWire.CANCELLED)
        assertEquals(ReceiverState.Cancelled, s.receiver.state)
        until(2_000, "cleanup") { !Files.exists(partialDirOf(s.downloadDir, id)) }
    }

    @Test
    fun `a cancel here tells the other side at once`() = RelayTestRig().run {
        val s = setup(offerOf("a" to bytes(100, 1)))
        s.receiver.begin()
        s.receiver.cancel()
        assertEquals(ReceiverState.Cancelled, s.receiver.state)
        assertEquals(RelayMessage.XferCancel(id, RelayWire.CANCELLED), s.link.last<RelayMessage.XferCancel>())
        until(2_000, "cleanup") { !Files.exists(partialDirOf(s.downloadDir, id)) }
    }

    @Test
    fun `clipboard text - written to the clipboard only after the hash checks out - never to disk`() = RelayTestRig().run {
        val text = "héllo → wörld ✓"
        val data = text.encodeToByteArray()
        val offer = offerOf("clipboard.txt" to data, purpose = XferPurpose.Clipboard, clip = ClipKind.Text)

        val badClipboard = FakeClipboard()
        val bad = setup(offer, clipboard = badClipboard)
        bad.receiver.begin()
        send(bad.receiver, bad.link, 0, data)
        bad.receiver.onEnd(bad.link, listOf(sha("x".encodeToByteArray())))
        until { bad.receiver.state == ReceiverState.Failed }
        assertEquals(emptyList(), badClipboard.writes)

        val clipboard = FakeClipboard()
        val s = setup(offer, clipboard = clipboard)
        s.receiver.begin()
        send(s.receiver, s.link, 0, data)
        until { s.receiver.received == data.size.toLong() }
        assertEquals(emptyList(), clipboard.writes, "nothing before xferEnd")
        s.receiver.onEnd(s.link, listOf(sha(data)))
        until { s.receiver.state == ReceiverState.Done }
        assertEquals(listOf<ClipContent>(ClipContent.Text(text)), clipboard.writes)
        assertEquals(RelayMessage.XferDone.Saved(id, "clipboard"), s.link.last<RelayMessage.XferDone>())
        assertFalse(Files.exists(s.downloadDir), "clipboard data never touches the disk")
        assertEquals(listOf(RelayNotice("MobiDeck", "Clipboard from MacBook Pro: paste with ⌘V")), s.notifier.notices)
        assertFalse("wörld" in s.notifier.notices.toString(), "no clipboard text in notifications")
    }

    @Test
    fun `clipboard image - must be a PNG`() = RelayTestRig().run {
        val notPng = "definitely not a png".encodeToByteArray()
        val clipboard = FakeClipboard()
        val s = setup(offerOf("clipboard.png" to notPng, purpose = XferPurpose.Clipboard, clip = ClipKind.Image), clipboard = clipboard)
        s.receiver.begin()
        send(s.receiver, s.link, 0, notPng)
        s.receiver.onEnd(s.link, listOf(sha(notPng)))
        until { s.receiver.state == ReceiverState.Failed }
        assertEquals(emptyList(), clipboard.writes)
        assertEquals(RelayMessage.XferDone.Failed(id, RelayWire.UNSUPPORTED), s.link.last<RelayMessage.XferDone>())
    }

    @Test
    fun `clipboard image - a PNG is written - an adapter that cannot write images answers UNSUPPORTED`() = RelayTestRig().run {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + bytes(40, 3)
        val offer = offerOf("clipboard.png" to png, purpose = XferPurpose.Clipboard, clip = ClipKind.Image)
        val clipboard = FakeClipboard()
        val s = setup(offer, clipboard = clipboard)
        s.receiver.begin()
        send(s.receiver, s.link, 0, png)
        s.receiver.onEnd(s.link, listOf(sha(png)))
        until { s.receiver.state == ReceiverState.Done }
        assertEquals(listOf<ClipContent>(ClipContent.Image(png)), clipboard.writes)

        val textOnly = FakeClipboard().apply { writeAnswer = ClipboardWrite.Unsupported }
        val t = setup(offer, clipboard = textOnly)
        t.receiver.begin()
        send(t.receiver, t.link, 0, png)
        t.receiver.onEnd(t.link, listOf(sha(png)))
        until { t.receiver.state == ReceiverState.Failed }
        assertEquals(RelayMessage.XferDone.Failed(id, RelayWire.UNSUPPORTED), t.link.last<RelayMessage.XferDone>())
    }

    @Test
    fun `clipboard text that is not UTF-8 fails with ERROR`() = RelayTestRig().run {
        val broken = byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x41)
        val clipboard = FakeClipboard()
        val s = setup(offerOf("clipboard.txt" to broken, purpose = XferPurpose.Clipboard, clip = ClipKind.Text), clipboard = clipboard)
        s.receiver.begin()
        send(s.receiver, s.link, 0, broken)
        s.receiver.onEnd(s.link, listOf(sha(broken)))
        until { s.receiver.state == ReceiverState.Failed }
        assertEquals(RelayWire.ERROR, s.receiver.reason)
        assertEquals(emptyList(), clipboard.writes)
    }

    @Test
    fun `Windows - names with characters Windows forbids are saved with underscores`() = RelayTestRig().run {
        val file = bytes(3, 1)
        val s = setup(offerOf("what?.txt" to file), platform = Platform.Windows)
        s.receiver.begin()
        send(s.receiver, s.link, 0, file)
        s.receiver.onEnd(s.link, listOf(sha(file)))
        until { s.receiver.state == ReceiverState.Done }
        assertEquals("what_.txt", s.receiver.saved)
        assertTrue(Files.exists(s.downloadDir.resolve("what_.txt")))
    }

    @Test
    fun `empty files never get a chunk and are still verified and placed`() = RelayTestRig().run {
        val s = setup(offerOf("d/empty" to ByteArray(0), "d/one" to bytes(1, 1)))
        s.receiver.begin()
        send(s.receiver, s.link, 1, bytes(1, 1))
        s.receiver.onEnd(s.link, listOf(sha(ByteArray(0)), sha(bytes(1, 1))))
        until { s.receiver.state == ReceiverState.Done }
        assertEquals(0L, Files.size(s.receiver.savedPath!!.resolve("d/empty")))
    }

    @Test
    fun `xferEnd before every byte arrived fails with ERROR`() = RelayTestRig().run {
        val file = bytes(100, 1)
        val s = setup(offerOf("a" to file))
        s.receiver.begin()
        send(s.receiver, s.link, 0, file.copyOfRange(0, 50))
        s.receiver.onEnd(s.link, listOf(sha(file)))
        until { s.receiver.state == ReceiverState.Failed }
        assertEquals(RelayMessage.XferDone.Failed(id, RelayWire.ERROR), s.link.last<RelayMessage.XferDone>())
    }

    // ---- cleanupPartials ----

    @Test
    fun `deletes partial transfers whose newest file is older than 24 h - keeps the rest`() = RelayTestRig().run {
        val downloadDir = tempDir()
        val old = downloadDir.resolve(".partial/old")
        val fresh = downloadDir.resolve(".partial/fresh")
        Files.createDirectories(old)
        Files.createDirectories(fresh)
        Files.writeString(old.resolve("0"), "x")
        Files.writeString(fresh.resolve("0"), "x")
        val now = System.currentTimeMillis()
        val twoDaysAgo = FileTime.fromMillis(now - 48 * 3600 * 1000L)
        Files.setLastModifiedTime(old.resolve("0"), twoDaysAgo)
        Files.setLastModifiedTime(old, twoDaysAgo)
        assertEquals(1, cleanupPartials(NioRelayFs, downloadDir, now))
        assertFalse(Files.exists(old))
        assertTrue(Files.exists(fresh))
        assertEquals(0, cleanupPartials(NioRelayFs, downloadDir.resolve("missing"), now))
    }
}
