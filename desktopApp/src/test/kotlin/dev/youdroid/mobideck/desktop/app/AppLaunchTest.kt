package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.CliCommand
import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AppLaunchTest {
    private val noEnv: (String) -> String? = { null }

    @Test
    fun `no arguments opens the window on the channel's port`() {
        assertEquals(AppLaunch.Windowed(AppLaunchOptions(7711, dryRun = false)), AppLaunch.parse(emptyList(), ReleaseChannel.Beta, noEnv))
        assertEquals(AppLaunch.Windowed(AppLaunchOptions(7710, dryRun = false)), AppLaunch.parse(emptyList(), ReleaseChannel.Stable, noEnv))
    }

    @Test
    fun `MOBIDECK_PORT still wins over the channel`() {
        val env: (String) -> String? = { if (it == "MOBIDECK_PORT") "7799" else null }
        assertEquals(AppLaunch.Windowed(AppLaunchOptions(7799, dryRun = false)), AppLaunch.parse(emptyList(), ReleaseChannel.Stable, env))
    }

    @Test
    fun `at-login starts in the tray, unknown arguments are ignored`() {
        assertEquals(true, assertIs<AppLaunch.Windowed>(AppLaunch.parse(listOf("--at-login"), env = noEnv)).trayOnly)
        assertEquals(false, assertIs<AppLaunch.Windowed>(AppLaunch.parse(listOf("-psn_0_12345"), env = noEnv)).trayOnly)
    }

    @Test
    fun `headless runs the server command with the channel's default port`() {
        assertEquals(AppLaunch.Headless(CliCommand.Start(7711)), AppLaunch.parse(listOf("--headless", "start"), ReleaseChannel.Beta, noEnv))
        assertEquals(AppLaunch.Headless(CliCommand.Start(7710)), AppLaunch.parse(listOf("--headless", "start"), ReleaseChannel.Stable, noEnv))
        assertEquals(AppLaunch.Headless(CliCommand.Start(7712, dryRun = true)), AppLaunch.parse(listOf("--headless", "start", "--port", "7712", "--dry-run"), env = noEnv))
    }

    @Test
    fun `headless with bad arguments is usage`() {
        assertEquals(AppLaunch.Headless(CliCommand.Usage()), AppLaunch.parse(listOf("--headless"), env = noEnv))
        assertIs<CliCommand.Usage>(assertIs<AppLaunch.Headless>(AppLaunch.parse(listOf("--headless", "start", "--port", "x"), env = noEnv)).command)
    }
}
