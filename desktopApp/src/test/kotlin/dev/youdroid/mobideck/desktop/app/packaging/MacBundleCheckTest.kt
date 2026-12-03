package dev.youdroid.mobideck.desktop.app.packaging

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * scripts/check-mac-bundle.sh against a fake app bundle laid out like jpackage's (no JVM, no build):
 * the real Info.plist fragments, a launcher .cfg, a runtime `release` file and the build-info jar.
 * Each case breaks one thing and expects the check to name it.
 */
class MacBundleCheckTest {
    private lateinit var dir: File
    private lateinit var app: File
    private val contents get() = File(app, "Contents")
    private val cfg get() = File(contents, "app/MobiDeck Beta.cfg")

    @BeforeTest
    fun setUp() {
        PackagingFiles.assumeMac()
        dir = Files.createTempDirectory("bundle-check").toFile()
        app = File(dir, "MobiDeck Beta.app")
        writeBundle()
    }

    @AfterTest
    fun tearDown() {
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun check(vararg args: String, env: Map<String, String> = emptyMap()) =
        runScript(PackagingFiles.script("check-mac-bundle.sh"), app.absolutePath, "--skip-signature", *args, env = env)

    private fun assertFails(run: ScriptRun, what: String) {
        assertEquals(1, run.exit, run.output)
        assertContains(run.output, "FAIL: $what")
        assertContains(run.output, "bundle check FAILED")
    }

    @Test
    fun `a well-formed beta bundle passes`() {
        val run = check("--channel", "beta", "--version", "1.2.3")
        assertEquals(0, run.exit, run.output)
        assertFalse("FAIL" in run.output, run.output)
        assertContains(run.output, "ok: LSUIElement (menu bar only)")
        assertContains(run.output, "ok: AppCDS archive app/mobideck.jsa")
        assertContains(run.output, "bundle check passed")
    }

    @Test
    fun `the build's channel and version must be the ones asked for`() {
        assertFails(check("--channel", "stable"), "channel is stable")
        assertFails(check("--version", "2.0.0"), "build version is 2.0.0")
    }

    @Test
    fun `Info plist keys from the fragments are required`() {
        writeBundle(fragments = "")
        val run = check()
        for (what in listOf("LSUIElement (menu bar only)", "NSAppleEventsUsageDescription", "NSLocalNetworkUsageDescription", "NSCameraUsageDescription", "NSBonjourServices has _mobideck._tcp")) {
            assertFails(run, what)
        }
    }

    @Test
    fun `bundle ID, name and version must agree with the build info`() {
        writeBundle(bundleId = "dev.youdroid.mobideck.companion", version = "1.0.0")
        val run = check()
        assertFails(run, "CFBundleIdentifier = dev.youdroid.mobideck.companion.beta")
        assertFails(run, "CFBundleShortVersionString = 1.2.3")
    }

    @Test
    fun `macOS 13 and the icon are required`() {
        writeBundle(minimumSystem = "10.13")
        File(contents, "Resources/MobiDeck Beta.icns").delete()
        val run = check()
        assertFails(run, "LSMinimumSystemVersion = 13.0")
        assertFails(run, "icon Contents/Resources/MobiDeck Beta.icns")
    }

    @Test
    fun `the launcher needs native access (D20) and a heap cap (D26)`() {
        cfg.writeText(cfg.readText().replace("java-options=--enable-native-access=ALL-UNNAMED\n", "").replace("java-options=-Xmx768m\n", ""))
        val run = check()
        assertFails(run, "JVM option --enable-native-access=ALL-UNNAMED (D20)")
        assertFails(run, "JVM option -Xmx (D26)")
    }

    @Test
    fun `an absolute path in the cfg is a file outside the bundle`() {
        cfg.writeText(cfg.readText().replace("app.classpath=\$APPDIR/desktopApp-1.jar", "app.classpath=/Users/someone/build/desktopApp-1.jar"))
        assertFails(check(), "no absolute path in the .cfg")
    }

    @Test
    fun `the AppCDS archive and its cfg line come together`() {
        File(contents, "app/mobideck.jsa").delete()
        assertFails(check(), "AppCDS archive app/mobideck.jsa")

        writeBundle(archive = false)
        File(contents, "app/stale.jsa").writeText("x")
        assertFails(check(), "a .jsa in app/ that the .cfg does not name")

        writeBundle(archive = false)
        val run = check()
        assertEquals(0, run.exit, run.output)
        assertContains(run.output, "note: no AppCDS archive")
    }

    @Test
    fun `the runtime needs the modules the app uses`() {
        writeBundle(modules = "java.base java.desktop java.logging jdk.crypto.ec")
        val run = check()
        for (module in listOf("java.management", "java.net.http", "jdk.unsupported", "jdk.accessibility")) assertFails(run, "runtime module $module")
    }

    @Test
    fun `no symlink may point outside the bundle`() {
        Files.createSymbolicLink(File(contents, "app/outside").toPath(), dir.toPath())
        assertFails(check(), "no symlink leaves the bundle")
    }

    @Test
    fun `a bundle without build info, or bad arguments, are refused`() {
        File(contents, "app/desktopApp-1.jar").delete()
        assertFails(check(), "build-info.properties in the app's desktopApp jar")
        assertEquals(2, runScript(PackagingFiles.script("check-mac-bundle.sh")).exit)
        assertEquals(2, runScript(PackagingFiles.script("check-mac-bundle.sh"), app.absolutePath, "--bogus").exit)
        assertEquals(1, runScript(PackagingFiles.script("check-mac-bundle.sh"), File(dir, "missing.app").absolutePath).exit)
    }

    @Test
    fun `the headless check runs the executable, waits for listening and stops it`() {
        val run = check("--run", env = mapOf("CHECK_PORT" to "7799"))
        assertEquals(0, run.exit, run.output)
        assertContains(run.output, "ok: headless start listening on 7799 after")
        assertContains(run.output, "ok: no osascript spawned by the headless start")
        // The fake executable records what it was started with: --no-os (every OS edge off), temp home, camera ports off the real ones.
        val seen = File(dir, "launched.txt").readText()
        assertContains(seen, "args=--headless start --port 7799 --no-os")
        assertContains(seen, "camera=7721 webcam=7722")
        assertContains(seen, "profile=yes")
    }

    @Test
    fun `the headless check proves the AppCDS archive maps, not only that it exists`() {
        val run = check("--run", env = mapOf("CHECK_PORT" to "7799"))
        assertContains(run.output, "ok: AppCDS archive maps at run time (800 classes from it)")

        // A jar rewritten after the archive was built (re-signed): -Xshare:auto drops it silently.
        File(dir, "shared-classes.txt").writeText("0")
        assertFails(check("--run", env = mapOf("CHECK_PORT" to "7799")), "AppCDS archive maps at run time (0 classes from it)")
    }

    @Test
    fun `the headless check refuses port 7710`() {
        assertFails(check("--run", env = mapOf("CHECK_PORT" to "7710")), "never port 7710")
        assertFalse(File(dir, "launched.txt").exists())
    }

    @Test
    fun `a headless start that never listens fails the check`() {
        File(contents, "MacOS/MobiDeck Beta").writeText("#!/bin/bash\necho 'port 7799 is in use' >&2\nexit 1\n")
        assertFails(check("--run", env = mapOf("CHECK_PORT" to "7799")), "headless start")
    }

    @Test
    fun `start at login needs the helper and the bundled agent, and the agent must run the helper`() {
        File(contents, "MacOS/mobideck-login-helper").delete()
        assertFails(check(), "login helper Contents/MacOS/mobideck-login-helper")

        writeBundle()
        File(contents, "Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.plist").delete()
        assertFails(check(), "login agent Contents/Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.plist")

        // The pre-review agent: the job WAS the app (unregistering it terminated the running app).
        writeBundle()
        val agent = File(contents, "Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.plist")
        agent.writeText(
            agent.readText()
                .replace("<string>Contents/MacOS/mobideck-login-helper</string>", "<string>Contents/MacOS/MobiDeck Beta</string>")
                .replace("<string>mobideck-login-helper</string>\n    <string>launch</string>", "<string>MobiDeck Beta</string>"),
        )
        val run = check()
        assertFails(run, "login agent BundleProgram = Contents/MacOS/mobideck-login-helper")
        assertFails(run, "login agent runs mobideck-login-helper launch --at-login")

        writeBundle()
        agent.writeText(agent.readText().replace("dev.youdroid.mobideck.companion.beta.login<", "dev.youdroid.mobideck.companion.login<"))
        assertFails(check(), "login agent Label = dev.youdroid.mobideck.companion.beta.login")
    }

    @Test
    fun `a team-signed camera extension's Mach service carries the team prefix`() {
        writeBundle(extensionMachName = "dev.youdroid.mobideck.camera.extension")
        assertContains(check().output, "note: camera extension Mach service dev.youdroid.mobideck.camera.extension not checked (no team: ad-hoc build)")
        assertFails(check("--team", "9647KTC422"), "camera extension Mach service dev.youdroid.mobideck.camera.extension starts with the team 9647KTC422")

        writeBundle(extensionMachName = "9647KTC422.dev.youdroid.mobideck.camera.extension")
        val run = check("--team", "9647KTC422")
        assertEquals(0, run.exit, run.output)
        assertContains(run.output, "ok: camera extension Mach service 9647KTC422.dev.youdroid.mobideck.camera.extension starts with the team 9647KTC422")
        assertFails(check("--team", "ABCDE12345"), "camera extension Mach service 9647KTC422.dev.youdroid.mobideck.camera.extension starts with the team ABCDE12345")
    }

    private fun writeBundle(
        bundleId: String = "dev.youdroid.mobideck.companion.beta",
        version: String = "1.2.3",
        minimumSystem: String = "13.0",
        fragments: String = PackagingFiles.infoPlistDir.listFiles { f -> f.name.endsWith(".xml") }!!.sortedBy { it.name }.joinToString("\n") { it.readText().trim() },
        archive: Boolean = true,
        extensionMachName: String? = null,
        modules: String = "java.base java.datatransfer java.xml java.prefs java.desktop java.instrument java.logging java.management java.net.http jdk.accessibility jdk.crypto.ec jdk.unsupported",
    ) {
        app.deleteRecursively()
        File(contents, "MacOS").mkdirs()
        File(contents, "Resources").mkdirs()
        File(contents, "app").mkdirs()
        File(contents, "runtime/Contents/Home").mkdirs()
        File(contents, "Info.plist").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
            <key>CFBundleExecutable</key><string>MobiDeck Beta</string>
            <key>CFBundleIconFile</key><string>MobiDeck Beta.icns</string>
            <key>CFBundleIdentifier</key><string>$bundleId</string>
            <key>CFBundleName</key><string>MobiDeck Beta</string>
            <key>CFBundlePackageType</key><string>APPL</string>
            <key>CFBundleShortVersionString</key><string>$version</string>
            <key>LSMinimumSystemVersion</key><string>$minimumSystem</string>
            $fragments
            </dict>
            </plist>
            """.trimIndent() + "\n",
        )
        File(contents, "Resources/MobiDeck Beta.icns").writeBytes(byteArrayOf(1, 2, 3))
        File(contents, "MacOS/MobiDeck Beta").apply {
            // Like `--headless start`: says it listens, then waits for SIGTERM.
            writeText(
                """
                #!/bin/bash
                if [ "${'$'}*" = "--headless help" ]; then
                    # The AppCDS check: -Xlog:class+load lines, as many shared classes as shared-classes.txt says (800).
                    n=${'$'}(cat "${dir.absolutePath}/shared-classes.txt" 2>/dev/null || echo 800)
                    i=0; while [ "${'$'}i" -lt "${'$'}n" ]; do i=${'$'}((i + 1)); echo "[info][class,load] C${'$'}i source: shared objects file"; done
                    echo "[info][class,load] Late source: jrt:/java.base"
                    exit 0
                fi
                profile=no; [ -f "${'$'}MOBIDECK_HOME/profile.json" ] && profile=yes
                echo "args=${'$'}* camera=${'$'}MOBIDECK_CAMERA_PORT webcam=${'$'}MOBIDECK_WEBCAM_HTTP_PORT profile=${'$'}profile" > "${dir.absolutePath}/launched.txt"
                echo 'MobiDeck server "Test" listening on 0.0.0.0:7799'
                trap 'exit 143' TERM
                while true; do sleep 0.1; done
                """.trimIndent() + "\n",
            )
            setExecutable(true)
        }
        val archiveLines = if (archive) "java-options=-Xshare:auto\njava-options=-XX:SharedArchiveFile=\$APPDIR/mobideck.jsa\n" else ""
        cfg.writeText(
            "[Application]\napp.classpath=\$APPDIR/desktopApp-1.jar\napp.mainclass=dev.youdroid.mobideck.desktop.app.MainKt\n\n" +
                "[JavaOptions]\n$archiveLines" +
                "java-options=-Djpackage.app-version=$version\njava-options=--enable-native-access=ALL-UNNAMED\njava-options=-Xmx768m\n" +
                "java-options=-Dskiko.library.path=\$APPDIR\n",
        )
        if (archive) File(contents, "app/mobideck.jsa").writeBytes(ByteArray(16))
        ZipOutputStream(File(contents, "app/desktopApp-1.jar").outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("dev/youdroid/mobideck/desktop/app/build-info.properties"))
            zip.write("appName=MobiDeck Beta\nbundleId=dev.youdroid.mobideck.companion.beta\nchannel=beta\nport=7711\nversion=1.2.3\n".toByteArray())
            zip.closeEntry()
        }
        File(contents, "runtime/Contents/Home/release").writeText("JAVA_VERSION=\"17.0.18\"\nMODULES=\"$modules\"\n")
        // Start at login: as scripts/mac/embed-login-helper.sh lays it out (EmbedScriptsTest runs the script itself).
        File(contents, "MacOS/mobideck-login-helper").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        File(contents, "Library/LaunchAgents").mkdirs()
        File(contents, "Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.plist").writeText(
            File(PackagingFiles.root, "desktopApp/packaging/macos/helpers/LoginItemHelper/agent.plist.template").readText()
                .replace("@LABEL@", "dev.youdroid.mobideck.companion.beta.login")
                .replace("@HELPER@", "mobideck-login-helper")
                .replace("@BUNDLE_ID@", "dev.youdroid.mobideck.companion.beta"),
        )
        if (extensionMachName != null) {
            val ext = File(contents, "Library/SystemExtensions/dev.youdroid.mobideck.camera.extension.systemextension/Contents").apply { mkdirs() }
            File(ext, "Info.plist").writeText(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                <plist version="1.0">
                <dict>
                <key>CFBundleIdentifier</key><string>dev.youdroid.mobideck.camera.extension</string>
                <key>CMIOExtension</key><dict><key>CMIOExtensionMachServiceName</key><string>$extensionMachName</string></dict>
                </dict>
                </plist>
                """.trimIndent() + "\n",
            )
        }
    }
}
