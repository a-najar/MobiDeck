package dev.youdroid.mobideck.desktop.server.apps

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.Assume

/** Port of desktop-companion/src/apps/installed-apps.test.ts. */
class AppDiscoveryTest {
    /** A fake filesystem from paths: directories end with [sep], files map to contents (null = no file). */
    private class FakeFs(tree: Map<String, String?>, private val sep: String = "/") : DiscoveryFs {
        private val dirs = mutableMapOf<String, LinkedHashMap<String, Boolean>>()
        private val files = mutableMapOf<String, String>()
        val reads = mutableListOf<String>()

        init {
            for ((raw, contents) in tree) {
                val isDir = raw.endsWith(sep)
                val path = if (isDir) raw.dropLast(sep.length) else raw
                if (!isDir && contents != null) files[path] = contents
                val parts = path.split(sep)
                for (i in 1 until parts.size) {
                    val parent = parts.subList(0, i).joinToString(sep).ifEmpty { sep }
                    val childIsDir = i < parts.size - 1 || isDir
                    val children = dirs.getOrPut(parent) { LinkedHashMap() }
                    children[parts[i]] = (children[parts[i]] ?: false) || childIsDir
                }
            }
        }

        override fun list(dir: String): List<DirEntry> = dirs[dir].orEmpty().map { (name, isDir) -> DirEntry(name, isDir) }

        override fun read(path: String): ByteArray? {
            reads += path
            return files[path]?.toByteArray()
        }
    }

    private fun xmlPlist(vararg fields: Pair<String, String>): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<plist version=\"1.0\"><dict>\n" +
            fields.joinToString("\n") { (k, v) -> "\t<key>$k</key>\n\t<string>$v</string>" } + "\n</dict></plist>"

    @Test
    fun `prefers CFBundleDisplayName, then CFBundleName, decodes entities`() {
        assertEquals("iTerm", AppDiscovery.bundleNameFromXmlPlist(xmlPlist("CFBundleName" to "iTerm2", "CFBundleDisplayName" to "iTerm")))
        assertEquals("Desk Remote Control", AppDiscovery.bundleNameFromXmlPlist(xmlPlist("CFBundleName" to "Desk Remote Control")))
        assertEquals("Tom & Jerry ™", AppDiscovery.bundleNameFromXmlPlist(xmlPlist("CFBundleName" to "Tom &amp; Jerry &#x2122;")))
        assertEquals("X", AppDiscovery.bundleNameFromXmlPlist(xmlPlist("CFBundleDisplayName" to "  ", "CFBundleName" to "X")))
        assertNull(AppDiscovery.bundleNameFromXmlPlist(xmlPlist("CFBundleIdentifier" to "a.b")))
    }

    @Test
    fun `reads plutil JSON output and strips invisible marks`() {
        assertEquals("WhatsApp", AppDiscovery.bundleNameFromJsonPlist("""{"CFBundleDisplayName":"\u200eWhatsApp","CFBundleName":"WA"}"""))
        assertNull(AppDiscovery.bundleNameFromJsonPlist("not json"))
        assertEquals("a b", AppDiscovery.cleanName(" a\u202e  b\n"))
    }

    private val home = "/Users/me"
    private val macTree = mapOf(
        "/Applications/Safari.app/Contents/Info.plist" to xmlPlist("CFBundleName" to "Safari"),
        "/Applications/iTerm.app/Contents/Info.plist" to xmlPlist("CFBundleName" to "iTerm2"),
        "/Applications/WhatsApp.app/Contents/Info.plist" to "bplist00…",
        "/Applications/Plain.app/" to null, // no Info.plist → file name
        "/Applications/ChatGPT.app/Contents/Info.plist" to xmlPlist("CFBundleDisplayName" to "ChatGPT"),
        "/Applications/ChatGPT Classic.app/Contents/Info.plist" to xmlPlist("CFBundleDisplayName" to "ChatGPT"),
        "/Applications/Adobe Photoshop 2025/Adobe Photoshop 2025.app/Contents/Info.plist" to xmlPlist("CFBundleName" to "Photoshop"),
        "/Applications/Adobe Photoshop 2025/Deep/Too Deep.app/" to null, // two folder levels: ignored
        "/Applications/Adobe Photoshop 2025/readme.txt" to "",
        "/Applications/.Hidden.app/" to null,
        "/Applications/notes.txt" to "",
        "/Applications/Utilities/Disk Utility.app/" to null,
        "/System/Applications/Calculator.app/Contents/Info.plist" to xmlPlist("CFBundleDisplayName" to "Calculator"),
        "/System/Applications/Utilities/Terminal.app/" to null,
        "/Users/me/Applications/Chrome Apps.localized/YouTube.app/" to null,
        "/Users/me/Applications/zed.app/" to null,
    )

    @Test
    fun `finds bundles one level deep plus one nested folder, names them, sorts case-insensitively`() = runBlocking {
        val apps = AppDiscovery.discoverMacApps(FakeFs(macTree), home, { path ->
            if (path == "/Applications/WhatsApp.app/Contents/Info.plist") """{"CFBundleDisplayName":"\u200eWhatsApp"}""" else null
        })
        assertEquals(
            listOf(
                InstalledApp("Calculator", "/System/Applications/Calculator.app"),
                InstalledApp("ChatGPT", "/Applications/ChatGPT.app"), // duplicate display name → file names
                InstalledApp("ChatGPT Classic", "/Applications/ChatGPT Classic.app"),
                InstalledApp("Disk Utility", "/Applications/Utilities/Disk Utility.app"),
                InstalledApp("iTerm2", "/Applications/iTerm.app"),
                InstalledApp("Photoshop", "/Applications/Adobe Photoshop 2025/Adobe Photoshop 2025.app"),
                InstalledApp("Plain", "/Applications/Plain.app"),
                InstalledApp("Safari", "/Applications/Safari.app"),
                InstalledApp("Terminal", "/System/Applications/Utilities/Terminal.app"),
                InstalledApp("WhatsApp", "/Applications/WhatsApp.app"),
                InstalledApp("YouTube", "/Users/me/Applications/Chrome Apps.localized/YouTube.app"),
                InstalledApp("zed", "/Users/me/Applications/zed.app"),
            ),
            apps,
        )
    }

    @Test
    fun `dedupes by path when roots overlap and tolerates missing roots`() = runBlocking {
        val apps = AppDiscovery.discoverMacApps(FakeFs(mapOf("/Applications/A.app/" to null)), home, { null }, listOf("/Applications", "/Applications", "/Nope"))
        assertEquals(listOf(InstalledApp("A", "/Applications/A.app")), apps)
    }

    @Test
    fun `scans the standard folders`() {
        assertEquals(
            listOf("/Applications", "/Applications/Utilities", "/System/Applications", "/System/Applications/Utilities", "/Users/me/Applications"),
            AppDiscovery.macAppDirs(home),
        )
    }

    private val pd = "C:\\ProgramData\\Microsoft\\Windows\\Start Menu\\Programs"
    private val ad = "C:\\Users\\me\\AppData\\Roaming\\Microsoft\\Windows\\Start Menu\\Programs"

    @Test
    fun `walks both Start Menus recursively, keeps lnk files, skips uninstallers, help and readme`() {
        val tree = mapOf(
            "$pd\\Google Chrome.lnk" to "",
            "$pd\\7-Zip\\7-Zip File Manager.lnk" to "",
            "$pd\\7-Zip\\7-Zip Help.lnk" to "",
            "$pd\\Foo\\Uninstall Foo.lnk" to "",
            "$pd\\Foo\\Foo.lnk" to "",
            "$pd\\Foo\\Readme.lnk" to "",
            "$pd\\Foo\\Website.url" to "",
            "$ad\\Spotify.lnk" to "",
            "$ad\\google chrome.lnk" to "", // same app in the per-user menu: dropped
        )
        val apps = AppDiscovery.discoverWindowsApps(FakeFs(tree, "\\"), "C:\\ProgramData", "C:\\Users\\me\\AppData\\Roaming")
        assertEquals(
            listOf(
                InstalledApp("7-Zip File Manager", "$pd\\7-Zip\\7-Zip File Manager.lnk"),
                InstalledApp("Foo", "$pd\\Foo\\Foo.lnk"),
                InstalledApp("Google Chrome", "$pd\\Google Chrome.lnk"),
                InstalledApp("Spotify", "$ad\\Spotify.lnk"),
            ),
            apps,
        )
    }

    @Test
    fun `recognises non-app shortcuts`() {
        for (name in listOf("Uninstall Foo", "Foo Uninstaller", "Foo Help", "Read Me", "README", "Release Notes", "Website")) {
            assertEquals(false, AppDiscovery.isUsefulShortcut(name), name)
        }
        for (name in listOf("Help Scout", "Notepad++", "Foo Helper App")) assertEquals(true, AppDiscovery.isUsefulShortcut(name), name)
    }

    @Test
    fun `sorts case-insensitively, deduping by path`() {
        val apps = AppDiscovery.sortApps(
            listOf(InstalledApp("beta", "/b"), InstalledApp("Alpha", "/a"), InstalledApp("alpha", "/a2"), InstalledApp("Beta again", "/b")),
        )
        assertEquals(listOf("/a", "/a2", "/b"), apps.map { it.path })
    }

    @Test
    fun `caches the scan for the session, re-scans on refresh, and only knows scanned paths`() = runBlocking {
        var scans = 0
        var result = listOf(InstalledApp("A", "/A.app"))
        val catalog = InstalledAppsCatalog {
            scans++
            result
        }
        assertNull(catalog.find("/A.app"), "nothing scanned yet")
        catalog.list()
        catalog.list()
        assertEquals(1, scans)
        assertEquals(InstalledApp("A", "/A.app"), catalog.find("/A.app"))
        result = listOf(InstalledApp("B", "/B.app"))
        catalog.list(refresh = true)
        assertEquals(2, scans)
        assertNull(catalog.find("/A.app"))
        assertNotNull(catalog.find("/B.app"))
        Unit
    }

    @Test
    fun `retries after a failed scan`() = runBlocking {
        var fail = true
        val catalog = InstalledAppsCatalog {
            if (fail) error("boom")
            emptyList()
        }
        assertFailsWith<IllegalStateException> { catalog.list() }
        fail = false
        assertEquals(emptyList(), catalog.list())
    }

    @Test
    fun `the real filesystem treats a symlink to a bundle directory as a directory`() = runBlocking {
        // macOS app bundles: discoverMacApps joins with "/" as macOS paths do and never runs elsewhere;
        // Windows symlinks also need admin or developer mode.
        Assume.assumeTrue("macOS bundle discovery on a POSIX file system", Platform.current() != Platform.Windows)
        val dir = Files.createTempDirectory("mobideck-apps-")
        try {
            val contents = dir.resolve("real/Linked.app/Contents").createDirectories()
            contents.resolve("Info.plist").writeText(xmlPlist("CFBundleName" to "Linked"))
            val applications = dir.resolve("Applications").createDirectories()
            applications.resolve("Linked.app").createSymbolicLinkPointingTo(dir.resolve("real/Linked.app"))
            applications.resolve("Broken.app").createSymbolicLinkPointingTo(dir.resolve("nowhere"))
            val apps = AppDiscovery.discoverMacApps(FileDiscoveryFs, dir.toString(), { null }, listOf(applications.toString()))
            assertEquals(listOf(InstalledApp("Linked", applications.resolve("Linked.app").toString())), apps)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
