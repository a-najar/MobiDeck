package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.RecordingToggleActions
import dev.youdroid.mobideck.desktop.server.images.ImageLoader
import dev.youdroid.mobideck.desktop.server.images.ImageSource
import dev.youdroid.mobideck.desktop.server.images.encodeRgbaPng
import dev.youdroid.mobideck.protocol.WireKeyState
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume

/** A runner that records commands and answers from a script; nothing is spawned. */
class FakeOutputRunner(private val answer: (Command) -> OutputResult) : OutputRunner {
    val calls = mutableListOf<Command>()

    override suspend fun run(command: Command): OutputResult {
        calls += command
        return answer(command)
    }
}

/** Port of desktop-companion/src/live/sources.test.ts (the OSHI-backed readers replace pmset / vm_stat / os.cpus). */
class LiveSourcesTest {
    // ---- cpu ----

    @Test
    fun `cpu - the busy share since the previous sample (the first one since boot)`() {
        val samples = ArrayDeque(listOf(CpuTimes(900.0, 1000.0), CpuTimes(950.0, 1200.0), CpuTimes(950.0, 1200.0)))
        val sampler = CpuSampler { samples.removeFirst() }
        assertEquals(0.1, sampler.sample()!!, 1e-9)
        assertEquals(0.75, sampler.sample())
        assertNull(sampler.sample(), "no ticks elapsed")
        assertEquals(WireKeyState("k", caption = "37%", value = 0.374), cpuOverride("k", 0.374).state)
        assertEquals(WireKeyState("k", caption = "…"), cpuOverride("k", null).state)
    }

    @Test
    fun `cpu, memory and battery readers on this computer answer sane values`() = runBlocking<Unit> {
        // OSHI reads the real machine (read-only, no process); the values depend on it, the shape does not.
        val cpu = OshiCpuTimesReader().read()
        assertTrue(cpu.total >= cpu.idle && cpu.idle >= 0)
        val memory = assertNotNull(OshiMemoryReader().read())
        assertTrue(memory.total > 0 && memory.used in 0..memory.total)
        OshiBatteryReader().read()?.let { assertTrue(it.level in 0.0..1.0) }
    }

    // ---- memory ----

    @Test
    fun `memory override - percent and GB as caption, fraction as gauge`() {
        val gib = 1024L * 1024 * 1024
        assertEquals(WireKeyState("m", caption = "50% · 8.0 GB", value = 0.5), memoryOverride("m", MemoryReading(total = 16 * gib, used = 8 * gib)).state)
        assertEquals(WireKeyState("m", caption = "Not available"), memoryOverride("m", null).state)
        assertEquals(WireKeyState("m", caption = "Not available"), memoryOverride("m", MemoryReading(0, 0)).state)
    }

    // ---- battery ----

    @Test
    fun `battery override - level as caption and gauge, icon follows the power source`() {
        assertEquals(WireKeyState("b", caption = "84%", value = 0.84, icon = "battery"), batteryOverride("b", BatteryReading(0.84, pluggedIn = false, charging = false)).state)
        assertEquals(
            WireKeyState("b", caption = "40% · charging", value = 0.4, icon = "battery-charging"),
            batteryOverride("b", BatteryReading(0.4, pluggedIn = true, charging = true)).state,
        )
        assertEquals(WireKeyState("b", caption = "No battery"), batteryOverride("b", null).state)
    }

    // ---- clock ----

    private val at = LocalDateTime.of(2026, 12, 1, 14, 5, 9, 250_000_000) // Tue 1 Dec 2026, 14:05:09.250

    @Test
    fun `clock formats 24h and 12h, with or without seconds`() {
        assertEquals(ClockText("14:05", "Tue 1 Dec"), formatClock(at))
        assertEquals("2:05 PM", formatClock(at, ClockFormat.H12).time)
        assertEquals("14:05:09", formatClock(at, ClockFormat.H24, seconds = true).time)
        assertEquals("12:07 AM", formatClock(LocalDateTime.of(2026, 1, 4, 0, 7), ClockFormat.H12).time)
        assertEquals("Sun 4 Jan", formatClock(LocalDateTime.of(2026, 1, 4, 0, 7)).date)
        assertEquals(WireKeyState("c", label = "14:05", caption = "Tue 1 Dec"), clockOverride("c", at).state)
    }

    @Test
    fun `clock wakes on the next minute (or second)`() {
        assertEquals(50_750, msUntilNextTick(at, seconds = false))
        assertEquals(750, msUntilNextTick(at, seconds = true))
    }

    // ---- now playing ----

    @Test
    fun `now playing - parses the script's answer and trusts only Spotify CDN artwork URLs`() {
        assertNull(parseNowPlaying(""))
        assertNull(parseNowPlaying("{nope"))
        assertNull(parseNowPlaying("""{"app":"VLC","playing":true}"""))
        assertEquals(
            NowPlaying("Spotify", true, "Song", "Band", "https://i.scdn.co/image/ab67"),
            parseNowPlaying("""{"app":"Spotify","playing":true,"title":"Song","artist":"Band","artworkUrl":"https://i.scdn.co/image/ab67"}"""),
        )
        assertNull(parseNowPlaying("""{"app":"Spotify","playing":true,"title":"S","artist":"B","artworkUrl":"http://evil.example/x"}""")?.artworkUrl)
        assertTrue(isSpotifyArtworkUrl("https://mosaic.scdn.co/640/x"))
        assertFalse(isSpotifyArtworkUrl("https://scdn.co.evil.example/x"))
        assertFalse(isSpotifyArtworkUrl("file:///etc/passwd"))
        assertEquals(256, parseNowPlaying("""{"app":"Music","playing":false,"title":"${"t".repeat(300)}","artist":""}""")!!.title.length)
    }

    @Test
    fun `now playing reads with a script that never launches a player`() = runBlocking<Unit> {
        val runner = FakeOutputRunner { OutputResult(0, "") }
        val reader = MacNowPlayingReader(runner, ImageLoader.NONE)
        assertNull(reader.read())
        val script = runner.calls.single().args.joinToString(" ")
        assertTrue(Regex("\\.running\\(\\)").containsMatchIn(script))
        assertFalse(Regex("activate|launch|\\.play\\(").containsMatchIn(script))
        assertEquals("/usr/bin/osascript", runner.calls.single().file)
    }

    @Test
    fun `now playing artwork - Music writes into a private temp file, the key-image loader converts it, the file is removed`() = runBlocking<Unit> {
        val png = encodeRgbaPng(2, 2, ByteArray(16) { 0x40 })
        var written: Path? = null
        val runner = FakeOutputRunner { command ->
            val out = Path.of(command.env.getValue("MD_OUT"))
            Files.write(out, byteArrayOf(1, 2, 3))
            written = out
            OutputResult(0, "")
        }
        val loaded = mutableListOf<ImageSource>()
        val reader = MacNowPlayingReader(runner, { source -> loaded += source; png })
        assertContentEquals(png, reader.artwork(NowPlaying("Music", true, "A", "B")))
        assertEquals(ImageSource.File(written.toString()), loaded.single())
        assertFalse(Files.exists(written!!.parent), "the temp dir is cleaned up")
        assertTrue(runner.calls.single().args.none { it.contains(written.toString()) }, "the path travels in MD_OUT, not in the script")

        val noArt = MacNowPlayingReader(runner, { error("not called") }, download = { _, _ -> false })
        assertNull(noArt.artwork(NowPlaying("Spotify", true, "A", "B", "https://i.scdn.co/x")))
        assertNull(noArt.artwork(NowPlaying("Spotify", true, "A", "B")), "no URL: no picture")
        val tooBig = MacNowPlayingReader(runner, { encodeRgbaPng(300, 300, ByteArray(300 * 300 * 4)) })
        assertNull(tooBig.artwork(NowPlaying("Music", true, "A", "B")), "only servable key images")
    }

    @Test
    fun `now playing source builds overrides and fetches artwork once per track`() = runBlocking<Unit> {
        val art = "png-bytes".toByteArray()
        var track: NowPlaying? = NowPlaying("Music", true, "A", "B")
        var fetched = 0
        val source = NowPlayingSource(object : NowPlayingReader {
            override suspend fun read() = track

            override suspend fun artwork(track: NowPlaying): ByteArray {
                fetched++
                return art
            }
        })
        val first = source.tick("np", withArtwork = true)
        assertEquals("A", first.state.label)
        assertEquals("B", first.state.caption)
        assertEquals("music", first.state.icon)
        assertEquals(64, first.state.image?.length)
        assertContentEquals(art, first.imageBytes)
        source.tick("np", true)
        assertEquals(1, fetched, "same track: cached")
        track = track!!.copy(playing = false)
        val paused = source.tick("np", true)
        assertEquals("Paused · B", paused.state.caption)
        assertEquals("pause", paused.state.icon)
        assertEquals(1, fetched)
        assertNull(source.tick("np", false).state.image, "artwork off")
        track = null
        assertEquals(WireKeyState("np", caption = "Not playing"), source.tick("np", true).state)
        assertEquals(WireKeyState("np", caption = "Not available"), NowPlayingSource(null).tick("np", true).state)
        assertNotEquals(artworkKey(NowPlaying("Music", true, "A", "B")), artworkKey(NowPlaying("Music", true, "A", "C")))
    }

    // ---- unread mail ----

    @Test
    fun `unread mail maps known apps and parses counts`() {
        assertEquals("Mail", macMailApp(null))
        assertEquals("Microsoft Outlook", macMailApp("outlook"))
        assertNull(macMailApp("Thunderbird"))
        assertEquals(12, parseCount("12\n"))
        assertNull(parseCount(""))
        assertNull(parseCount("-1"))
    }

    @Test
    fun `unread mail asks only a known, running app and the name travels in the environment`() = runBlocking<Unit> {
        val runner = FakeOutputRunner { OutputResult(0, "7\n") }
        val read = assertNotNull(systemUnreadMail(Platform.Mac, runner))
        assertEquals(7, read.read(null))
        assertEquals(mapOf("MD_APP" to "Mail"), runner.calls[0].env)
        assertFalse(runner.calls[0].args.joinToString(" ").contains("Mail"))
        assertNull(read.read("Thunderbird"))
        assertEquals(1, runner.calls.size, "unknown app: nothing run")
        val windows = assertNotNull(systemUnreadMail(Platform.Windows, runner))
        assertNull(windows.read("Mail"), "Windows: Outlook only")
        assertEquals(7, windows.read("Outlook"))
        assertEquals("powershell.exe", runner.calls.last().file)
        assertNull(systemUnreadMail(Platform.Unsupported, runner))
    }

    @Test
    fun `unread mail override - badge and caption`() {
        assertEquals(WireKeyState("m", caption = "3 unread", badge = 3), unreadMailOverride("m", 3, true).state)
        assertEquals(WireKeyState("m", caption = "No unread", badge = 0), unreadMailOverride("m", 0, true).state)
        assertEquals(WireKeyState("m", caption = "Not running"), unreadMailOverride("m", null, true).state)
        assertEquals(WireKeyState("m", caption = "Not available"), unreadMailOverride("m", null, false).state)
    }

    // ---- the real edges ----

    @Test
    fun `the output runner captures stdout and reports a missing program as -1`() = runBlocking<Unit> {
        Assume.assumeTrue("runs POSIX tools (/bin/sh, /bin/sleep, ...): not on Windows", Platform.current() != Platform.Windows)
        val runner = ProcessOutputRunner()
        assertEquals(OutputResult(0, "hi\n"), runner.run(Command("/bin/echo", listOf("hi"))))
        assertEquals(OutputResult(0, "v\n"), runner.run(Command("/bin/sh", listOf("-c", "echo \"\$MD_X\""), mapOf("MD_X" to "v"))))
        assertEquals(-1, runner.run(Command("/no/such/program", emptyList())).code)
        assertEquals(-1, ProcessOutputRunner(timeoutMs = 100).run(Command("/bin/sleep", listOf("5"))).code, "timed out")
    }

    @Test
    fun `the system sources are wired per platform`() {
        val actions = RecordingToggleActions()
        val mac = systemLiveSources(Platform.Mac, actions, ImageLoader.NONE, run = FakeOutputRunner { OutputResult(1, "") })
        assertNotNull(mac.nowPlaying)
        assertNotNull(mac.unreadMail)
        assertNotNull(mac.meeting)
        assertEquals(ToggleBuiltinId.entries.toSet(), mac.toggles.keys)
        val windows = systemLiveSources(Platform.Windows, actions, ImageLoader.NONE, run = FakeOutputRunner { OutputResult(1, "") })
        assertNull(windows.nowPlaying)
        assertNull(windows.meeting)
        assertEquals(setOf(ToggleBuiltinId.Mute, ToggleBuiltinId.MeetingMute, ToggleBuiltinId.MeetingCamera, ToggleBuiltinId.MeetingHand), windows.toggles.keys)
        assertEquals(LiveSources.NONE, systemLiveSources(Platform.Unsupported, actions, ImageLoader.NONE))
    }

    @Test
    fun `the live scripts ship as resources`() {
        assertTrue(LiveScripts.MAC_NOW_PLAYING_JXA.contains("Application(name)"))
        assertTrue(LiveScripts.MAC_UNREAD_JXA.contains("MD_APP"))
        assertTrue(LiveScripts.MAC_ZOOM_MENU_JXA.contains("zoom.us"))
    }
}
