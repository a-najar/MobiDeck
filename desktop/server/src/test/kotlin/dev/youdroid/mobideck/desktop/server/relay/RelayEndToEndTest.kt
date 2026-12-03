package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.clipboard.ClipContent
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.CompanionStores
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import dev.youdroid.mobideck.desktop.server.fakes.FakeCommandBuilder
import dev.youdroid.mobideck.desktop.server.fakes.FakeDiscovery
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryServerIdentityStore
import dev.youdroid.mobideck.desktop.server.fakes.RecordingActionRunner
import dev.youdroid.mobideck.desktop.server.fakes.RecordingReveal
import dev.youdroid.mobideck.desktop.server.fakes.TempDownloadsFolder
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Ports desktop-companion/src/relay/e2e.test.ts: v1.6 end to end over real sockets. Two companions
 * (A, B) on ephemeral 127.0.0.1 ports with temp homes, and a fake phone ([FakeRouter]) connected to
 * both that routes everything. Fake clipboards only; files land in temp download folders.
 */
class RelayEndToEndTest {
    private val aId = "a0000000-0000-4000-8000-00000000000a"
    private val bId = "b0000000-0000-4000-8000-00000000000b"
    private val root: Path = Files.createTempDirectory("mobideck-e2e-")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val router = FakeRouter()
    private lateinit var a: Computer
    private lateinit var b: Computer

    private class Computer(val companion: DesktopCompanion, val clipboard: FakeClipboard, val log: List<String>, val downloads: Path, val reveal: RecordingReveal) {
        val relay: RelayApi get() = companion.relay

        fun notices(): List<String> = synchronized(log) { log.filter { it.startsWith("MobiDeck: ") } }
    }

    private fun recordingLogger(lines: MutableList<String>) = object : ServerLogger {
        override fun info(message: String) {
            lines += message
        }

        override fun warn(message: String) {
            lines += message
        }

        override fun error(message: String) {
            lines += message
        }
    }

    private suspend fun startComputer(serverId: String, serverName: String): Computer {
        val home = Files.createDirectories(root.resolve("home-$serverName".replace(' ', '-')))
        Files.writeString(
            home.resolve("profile.json"),
            """{"name":"E2E","columns":1,"rows":1,"pages":[{"id":"p","name":"P","keys":[{"id":"send-clip","slot":0,"label":"Send","action":{"type":"sendClipboard","to":"other"}}]}]}""",
        )
        val downloads = root.resolve("downloads-$serverName".replace(' ', '-')).resolve("MobiDeck")
        val clipboard = FakeClipboard()
        val log = Collections.synchronizedList(mutableListOf<String>())
        val reveal = RecordingReveal()
        val config = ServerConfig(port = java.net.ServerSocket(0).use { it.localPort }, home = home, host = "127.0.0.1")
        val files = CompanionStores.inHome(config)
        val companion = DesktopCompanion(
            config = config,
            edges = CompanionEdges(
                FakeCommandBuilder(),
                RecordingActionRunner(),
                FakeDiscovery(),
                platform = Platform.Mac,
                logger = recordingLogger(log),
                clipboard = clipboard,
                downloads = TempDownloadsFolder(downloads),
                reveal = reveal,
            ),
            stores = CompanionStores(InMemoryServerIdentityStore(ServerIdentity(serverId, serverName)), files.devices, files.settings, files.profile, files.decksHome),
            scope = scope,
            handshakeTimeoutMs = 2_000,
        )
        companion.start()
        assertIs<ServerStatus.Running>(companion.status.value)
        return Computer(companion, clipboard, log, downloads, reveal)
    }

    private fun data(size: Int, seed: Int) = ByteArray(size) { i -> ((i * 131 + seed * 17 + (i shr 9)) and 0xff).toByte() }

    /** A folder "Holiday" with 3 files (~4.3 MiB: more than one 4 MiB window, many 256 KiB chunks). */
    private fun makeFolder(): Pair<Path, Map<String, ByteArray>> {
        val source = Files.createTempDirectory(root, "src-")
        val files = mapOf(
            "Holiday/beach.jpg" to data(2 * MiB + 12_345, 1),
            "Holiday/notes/day 1.txt" to data(700_001, 2),
            "Holiday/video.mov" to data(MiB + MiB / 2 + 3, 3),
        )
        for ((rel, bytes) in files) {
            Files.createDirectories(source.resolve(rel).parent)
            Files.write(source.resolve(rel), bytes)
        }
        return source to files
    }

    private fun receivedFolder(computer: Computer, fromName: String): Path {
        val names = computer.downloads.toFile().list()!!.toList()
        val name = names.firstOrNull { it.startsWith("$fromName ") } ?: throw AssertionError("a \"$fromName <date>\" folder in $names")
        return computer.downloads.resolve(name)
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun RelayApi.first(): TransferView? = transfers.value.firstOrNull()

    @BeforeTest
    fun setUp() = runBlocking {
        a = startComputer(aId, "Computer A")
        b = startComputer(bId, "Computer B")
        router.pair((a.companion.status.value as ServerStatus.Running).port, a.companion.pairingCode.value!!)
        router.pair((b.companion.status.value as ServerStatus.Running).port, b.companion.pairingCode.value!!)
        router.sendPeers()
        until(5_000, "peers") { a.relay.peers.value.size == 1 && b.relay.peers.value.size == 1 }
    }

    @AfterTest
    fun tearDown() = runBlocking {
        router.close()
        a.companion.stop()
        b.companion.stop()
        scope.cancel()
        root.toFile().deleteRecursively()
        Unit
    }

    @Test
    fun `sends a 3-file folder from A to B - chunks - window - hashes - placement and notifications`() = runBlocking {
        assertEquals(listOf(PeerView(bId, "Computer B")), a.relay.peers.value)
        val (source, files) = makeFolder()
        val started = a.relay.sendPaths(listOf(source.resolve("Holiday")), RelayTarget.Computer(bId))
        assertTrue(started is RelayOutcome.Ok, started.toString())
        until(15_000, "A sees done") { a.relay.first()?.state == TransferState.Done }

        val folder = receivedFolder(b, "Computer A")
        for ((rel, bytes) in files) assertEquals(sha(bytes), sha(Files.readAllBytes(folder.resolve(rel))), rel)
        assertEquals(emptyList(), b.downloads.resolve(".partial").toFile().list()!!.toList(), "no partial data left")
        until(2_000, "B's notice") { b.notices().isNotEmpty() }
        assertEquals(listOf("MobiDeck: 3 files from Computer A"), b.notices())

        // What the phone saw: offer, accept, progress (at least 1 per MiB), end, done, all routed.
        val types = router.types()
        assertEquals("xferOffer", types[0])
        assertEquals("xferAccept", types[1])
        assertTrue(types.count { it == "xferProgress" } >= 4)
        assertTrue("xferEnd" in types)
        assertEquals("xferDone", types.last())
        assertTrue(router.forwardedBytes > 4L * MiB)
        val view = a.relay.first()!!
        assertEquals(TransferDirection.Send, view.direction)
        assertEquals("Holiday (3 files)", view.name)
        assertEquals(view.total, view.done)
        until { b.relay.first()?.state == TransferState.Done }
        assertEquals(TransferDirection.Receive, b.relay.first()!!.direction)
        assertTrue(b.relay.first()!!.canReveal)
        b.relay.reveal(b.relay.first()!!.id)
        assertEquals(listOf(folder), b.reveal.revealed)
    }

    @Test
    fun `copies the clipboard text from A to B on the phone's clipRequest and on a key press`() = runBlocking {
        a.clipboard.copy("Copy here, paste there ✂️")
        router.sendTo(aId, json("""{"type":"clipRequest","requestId":"req-1","to":"$bId"}"""))
        until(5_000, "B's clipboard") { b.clipboard.writes.size == 1 }
        assertEquals(listOf<ClipContent>(ClipContent.Text("Copy here, paste there ✂️")), b.clipboard.writes)
        val offer = synchronized(router.log) { router.log.first { it.second["type"]!!.jsonPrimitive.content == "xferOffer" }.second }
        assertEquals("clipboard", offer["purpose"]!!.jsonPrimitive.content)
        assertEquals("req-1", offer["requestId"]!!.jsonPrimitive.content)
        assertEquals(json("""{"kind":"text"}"""), offer["clip"])
        until(2_000, "B's notice") { b.notices().isNotEmpty() }
        assertEquals(listOf("MobiDeck: Clipboard from Computer A: paste with ⌘V"), b.notices())
        assertFalse(Files.exists(b.downloads), "clipboard data never touches B's disk")

        // The deck key "send clipboard to the other computer".
        a.clipboard.copy("second")
        router.sendTo(aId, json("""{"type":"press","keyId":"send-clip","requestId":"p1"}"""))
        val result = router.next(aId, "pressResult")
        assertEquals("true", result["ok"].toString(), result.toString())
        until(5_000, "second clipboard") { b.clipboard.writes.size == 2 }
        assertEquals(ClipContent.Text("second"), b.clipboard.writes[1])

        // An empty clipboard: the phone gets xferCancel EMPTY_CLIPBOARD with its requestId.
        a.clipboard.clear()
        router.sendTo(aId, json("""{"type":"clipRequest","requestId":"req-2","to":"$bId"}"""))
        until(5_000, "cancel") { synchronized(router.log) { router.log.any { it.second["requestId"]?.jsonPrimitive?.content == "req-2" } } }
        val cancel = synchronized(router.log) { router.log.first { it.second["requestId"]?.jsonPrimitive?.content == "req-2" }.second }
        assertEquals("EMPTY_CLIPBOARD", cancel["reason"]!!.jsonPrimitive.content)
    }

    @Test
    fun `receiving turned off on B - DISABLED reaches A`() = runBlocking {
        b.relay.setReceiveSettings(RelaySettings(receiveFiles = false, receiveClipboard = true))
        val source = Files.createTempDirectory(root, "src-")
        Files.writeString(source.resolve("x.txt"), "x")
        a.relay.sendPaths(listOf(source.resolve("x.txt")), RelayTarget.Computer(bId))
        until(5_000, "A sees the refusal") { a.relay.first()?.state == TransferState.Failed }
        assertTrue("turned off" in a.relay.first()!!.status, a.relay.first()!!.status)
    }

    @Test
    fun `resumes after the phone drops both connections mid-transfer`() = runBlocking {
        val (source, files) = makeFolder()
        var killed = false
        router.onChunk = { bytes ->
            if (!killed && bytes >= 2L * MiB) {
                killed = true
                router.kill()
            }
        }
        a.relay.sendPaths(listOf(source.resolve("Holiday")), RelayTarget.Computer(bId))
        until(10_000, "the kill") { killed }
        until(5_000, "both paused") { a.relay.first()?.state == TransferState.Paused && b.relay.first()?.state == TransferState.Paused }
        assertTrue(b.relay.first()!!.done > 0, "B holds partial data")

        router.onChunk = null
        val acceptsBefore = router.types().count { it == "xferAccept" }
        router.reconnect()
        until(15_000, "resumed transfer done") { a.relay.first()?.state == TransferState.Done }

        val accepts = synchronized(router.log) { router.log.filter { it.second["type"]!!.jsonPrimitive.content == "xferAccept" }.map { it.second } }
        assertEquals(acceptsBefore + 1, accepts.size, "one new xferAccept after the reconnect")
        val resume = accepts.last()["resume"]!!.jsonArray.map { it.jsonObject }
        assertTrue(resume.sumOf { it["offset"]!!.jsonPrimitive.long } > 0, "resumed from held offsets: $resume")
        assertTrue(resume.all { it["index"]!!.jsonPrimitive.int >= 0 })
        val folder = receivedFolder(b, "Computer A")
        for ((rel, bytes) in files) assertEquals(sha(bytes), sha(Files.readAllBytes(folder.resolve(rel))), rel)
        until { b.relay.first()?.state == TransferState.Done }
    }

    @Test
    fun `cancel from the sender reaches the receiver which deletes its partial data`() = runBlocking {
        val (source) = makeFolder()
        // The id comes from A's own transfer list, read on the router's thread: a plain local set
        // after sendPaths returns could be unset (or not yet visible) while the first MiB streams.
        router.onChunk = { bytes ->
            val current = a.relay.first()?.id
            if (bytes >= MiB && current != null && a.relay.cancel(current)) router.onChunk = null
        }
        val started = a.relay.sendPaths(listOf(source.resolve("Holiday")), RelayTarget.Computer(bId))
        assertTrue(started is RelayOutcome.Ok, started.toString())
        until(10_000, "B to finish") { b.relay.first()?.state?.isFinished == true }
        val ended = b.relay.first()!!
        assertEquals(TransferState.Cancelled, ended.state, "B: ${ended.status} (A: ${a.relay.first()?.state} ${a.relay.first()?.status})")
        until(5_000, "partials deleted") { b.downloads.resolve(".partial").toFile().list().orEmpty().isEmpty() }
        until { a.relay.first()?.state == TransferState.Cancelled }
    }
}
