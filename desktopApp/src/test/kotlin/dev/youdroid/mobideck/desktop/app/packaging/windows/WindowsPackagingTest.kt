package dev.youdroid.mobideck.desktop.app.packaging.windows

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/**
 * Phase 7 WIN-PACKAGING: the MSI settings in desktopApp/build.gradle.kts (handed over as a system
 * property) and scripts/package-windows.ps1 / sign-windows.ps1. On macOS the scripts are checked as
 * text (no PowerShell here); the `-Plan` runs are guarded to the Windows CI job. Nothing is built,
 * signed, installed or elevated.
 */
class WindowsPackagingTest {
    private val settings: Map<String, String> by lazy {
        val raw = assertNotNull(System.getProperty("mobideck.windowsPackaging"), "run through Gradle (the WIN-PACKAGING block passes the settings)")
        raw.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "scripts").isDirectory && File(it, "desktopApp").isDirectory }
    private val packageScript = File(root, "scripts/package-windows.ps1")
    private val signScript = File(root, "scripts/sign-windows.ps1")

    @Test
    fun `MSI - per-user, Start menu folder and shortcut, no folder chooser, no console`() {
        assertEquals("true", settings["perUserInstall"])
        assertEquals("MobiDeck", settings["menuGroup"])
        assertEquals("true", settings["menu"])
        assertEquals("true", settings["shortcut"])
        assertEquals("false", settings["dirChooser"])
        assertEquals("false", settings["console"])
        assertTrue(settings["packageName"] in ReleaseChannel.entries.map { it.appName })
    }

    @Test
    fun `the icon is the Electron app's ico, referenced in place`() {
        val icon = File(assertNotNull(settings["iconFile"]))
        assertEquals(File(root, "desktop-companion/assets/icon.ico").canonicalPath, icon.canonicalPath)
        val header = icon.readBytes().take(4)
        assertEquals(listOf<Byte>(0, 0, 1, 0), header, "an ICO file")
    }

    @Test
    fun `the JVM options are the shared ones (D20, D26)`() {
        assertEquals("--enable-native-access=ALL-UNNAMED -Xmx768m", settings["jvmArgs"])
    }

    @Test
    fun `package-windows_ps1 - the contract`() {
        val script = packageScript.readText()
        assertContains(script, "[ValidateSet('beta', 'stable')]")
        assertContains(script, "[switch]\$AllowStable")
        assertContains(script, "if (\$Channel -eq 'stable' -and -not \$AllowStable)")
        assertContains(script, "'^([1-9][0-9]*)\\.([0-9]+)\\.([0-9]+)\$'")
        assertContains(script, "@(':desktopApp:createDistributable')")
        assertContains(script, "@(':desktopApp:packageMsi', '-x', ':desktopApp:createDistributable')")
        assertContains(script, "\"packaging\\main\\msi\\\$AppName-\$Version.msi\"")
        assertContains(script, "\"packaging\\main\\app\\\$AppName\"")
        assertContains(script, "\"\$AppName.exe\"")
        assertContains(script, "\$ErrorActionPreference = 'Stop'")
        // Signs the launcher before the MSI is built from the app image, then the MSI; only with a certificate.
        assertTrue(script.indexOf("Invoke-Signer \$Launcher") in 0 until script.indexOf("Invoke-Gradle \$Step3"))
        assertTrue(script.indexOf("Invoke-Signer \$Msi") > script.indexOf("Invoke-Gradle \$Step3"))
        assertContains(script, "\$Signing = [bool](\$env:WINDOWS_CERT_PFX_BASE64 -or \$env:WINDOWS_CERT_SHA1)")
        assertFalse(Regex("Invoke-Expression|\\biex\\b|msiexec|Start-Process", RegexOption.IGNORE_CASE).containsMatchIn(script), "builds only")
    }

    @Test
    fun `sign-windows_ps1 - certificate from the environment only, password never on a command line`() {
        val script = signScript.readText()
        assertContains(script, "sign /fd SHA256 /tr \$timestamp /td SHA256 /sha1 \$thumbprint /s My")
        assertContains(script, "verify /pa")
        assertContains(script, "\$env:WINDOWS_CERT_PFX_BASE64")
        assertContains(script, "\$env:WINDOWS_CERT_PASSWORD")
        assertContains(script, "\$env:WINDOWS_CERT_SHA1")
        assertContains(script, "Import-PfxCertificate")
        assertContains(script, "Remove-Item -LiteralPath \$pfx")
        assertContains(script, "Remove-Item -LiteralPath \"Cert:\\CurrentUser\\My\\")
        // signtool's /p (PFX password) and /f (PFX file) would put the secret on argv.
        assertFalse(Regex("""\s/p\s|\s/f\s""").containsMatchIn(script.lines().filter { "signtool" in it || it.trimStart().startsWith("&") }.joinToString("\n")))
        // The password is never written out.
        assertFalse(script.lines().any { ("Write-Output" in it || "Write-Host" in it) && "WINDOWS_CERT_PASSWORD" in it })
        assertFalse(script.lines().any { ("Write-Output" in it || "Write-Host" in it) && "\$thumbprint" in it })
    }

    @Test
    fun `scripts are plain text the Windows tools read (no BOM needed, no CRLF mix)`() {
        for (file in listOf(packageScript, signScript)) {
            val bytes = file.readBytes()
            assertFalse(bytes.take(3) == listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            assertTrue(bytes.all { it in 0x09..0x7E || it == 0x0A.toByte() || it == 0x0D.toByte() }, "${file.name}: ASCII only (Windows PowerShell 5.1 reads BOM-less files as ANSI)")
        }
    }

    // ---- Windows CI only (PowerShell): the -Plan runs, nothing built or signed ----

    private fun assumeWindows() = assumeTrue("Windows only", System.getProperty("os.name").startsWith("Windows"))

    private fun powershell(script: File, vararg args: String, env: Map<String, String> = emptyMap()): Pair<Int, String> {
        val builder = ProcessBuilder(listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.absolutePath) + args)
            .directory(root)
            .redirectErrorStream(true)
        builder.environment().apply {
            listOf("WINDOWS_CERT_PFX_BASE64", "WINDOWS_CERT_PASSWORD", "WINDOWS_CERT_SHA1", "MOBIDECK_JDK").forEach(::remove)
            putAll(env)
        }
        val process = builder.start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(60, TimeUnit.SECONDS))
        return process.exitValue() to output
    }

    @Test
    fun `Windows - the default plan is beta 1_0_0, unsigned, with the contract's outputs`() {
        assumeWindows()
        val (exit, output) = powershell(packageScript, "-Plan")
        assertEquals(0, exit, output)
        assertContains(output, "channel:   beta (MobiDeck Beta)")
        assertContains(output, "skip (no certificate)")
        assertContains(output, "desktopApp\\build\\packaging\\main\\msi\\MobiDeck Beta-1.0.0.msi")
        assertContains(output, "desktopApp\\build\\packaging\\main\\app\\MobiDeck Beta\\MobiDeck Beta.exe")
    }

    @Test
    fun `Windows - stable is refused without -AllowStable, bad versions are refused`() {
        assumeWindows()
        assertEquals(2, powershell(packageScript, "-Channel", "stable", "-Plan").first)
        assertEquals(0, powershell(packageScript, "-Channel", "stable", "-AllowStable", "-Plan").first)
        assertEquals(2, powershell(packageScript, "-Version", "0.9.0", "-Plan").first)
        assertEquals(2, powershell(packageScript, "-Version", "1.256.0", "-Plan").first)
    }

    @Test
    fun `Windows - signing without a certificate is refused, and a plan never prints secrets`() {
        assumeWindows()
        val file = File.createTempFile("unsigned", ".exe")
        try {
            assertEquals(2, powershell(signScript, "-Path", file.absolutePath, "-Plan").first)
            val (exit, output) = powershell(signScript, "-Path", file.absolutePath, "-Plan", env = mapOf("WINDOWS_CERT_SHA1" to "0123456789ABCDEF0123456789ABCDEF01234567"))
            assertEquals(0, exit, output)
            assertFalse("0123456789ABCDEF" in output)
        } finally {
            file.delete()
        }
    }
}
