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
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/**
 * The bundle-editing steps of scripts/package-mac.sh on a fake .app (no jpackage, no real signing):
 * - scripts/mac/embed-login-helper.sh builds the real helper and writes the agent plist from the template
 *   (what ends up in the bundle, not only the template), and check-mac-bundle.sh accepts the result;
 * - scripts/mac/sign-app.sh with a team gives the camera extension its team-prefixed Mach service name,
 *   with a stand-in `codesign` on PATH that only records its calls.
 * Nothing is registered, launched or signed for real; the built helper only runs `--help`.
 */
class EmbedScriptsTest {
    private lateinit var dir: File
    private lateinit var app: File
    private val contents get() = File(app, "Contents")

    @BeforeTest
    fun setUp() {
        PackagingFiles.assumeMac()
        dir = Files.createTempDirectory("embed-scripts").toFile()
        app = File(dir, "MobiDeck Beta.app")
        File(contents, "MacOS").mkdirs()
        File(contents, "MacOS/MobiDeck Beta").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
        File(contents, "Info.plist").writeText(
            plist(
                "<key>CFBundleExecutable</key><string>MobiDeck Beta</string>" +
                    "<key>CFBundleIdentifier</key><string>dev.youdroid.mobideck.companion.beta</string>",
            ),
        )
        // The build info check-mac-bundle.sh reads first.
        File(contents, "app").mkdirs()
        ZipOutputStream(File(contents, "app/desktopApp-1.jar").outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("dev/youdroid/mobideck/desktop/app/build-info.properties"))
            zip.write("appName=MobiDeck Beta\nbundleId=dev.youdroid.mobideck.companion.beta\nchannel=beta\nport=7711\nversion=1.0.0\n".toByteArray())
            zip.closeEntry()
        }
    }

    @AfterTest
    fun tearDown() {
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun plist(body: String) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" " +
            "\"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n<plist version=\"1.0\">\n<dict>\n$body\n</dict>\n</plist>\n"

    private fun plistValue(file: File, key: String): String {
        val process = ProcessBuilder("/usr/bin/plutil", "-extract", key, "raw", "-o", "-", file.absolutePath).start()
        return process.inputStream.bufferedReader().readText().trim().also { process.waitFor() }
    }

    @Test
    fun `the login helper and the generated agent plist land in the bundle and pass the bundle check`() {
        assumeTrue("needs Xcode's swiftc", ProcessBuilder("xcrun", "--find", "swiftc").start().waitFor() == 0)
        val run = runScript(PackagingFiles.script("mac/embed-login-helper.sh"), app.absolutePath, timeoutSeconds = 300)
        assertEquals(0, run.exit, run.output)

        val helper = File(contents, "MacOS/mobideck-login-helper")
        assertTrue(helper.canExecute())
        val help = ProcessBuilder(helper.absolutePath, "--help").redirectErrorStream(true).start()
        assertContains(help.inputStream.bufferedReader().readText(), "launch [app arguments")
        assertEquals(0, help.waitFor())

        val agent = File(contents, "Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.plist")
        assertEquals("dev.youdroid.mobideck.companion.beta.login", plistValue(agent, "Label"))
        assertEquals("Contents/MacOS/mobideck-login-helper", plistValue(agent, "BundleProgram"))
        assertEquals(
            listOf("mobideck-login-helper", "launch", "--at-login"),
            (0..2).map { plistValue(agent, "ProgramArguments.$it") },
        )
        assertEquals("dev.youdroid.mobideck.companion.beta", plistValue(agent, "AssociatedBundleIdentifiers.0"))

        // The bundle check's start-at-login lines agree (the rest of this fake bundle is not a jpackage app).
        val check = runScript(PackagingFiles.script("check-mac-bundle.sh"), app.absolutePath, "--skip-signature")
        for (line in listOf(
            "ok: login helper Contents/MacOS/mobideck-login-helper",
            "ok: login agent Label = dev.youdroid.mobideck.companion.beta.login",
            "ok: login agent BundleProgram = Contents/MacOS/mobideck-login-helper",
            "ok: login agent runs mobideck-login-helper launch --at-login",
            "ok: login agent AssociatedBundleIdentifiers = dev.youdroid.mobideck.companion.beta",
        )) assertContains(check.output, line)
        assertTrue(check.output.lines().none { it.startsWith("FAIL: login") }, check.output)
    }

    @Test
    fun `signing with a team gives the camera extension its team-prefixed Mach service name`() {
        val ext = File(contents, "Library/SystemExtensions/dev.youdroid.mobideck.camera.extension.systemextension/Contents").apply { mkdirs() }
        val extPlist = File(ext, "Info.plist").apply {
            writeText(
                plist(
                    "<key>CFBundleIdentifier</key><string>dev.youdroid.mobideck.camera.extension</string>" +
                        "<key>CMIOExtension</key><dict><key>CMIOExtensionMachServiceName</key><string>dev.youdroid.mobideck.camera.extension</string></dict>",
                ),
            )
        }
        val bin = File(dir, "bin").apply { mkdirs() }
        val calls = File(dir, "codesign-calls.txt")
        File(bin, "codesign").apply {
            writeText("#!/bin/sh\necho \"$*\" >> '${calls.absolutePath}'\nexit 0\n")
            setExecutable(true)
        }
        val env = mapOf(
            "PATH" to "${bin.absolutePath}:/usr/bin:/bin:/usr/sbin:/sbin",
            "CSC_NAME" to "Developer ID Application: Example (9647KTC422)",
        )
        val run = runScript(PackagingFiles.script("mac/sign-app.sh"), app.absolutePath, env = env)
        assertEquals(0, run.exit, run.output)
        assertEquals("9647KTC422.dev.youdroid.mobideck.camera.extension", plistValue(extPlist, "CMIOExtension.CMIOExtensionMachServiceName"))
        assertContains(calls.readText(), "dev.youdroid.mobideck.camera.extension.systemextension")

        // The bundle check holds a team-signed bundle to it.
        val check = runScript(PackagingFiles.script("check-mac-bundle.sh"), app.absolutePath, "--skip-signature", "--team", "9647KTC422")
        assertContains(check.output, "ok: camera extension Mach service 9647KTC422.dev.youdroid.mobideck.camera.extension starts with the team 9647KTC422")

        // Ad hoc (no team): the name is left alone.
        File(extPlist.path).writeText(extPlist.readText().replace("9647KTC422.", ""))
        val adhoc = runScript(PackagingFiles.script("mac/sign-app.sh"), app.absolutePath, env = mapOf("PATH" to env.getValue("PATH")))
        assertEquals(0, adhoc.exit, adhoc.output)
        assertEquals("dev.youdroid.mobideck.camera.extension", plistValue(extPlist, "CMIOExtension.CMIOExtensionMachServiceName"))
    }
}
