package dev.youdroid.mobideck.desktop.server.apps

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The real filesystem for [AppDiscovery]: follows symlinks (/Applications/Safari.app links into a Cryptex). */
object FileDiscoveryFs : DiscoveryFs {
    override fun list(dir: String): List<DirEntry> = try {
        Files.list(Paths.get(dir)).use { entries ->
            entries.map { DirEntry(it.fileName.toString(), Files.isDirectory(it)) }.toList()
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }

    override fun read(path: String): ByteArray? = try {
        Files.readAllBytes(Paths.get(path))
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

/** `/usr/bin/plutil -convert json -o - <file>` with a 5 s timeout (argv only, never a shell). */
object PlutilPlistToJson : PlistToJson {
    private const val TIMEOUT_SECONDS = 5L
    private const val MAX_OUTPUT = 4 * 1024 * 1024

    override fun convert(path: String): String? = try {
        val process = ProcessBuilder("/usr/bin/plutil", "-convert", "json", "-o", "-", path)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        val output = process.inputStream.use { it.readNBytes(MAX_OUTPUT) }
        when {
            !process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS) -> null.also { process.destroyForcibly() }
            process.exitValue() == 0 -> String(output, Charsets.UTF_8)
            else -> null
        }
    } catch (_: IOException) {
        null
    }
}

/**
 * The app's installed-apps list for this computer (installed-apps.ts `discoverInstalledApps`): macOS
 * bundles, Windows Start Menu shortcuts (`%ProgramData%`, `%APPDATA%`), nothing elsewhere. Nothing
 * is scanned until the picker first asks; the scan runs on the IO dispatcher.
 */
fun systemInstalledApps(
    platform: Platform,
    homeDir: Path = Paths.get(System.getProperty("user.home")),
    env: (String) -> String? = System::getenv,
    fs: DiscoveryFs = FileDiscoveryFs,
    plistToJson: PlistToJson = PlutilPlistToJson,
): InstalledAppsCatalog = InstalledAppsCatalog {
    when (platform) {
        Platform.Mac -> AppDiscovery.discoverMacApps(fs, homeDir.toString(), plistToJson)
        Platform.Windows -> withContext(Dispatchers.IO) { AppDiscovery.discoverWindowsApps(fs, env("ProgramData"), env("APPDATA")) }
        Platform.Unsupported -> emptyList()
    }
}
