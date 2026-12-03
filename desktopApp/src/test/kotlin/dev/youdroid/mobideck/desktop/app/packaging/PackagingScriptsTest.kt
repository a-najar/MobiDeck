package dev.youdroid.mobideck.desktop.app.packaging

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * scripts/package-mac.sh and scripts/notarize-mac.sh without building, signing or uploading: their
 * `--plan` output (what they would do with the given settings) and their refusals.
 */
class PackagingScriptsTest {
    private lateinit var dir: File

    @BeforeTest
    fun setUp() {
        PackagingFiles.assumeMac()
        dir = Files.createTempDirectory("packaging-scripts").toFile()
    }

    @AfterTest
    fun tearDown() {
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun packagePlan(vararg args: String, env: Map<String, String> = emptyMap()) =
        runScript(PackagingFiles.script("package-mac.sh"), "--plan", *args, env = env)

    private fun notarize(vararg args: String, env: Map<String, String> = emptyMap()) =
        runScript(PackagingFiles.script("notarize-mac.sh"), *args, env = env)

    @Test
    fun `default plan - beta, 1_0_0, ad-hoc, AppCDS, the contract's steps in order`() {
        val run = packagePlan()
        assertEquals(0, run.exit, run.output)
        assertContains(run.output, "channel:   beta (MobiDeck Beta)")
        assertContains(run.output, "identity:  ad-hoc (-)")
        assertContains(run.output, ":desktopApp:createDistributable :desktopApp:appCdsArchive -Pmobideck.channel=beta -Pmobideck.version=1.0.0 -Pmobideck.jdk=")
        val steps = listOf("1. gradle", "2. login helper:", "3. camera extension:", "4. sign:", "5. check:", "6. dmg:")
        val positions = steps.map { run.output.indexOf(it) }
        assertTrue(positions.all { it >= 0 } && positions == positions.sorted(), run.output)
        assertContains(run.output, "scripts/check-mac-bundle.sh --channel beta --version 1.0.0")
        assertContains(run.output, "desktopApp/build/packaging/dmg/MobiDeck-Beta-1.0.0-")
        assertFalse("(signed)" in run.output)
        assertFalse("notarize" in run.output)
    }

    @Test
    fun `the helper steps run when their scripts exist and are skipped otherwise`() {
        val run = packagePlan()
        for (script in listOf("embed-login-helper.sh", "embed-camera-extension.sh")) {
            val exists = File(PackagingFiles.root, "scripts/mac/$script").canExecute()
            assertContains(run.output, if (exists) "run scripts/mac/$script" else "skip (scripts/mac/$script missing)")
        }
        val signer = File(PackagingFiles.root, "scripts/mac/sign-app.sh").canExecute()
        assertContains(run.output, if (signer) "run scripts/mac/sign-app.sh" else "ad-hoc codesign --force --deep -s -")
    }

    @Test
    fun `the jars are signed before the AppCDS archive is built, never after`() {
        if (!File(PackagingFiles.root, "scripts/mac/sign-app.sh").canExecute()) return
        assertContains(packagePlan().output, "the jars' native libraries signed between createDistributable and appCdsArchive: MOBIDECK_SIGN_JARS=only")
        assertFalse("MOBIDECK_SIGN_JARS=only" in packagePlan("--no-appcds").output)
    }

    @Test
    fun `version, channel and settings from the command line or the environment`() {
        val run = packagePlan("--version", "2.3.4", "--no-appcds", env = mapOf("MOBIDECK_JDK" to "/opt/jdk17"))
        assertEquals(0, run.exit, run.output)
        assertContains(run.output, "1. gradle  :desktopApp:createDistributable -Pmobideck.channel=beta -Pmobideck.version=2.3.4 -Pmobideck.jdk=/opt/jdk17")
        assertFalse("appCdsArchive" in run.output)

        val stable = packagePlan(env = mapOf("MOBIDECK_CHANNEL" to "stable", "MOBIDECK_VERSION" to "1.5.0"))
        assertContains(stable.output, "channel:   stable (MobiDeck)")
        assertContains(stable.output, "dmg/MobiDeck-1.5.0-")
    }

    @Test
    fun `a signing identity signs the DMG and notarizing is offered`() {
        val run = packagePlan("--notarize", env = mapOf("CSC_NAME" to "Developer ID Application: Example (TEAM123456)"))
        assertEquals(0, run.exit, run.output)
        assertContains(run.output, "identity:  Developer ID Application: Example (TEAM123456)")
        assertContains(run.output, "(signed)")
        assertContains(run.output, "7. notarize:        scripts/notarize-mac.sh <app> (staple), then <dmg>")
        if (!File(PackagingFiles.root, "scripts/mac/sign-app.sh").canExecute()) {
            assertContains(run.output, "refuse: CSC_NAME needs scripts/mac/sign-app.sh")
        }
    }

    @Test
    fun `bad channel, version or option are refused before anything runs`() {
        assertEquals(2, packagePlan("--channel", "prod").exit)
        for (version in listOf("0.9.0", "1.0", "1.0.0-beta", "v1.0.0")) assertEquals(2, packagePlan("--version", version).exit, version)
        assertEquals(2, packagePlan("--bogus").exit)
    }

    @Test
    fun `notarizing needs credentials and names the missing ones`() {
        val dmg = File(dir, "MobiDeck-Beta-1.0.0-arm64.dmg").apply { writeText("dmg") }
        val none = notarize(dmg.absolutePath, "--plan")
        assertEquals(2, none.exit, none.output)
        assertContains(none.output, "xcrun notarytool store-credentials mobideck-notary")

        val partial = notarize(dmg.absolutePath, "--plan", env = mapOf("NOTARY_API_KEY_ID" to "ABC123"))
        assertEquals(2, partial.exit, partial.output)
        assertContains(partial.output, "missing: NOTARY_API_KEY NOTARY_API_ISSUER")
    }

    @Test
    fun `an app-specific password is never put on a command line`() {
        val dmg = File(dir, "MobiDeck-Beta-1.0.0-arm64.dmg").apply { writeText("dmg") }
        val env = mapOf("APPLE_ID" to "dev@example.com", "APPLE_TEAM_ID" to "TEAM123456", "APPLE_APP_SPECIFIC_PASSWORD" to "abcd-efgh-ijkl-mnop")
        val run = notarize(dmg.absolutePath, "--plan", env = env)
        assertEquals(2, run.exit, run.output)
        assertContains(run.output, "APPLE_APP_SPECIFIC_PASSWORD is not used")
        assertFalse("abcd-efgh" in run.output)
        assertFalse("--password" in run.output)
    }

    @Test
    fun `a DMG is submitted and stapled as is, with an API key passed as its file`() {
        val dmg = File(dir, "MobiDeck-Beta-1.0.0-arm64.dmg").apply { writeText("dmg") }
        val key = File(dir, "AuthKey_ABC123.p8").apply { writeText("-----BEGIN PRIVATE KEY-----") }
        val env = mapOf("NOTARY_API_KEY" to key.absolutePath, "NOTARY_API_KEY_ID" to "ABC123", "NOTARY_API_ISSUER" to "issuer-uuid")
        val run = notarize(dmg.absolutePath, "--plan", env = env)
        assertEquals(0, run.exit, run.output)
        assertContains(run.output, "xcrun notarytool submit \"${dmg.absolutePath}\" --key ${key.absolutePath} --key-id ABC123 --issuer issuer-uuid --wait")
        assertContains(run.output, "xcrun stapler staple \"${dmg.absolutePath}\"")
        assertFalse("PRIVATE KEY" in run.output)
        assertFalse("ditto" in run.output)
        assertEquals(2, notarize(dmg.absolutePath, "--plan", env = env + ("NOTARY_API_KEY" to File(dir, "missing.p8").absolutePath)).exit)
    }

    @Test
    fun `an app is zipped into the build folder first, a keychain profile is preferred`() {
        val app = File(dir, "MobiDeck Beta.app").apply { mkdirs() }
        val run = notarize(app.absolutePath, "--plan", env = mapOf("NOTARY_KEYCHAIN_PROFILE" to "mobideck", "APPLE_ID" to "ignored@example.com"))
        assertEquals(0, run.exit, run.output)
        assertContains(run.output, "ditto -c -k --keepParent \"${app.absolutePath}\" \"${PackagingFiles.root.absolutePath}/desktopApp/build/packaging/notarize/MobiDeck-Beta.zip\"")
        assertContains(run.output, "--keychain-profile mobideck --wait")
        assertContains(run.output, "xcrun stapler staple \"${app.absolutePath}\"")
        assertFalse("ignored@example.com" in run.output)
    }

    @Test
    fun `notarizing refuses a missing file, another file type and an ad-hoc signature`() {
        val env = mapOf("NOTARY_KEYCHAIN_PROFILE" to "mobideck")
        assertEquals(2, notarize(File(dir, "missing.dmg").absolutePath, "--plan", env = env).exit)
        assertEquals(2, notarize(File(dir, "file.zip").apply { writeText("z") }.absolutePath, "--plan", env = env).exit)
        assertEquals(2, notarize(env = env).exit)

        // Not --plan: the signature is checked before any upload (an unsigned file fails right there).
        val dmg = File(dir, "unsigned.dmg").apply { writeText("dmg") }
        val run = notarize(dmg.absolutePath, env = env)
        assertEquals(1, run.exit, run.output)
        assertContains(run.output, "is not validly signed")
    }
}
