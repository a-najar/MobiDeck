package dev.youdroid.mobideck.desktop.server.settings

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The macOS edges of the Settings screen, over a scripted [ShortCommand] and a temp home. */
class MacEdgesTest {
    private class ScriptedCommands(var answer: String? = "true\n") : ShortCommand {
        val ran = mutableListOf<List<String>>()

        override fun run(argv: List<String>): String? {
            ran += argv
            return answer
        }
    }

    private val home = Files.createTempDirectory("mobideck-login-")

    @AfterTest
    fun tearDown() {
        home.toFile().deleteRecursively()
    }

    @Test
    fun `the trust check asks AXIsProcessTrusted through osascript and reads its answer`() {
        val commands = ScriptedCommands()
        val permission = MacAccessibilityPermission(commands)
        assertEquals(true, permission.isTrusted())
        assertEquals(listOf("/usr/bin/osascript", "-l", "JavaScript", "-e", MacAccessibilityPermission.CHECK_SCRIPT), commands.ran.single())
        commands.answer = "false\n"
        assertEquals(false, permission.isTrusted())
        commands.answer = null // osascript failed or timed out
        assertNull(permission.isTrusted())
        commands.answer = "something else"
        assertNull(permission.isTrusted())
    }

    @Test
    fun `grant access prompts once, then opens the Accessibility pane`() {
        val commands = ScriptedCommands()
        MacAccessibilityPermission(commands).openSettings()
        assertEquals(
            listOf(
                MacAccessibilityPermission.jxa(MacAccessibilityPermission.PROMPT_SCRIPT),
                listOf("/usr/bin/open", "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility"),
            ),
            commands.ran,
        )
    }

    @Test
    fun `the app bundle is found only for a bundle executable`() {
        assertEquals("/Applications/MobiDeck Beta.app", LaunchAgentLoginItem.appBundleOf("/Applications/MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta"))
        assertEquals(
            "/Applications/Outer.app/Contents/Frameworks/Inner.app",
            LaunchAgentLoginItem.appBundleOf("/Applications/Outer.app/Contents/Frameworks/Inner.app/Contents/MacOS/inner"),
        )
        // Development: the JDK inside Android Studio is not our bundle.
        assertNull(LaunchAgentLoginItem.appBundleOf("/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java"))
        assertNull(LaunchAgentLoginItem.appBundleOf("/usr/bin/java"))
    }

    @Test
    fun `start at login writes and removes a LaunchAgent that opens the bundle`() {
        val item = LaunchAgentLoginItem.forThisProcess(home, executable = "/Applications/MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta")
        assertIs<LaunchAgentLoginItem>(item)
        assertFalse(item.isEnabled())
        item.setEnabled(true)
        assertTrue(item.isEnabled())
        val plist = Files.readString(home.resolve("Library/LaunchAgents/${LaunchAgentLoginItem.LABEL}.plist"))
        assertEquals(launchAgentPlist(LaunchAgentLoginItem.LABEL, "/Applications/MobiDeck Beta.app"), plist)
        assertTrue(plist.contains("<string>/Applications/MobiDeck Beta.app</string>"))
        assertTrue(plist.contains("<key>RunAtLoad</key>\n  <true/>"))
        item.setEnabled(false)
        assertFalse(item.isEnabled())
        item.setEnabled(false) // idempotent
    }

    @Test
    fun `the plist escapes XML`() {
        assertTrue(launchAgentPlist("a", "/Apps/Tom & Jerry <1>.app").contains("<string>/Apps/Tom &amp; Jerry &lt;1&gt;.app</string>"))
    }

    @Test
    fun `a development run offers no login item and says why`() {
        val item = LaunchAgentLoginItem.forThisProcess(home, executable = "/usr/bin/java")
        assertFalse(item.isEnabled())
        val error = assertFailsWith<UnsupportedOperationException> { item.setEnabled(true) }
        assertTrue(error.message!!.contains("installed app"))
        assertFalse(Files.exists(home.resolve("Library")))
    }
}
