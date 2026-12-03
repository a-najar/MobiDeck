package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.MacCommands
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.jxa
import dev.youdroid.mobideck.desktop.server.actions.osascript
import dev.youdroid.mobideck.desktop.server.actions.powershell
import dev.youdroid.mobideck.desktop.server.images.ImageLoader
import dev.youdroid.mobideck.desktop.server.images.ImageSource
import dev.youdroid.mobideck.desktop.server.images.checkKeyImage
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import oshi.SystemInfo

// The real OS readers behind live keys and toggles (live/system.ts). Battery, CPU and memory come
// from OSHI (no process spawned); now playing, unread mail and Zoom's meeting state run the
// reference's constant scripts (resources under mobideck/scripts/, kept byte-identical by
// desktop-companion/src/helper-scripts-sync.test.ts) with argv only: values such as the mail app
// travel in the environment, never in a script's source. Every script asks an app only when it is
// already running — none launches one. Only `systemEdges` calls this; tests use fakes.

/** Output of a short read-only command; [code] is -1 when it could not start or timed out. */
data class OutputResult(val code: Int, val stdout: String)

/** The one side-effect edge the script readers use (live/process.ts `OutputRunner`). */
fun interface OutputRunner {
    suspend fun run(command: Command): OutputResult
}

/** Runs [Command]s with `ProcessBuilder` (argv only), an 8 s timeout and at most 256 KiB of stdout. */
class ProcessOutputRunner(private val timeoutMs: Long = READ_TIMEOUT_MS) : OutputRunner {
    override suspend fun run(command: Command): OutputResult = runInterruptible(Dispatchers.IO) {
        val process = try {
            ProcessBuilder(listOf(command.file) + command.args)
                .apply { environment().putAll(command.env) }
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (_: IOException) {
            return@runInterruptible OutputResult(-1, "")
        }
        process.outputStream.close()
        var stdout = ""
        val reader = Thread {
            stdout = runCatching { process.inputStream.readNBytes(MAX_STDOUT_BYTES).toString(Charsets.UTF_8) }.getOrDefault("")
        }.apply { isDaemon = true; start() }
        try {
            if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                return@runInterruptible OutputResult(-1, "")
            }
            reader.join(READER_JOIN_MS)
            OutputResult(process.exitValue(), stdout)
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    companion object {
        const val READ_TIMEOUT_MS = 8_000L
        private const val MAX_STDOUT_BYTES = 256 * 1024
        private const val READER_JOIN_MS = 1_000L
    }
}

/** The reference scripts the readers run (see the file comment). */
object LiveScripts {
    val MAC_NOW_PLAYING_JXA: String by lazy { load("mac-now-playing.js") }
    val MAC_UNREAD_JXA: String by lazy { load("mac-unread-mail.js") }
    val MAC_ZOOM_MENU_JXA: String by lazy { load("mac-zoom-menu.js") }

    /** Writes the current Music track's artwork to MD_OUT; Music must already be running (checked first). */
    val MAC_MUSIC_ARTWORK: List<String> = MacCommands.ENV_PRELUDE + listOf(
        "set outPath to mdEnv(\"MD_OUT\")",
        "set musicApp to \"Music\"",
        "if application musicApp is running then",
        "using terms from application \"Music\"",
        "tell application musicApp to set artData to raw data of artwork 1 of current track",
        "end using terms from",
        "set outFile to open for access (POSIX file outPath) with write permission",
        "try",
        "write artData to outFile",
        "end try",
        "close access outFile",
        "end if",
    )

    /** Classic Outlook's inbox unread count through its running COM object (unread-mail.ts; untested on a real PC). */
    const val WINDOWS_OUTLOOK_UNREAD = "try { \$o = [Runtime.InteropServices.Marshal]::GetActiveObject('Outlook.Application') } catch { exit 0 }; " +
        "\$o.Session.GetDefaultFolder(6).UnReadItemCount"

    private fun load(name: String): String {
        val stream = requireNotNull(LiveScripts::class.java.getResourceAsStream("/mobideck/scripts/$name")) { "missing live script resource $name" }
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}

// ---- OSHI readers -------------------------------------------------------------------------------

/** CPU ticks of all cores (idle vs. total, like `os.cpus()` summed). */
class OshiCpuTimesReader(private val info: SystemInfo = SystemInfo()) : CpuTimesReader {
    override fun read(): CpuTimes {
        val ticks = info.hardware.processor.systemCpuLoadTicks
        val idle = ticks[oshi.hardware.CentralProcessor.TickType.IDLE.index].toDouble()
        return CpuTimes(idle = idle, total = ticks.sum().toDouble())
    }
}

/** Memory in use = total − available (on macOS, OSHI's available counts free + inactive pages). */
class OshiMemoryReader(private val info: SystemInfo = SystemInfo()) : MemoryReader {
    override suspend fun read(): MemoryReading? = withContext(Dispatchers.IO) {
        val memory = info.hardware.memory
        val total = memory.total
        if (total <= 0) null else MemoryReading(total = total, used = (total - memory.available).coerceIn(0, total))
    }
}

/** The first battery, or null on a computer without one. */
class OshiBatteryReader(private val info: SystemInfo = SystemInfo()) : BatteryReader {
    override suspend fun read(): BatteryReading? = withContext(Dispatchers.IO) {
        val battery = info.hardware.powerSources.firstOrNull() ?: return@withContext null
        val level = battery.remainingCapacityPercent
        if (!level.isFinite() || level < 0) return@withContext null
        BatteryReading(level = clamp01(level), pluggedIn = battery.isPowerOnLine, charging = battery.isCharging)
    }
}

// ---- script readers -----------------------------------------------------------------------------

/** Spotify / Music, macOS only (sources/now-playing.ts `systemNowPlaying`). */
class MacNowPlayingReader(
    private val run: OutputRunner,
    private val loader: ImageLoader,
    private val download: suspend (url: String, target: Path) -> Boolean = ::downloadArtwork,
) : NowPlayingReader {
    override suspend fun read(): NowPlaying? {
        val out = run.run(jxa(LiveScripts.MAC_NOW_PLAYING_JXA))
        return if (out.code == 0) parseNowPlaying(out.stdout) else null
    }

    override suspend fun artwork(track: NowPlaying): ByteArray? = when {
        track.app == "Music" -> toPng { path -> run.run(osascript(LiveScripts.MAC_MUSIC_ARTWORK, mapOf("MD_OUT" to path.toString()))).code == 0 }
        track.artworkUrl != null -> toPng { path -> download(track.artworkUrl, path) }
        else -> null
    }

    /** Writes the picture into a private temp dir, converts it with the key-image loader, always cleans up. */
    private suspend fun toPng(write: suspend (Path) -> Boolean): ByteArray? {
        val dir = withContext(Dispatchers.IO) { privateDir() }
        return try {
            val path = dir.resolve("artwork")
            if (!write(path)) return null
            loader.load(ImageSource.File(path.toString())).takeIf { checkKeyImage(it) == null }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            withContext(Dispatchers.IO) { dir.toFile().deleteRecursively() }
        }
    }

    companion object {
        private const val MAX_ARTWORK_DOWNLOAD = 2 * 1024 * 1024
        private val ARTWORK_TIMEOUT = Duration.ofSeconds(5)

        private fun privateDir(): Path = try {
            Files.createTempDirectory("mobideck-art-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        } catch (_: UnsupportedOperationException) {
            Files.createTempDirectory("mobideck-art-")
        }

        /** Spotify's CDN artwork, at most 2 MiB, 5 s; only URLs [isSpotifyArtworkUrl] accepted ever get here. */
        suspend fun downloadArtwork(url: String, target: Path): Boolean = runInterruptible(Dispatchers.IO) {
            if (!isSpotifyArtworkUrl(url)) return@runInterruptible false
            val client = HttpClient.newBuilder().connectTimeout(ARTWORK_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build()
            val request = HttpRequest.newBuilder(URI(url)).timeout(ARTWORK_TIMEOUT).GET().build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
            if (response.statusCode() !in 200..299) return@runInterruptible false
            val bytes = response.body().use { it.readNBytes(MAX_ARTWORK_DOWNLOAD + 1) }
            if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_DOWNLOAD) return@runInterruptible false
            Files.write(target, bytes)
            true
        }
    }
}

/** Mail / Outlook on macOS, classic Outlook on Windows; null elsewhere (sources/unread-mail.ts `systemUnreadMail`). */
fun systemUnreadMail(platform: Platform, run: OutputRunner): UnreadMailReader? = when (platform) {
    Platform.Mac -> UnreadMailReader { app ->
        val name = macMailApp(app) ?: return@UnreadMailReader null
        val out = run.run(jxa(LiveScripts.MAC_UNREAD_JXA, mapOf("MD_APP" to name)))
        if (out.code == 0) parseCount(out.stdout) else null
    }
    Platform.Windows -> UnreadMailReader { app ->
        if (!isWindowsOutlook(app)) return@UnreadMailReader null
        val out = run.run(powershell(LiveScripts.WINDOWS_OUTLOOK_UNREAD))
        if (out.code == 0) parseCount(out.stdout) else null
    }
    Platform.Unsupported -> null
}

/** Zoom's Meeting menu through System Events (needs Accessibility), macOS only (meeting.ts `systemMeetingState`). */
fun systemMeetingState(platform: Platform, run: OutputRunner): MeetingStateReader? {
    if (platform != Platform.Mac) return null
    return MeetingStateReader {
        val out = run.run(jxa(LiveScripts.MAC_ZOOM_MENU_JXA))
        if (out.code == 0) parseZoomMeetingMenu(out.stdout) else null
    }
}

/**
 * Every reader this computer has (live/system.ts `systemLiveDeps`). Nothing runs until a live key
 * on a deck a phone shows asks for it. OSHI is loaded lazily, on the first battery / CPU / memory read.
 */
fun systemLiveSources(
    platform: Platform,
    actions: ToggleActions,
    imageLoader: ImageLoader,
    home: Path = Path.of(System.getProperty("user.home")),
    run: OutputRunner = ProcessOutputRunner(),
): LiveSources {
    if (platform == Platform.Unsupported) return LiveSources.NONE
    val info = lazy { SystemInfo() }
    val cpu = lazy { OshiCpuTimesReader(info.value) }
    val memory = lazy { OshiMemoryReader(info.value) }
    val battery = lazy { OshiBatteryReader(info.value) }
    val meeting = systemMeetingState(platform, run)
    return LiveSources(
        cpuTimes = CpuTimesReader { cpu.value.read() },
        memory = MemoryReader { memory.value.read() },
        battery = BatteryReader { battery.value.read() },
        nowPlaying = if (platform == Platform.Mac) MacNowPlayingReader(run, imageLoader) else null,
        unreadMail = systemUnreadMail(platform, run),
        meeting = meeting,
        toggles = systemToggleBackends(platform, run, actions, home) + meetingToggleBackends(actions, meeting),
    )
}
