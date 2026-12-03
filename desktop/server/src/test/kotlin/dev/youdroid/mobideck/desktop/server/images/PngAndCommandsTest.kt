package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ProcessOutcome
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports images/png.test.ts, platform-commands.test.ts and the describeImageFailure cases of resolver.test.ts. */
class PngAndCommandsTest {
    @Test
    fun `sha256Hex is lowercase hex of the exact bytes`() {
        assertEquals("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08", sha256Hex("test".toByteArray()))
    }

    @Test
    fun `encodes a PNG whose IHDR reports the right size`() {
        val png = encodeRgbaPng(7, 3, ByteArray(7 * 3 * 4))
        assertTrue(hasPngSignature(png))
        assertEquals(PngSize(7, 3), readPngSize(png))
        assertFailsWith<IllegalArgumentException> { encodeRgbaPng(2, 2, ByteArray(3)) }
        // Decodable by a real decoder, not just our own header reader.
        val decoded = javax.imageio.ImageIO.read(png.inputStream())
        assertEquals(7, decoded.width)
    }

    @Test
    fun `rejects non-PNG data and truncated headers`() {
        assertNull(readPngSize("GIF89a……………………".toByteArray()))
        assertNull(readPngSize(encodeRgbaPng(1, 1, ByteArray(4)).copyOf(20)))
        assertEquals("not a PNG", checkKeyImage("nope".toByteArray()))
    }

    @Test
    fun `checkKeyImage enforces at most 256x256 and 512 KiB`() {
        assertNull(checkKeyImage(encodeRgbaPng(256, 256, ByteArray(256 * 256 * 4))))
        assertTrue(checkKeyImage(encodeRgbaPng(257, 1, ByteArray(257 * 4)))!!.contains("more than 256×256"))
        val big = encodeRgbaPng(1, 1, ByteArray(4)) + ByteArray(MAX_IMAGE_BYTES)
        assertTrue(Regex("bytes, more than").containsMatchIn(checkKeyImage(big)!!))
    }

    // ---- imageCommands (platform-commands.test.ts) ----

    /** A hostile name / path: if any of this showed up in script source, it would be code. */
    private val evil = "x\"); do shell script \"rm -rf ~\" --'; Remove-Item -Recurse C:\\ #"
    private val work = Paths.get("/tmp/w")

    // The host's spelling of the work files (`\tmp\w\image.png` when the tests run on Windows): the
    // commands carry Path.toString(), and only the platform they are planned for matters, not the host.
    private val iconPng = work.resolve("icon.png").toString()
    private val imagePng = work.resolve("image.png").toString()

    @Test
    fun `mac app icon - constant JXA with the app in MD_APP, then sips -Z 256`() {
        val plan = assertNotNull(imageCommands(ImageSource.App(evil), Platform.Mac, work))
        val (jxa, sips) = plan.commands
        assertEquals(listOf("-l", "JavaScript", "-e", MAC_APP_ICON_JXA), jxa.args)
        assertEquals(mapOf("MD_APP" to evil, "MD_OUT" to iconPng), jxa.env)
        assertEquals("/usr/bin/sips", sips.file)
        assertEquals(listOf("-Z", "256", iconPng, "--out", imagePng), sips.args)
        assertEquals(work.resolve("image.png"), plan.output)
        assertFalse(MAC_APP_ICON_JXA.contains("rm -rf"))
        assertTrue(MAC_APP_ICON_JXA.contains("NSMakeSize(256, 256)"))
    }

    @Test
    fun `mac file - sips converts to PNG and scales to 256 with the path as its own argv entry`() {
        val plan = imageCommands(ImageSource.File("/Users/me/$evil.png"), Platform.Mac, work)
        assertEquals(listOf("-s", "format", "png", "-Z", "256", "/Users/me/$evil.png", "--out", imagePng), plan?.commands?.single()?.args)
    }

    @Test
    fun `windows - constant PowerShell scripts, values only in env`() {
        val app = imageCommands(ImageSource.App(evil), Platform.Windows, work)!!.commands.single()
        assertEquals("powershell.exe", app.file)
        assertEquals(WINDOWS_APP_ICON_SCRIPT, PowerShell.scriptOf(app))
        assertEquals(mapOf("MD_APP" to evil, "MD_OUT" to imagePng), app.env)
        val file = imageCommands(ImageSource.File(evil), Platform.Windows, work)!!.commands.single()
        assertEquals(WINDOWS_FILE_SCRIPT, PowerShell.scriptOf(file))
        assertEquals(mapOf("MD_IN" to evil, "MD_OUT" to imagePng), file.env)
        for (script in listOf(WINDOWS_APP_ICON_SCRIPT, WINDOWS_FILE_SCRIPT)) {
            assertTrue(script.contains("\$env:MD_OUT"))
            assertTrue(script.contains("ImageFormat]::Png"))
            assertFalse(script.contains("rm -rf"))
        }
        assertTrue(WINDOWS_APP_ICON_SCRIPT.contains("'\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths'"))
    }

    @Test
    fun `has no plan on unsupported platforms`() {
        assertNull(imageCommands(ImageSource.App("x"), Platform.Unsupported, work))
    }

    @Test
    fun `describeImageFailure shortens osascript errors and maps spawn problems`() {
        val stderr = "execution error: Error: Error: Application not found: Foo (-2700)\n"
        assertEquals("Application not found: Foo", describeImageFailure(ProcessOutcome.Failed(stderr)))
        assertEquals("required system tool not found", describeImageFailure(ProcessOutcome.NotFound))
        assertEquals("timed out", describeImageFailure(ProcessOutcome.TimedOut("")))
        assertEquals("Error 13: Cannot open file", describeImageFailure(ProcessOutcome.Failed("\n  Error 13: Cannot open file\nmore")))
        assertEquals("conversion failed", describeImageFailure(ProcessOutcome.Failed("")))
        assertEquals(160, describeImageFailure(ProcessOutcome.Failed("x".repeat(500))).length)
    }
}
