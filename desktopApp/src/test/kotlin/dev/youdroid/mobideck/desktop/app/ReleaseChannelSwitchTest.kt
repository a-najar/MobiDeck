package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.fakes.FakeInstanceLock
import dev.youdroid.mobideck.desktop.server.settings.AT_LOGIN_ARGUMENT
import dev.youdroid.mobideck.desktop.server.settings.launchAgentPlist
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Phase 6 LOGIN-SWITCH, unit level only (the stable channel is never packaged or run here): the
 * Gradle channel table flips to the Electron app's identity and port, the login launch is tray only
 * and one copy at most, and the bundled agent plist passes `--at-login`.
 */
class ReleaseChannelSwitchTest {
    private data class GradleChannel(val id: String, val appName: String, val bundleId: String, val port: Int)

    /** desktopApp/build.gradle.kts `releaseChannels`, handed over by the LOGIN-SWITCH block. */
    private val gradleChannels: List<GradleChannel> by lazy {
        val table = assertNotNull(System.getProperty("mobideck.releaseChannels"), "run through Gradle (the LOGIN-SWITCH block passes the table)")
        table.split(';').map { row -> row.split('|').let { GradleChannel(it[0], it[1], it[2], it[3].toInt()) } }
    }

    @Test
    fun `every Gradle channel matches ReleaseChannel, both of them`() {
        assertEquals(ReleaseChannel.entries.map { it.id }.toSet(), gradleChannels.map { it.id }.toSet())
        gradleChannels.forEach { gradle ->
            val channel = assertNotNull(ReleaseChannel.fromId(gradle.id))
            assertEquals(GradleChannel(channel.id, channel.appName, channel.bundleId, channel.defaultPort), gradle)
        }
    }

    @Test
    fun `the stable channel is the switch-over - Electron's name, bundle ID and PROTOCOL port`() {
        val stable = gradleChannels.single { it.id == "stable" }
        assertEquals(GradleChannel("stable", "MobiDeck", "dev.youdroid.mobideck.companion", 7710), stable)
        assertEquals(ServerConfig.PROTOCOL_PORT, ReleaseChannel.Stable.defaultPort)
        assertEquals("dev.youdroid.mobideck.companion.login", ReleaseChannel.Stable.loginItemLabel)
        // The packaged stable app listens on 7710 unless MOBIDECK_PORT says otherwise; the beta never does.
        assertEquals(AppLaunch.Windowed(AppLaunchOptions(7710, dryRun = false)), AppLaunch.parse(emptyList(), ReleaseChannel.Stable) { null })
        assertTrue(gradleChannels.filter { it.id != "stable" }.none { it.port == ServerConfig.PROTOCOL_PORT || it.bundleId == stable.bundleId })
    }

    @Test
    fun `a login launch is tray only and quits when the app already runs`() {
        val login = assertIs<AppLaunch.Windowed>(AppLaunch.parse(listOf("-psn_0_1", AT_LOGIN_ARGUMENT), ReleaseChannel.Beta) { null })
        assertTrue(login.trayOnly)
        assertEquals(AT_LOGIN_ARGUMENT, AppLaunch.AT_LOGIN_FLAG)

        assertTrue(login.proceeds(FakeInstanceLock()))
        assertFalse(login.proceeds(FakeInstanceLock(heldElsewhere = true)), "the agent's launch while the app runs")

        val opened = assertIs<AppLaunch.Windowed>(AppLaunch.parse(emptyList(), ReleaseChannel.Beta) { null })
        assertTrue(opened.proceeds(FakeInstanceLock(heldElsewhere = true)), "a user's launch is never refused")
    }

    @Test
    fun `both login items start the app with --at-login, and the bundled job never is the app`() {
        val template = File(assertNotNull(System.getProperty("mobideck.packagingDir")), "helpers/LoginItemHelper/agent.plist.template").readText()
        val args = Regex("<key>ProgramArguments</key>\\s*<array>(.*?)</array>", RegexOption.DOT_MATCHES_ALL).find(template)!!.groupValues[1]
        // The job runs the login helper, which opens the app through LaunchServices and exits: unregistering
        // the job (Start at login off) must not terminate the running app (review finding, phase 6).
        assertEquals(listOf("@HELPER@", "launch", AT_LOGIN_ARGUMENT), Regex("<string>(.*?)</string>").findAll(args).map { it.groupValues[1] }.toList())
        assertTrue("<string>Contents/MacOS/@HELPER@</string>" in template, "BundleProgram is the helper, relative to the bundle")
        assertFalse("@EXECUTABLE@" in template)
        assertTrue("<string>@LABEL@</string>" in template)
        assertTrue("<string>@BUNDLE_ID@</string>" in template)

        assertTrue("<string>$AT_LOGIN_ARGUMENT</string>" in launchAgentPlist(ReleaseChannel.Beta.fallbackLoginItemLabel, "/Applications/MobiDeck Beta.app"))
    }
}
