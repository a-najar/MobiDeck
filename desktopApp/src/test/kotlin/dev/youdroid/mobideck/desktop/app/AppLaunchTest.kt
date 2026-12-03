package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.CliCommand
import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeInstanceLock
import dev.youdroid.mobideck.desktop.server.settings.FileInstanceLock
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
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

    // ---- WIN-PACKAGING (phase 7): one copy on Windows ----

    private val windowed = AppLaunch.Windowed(AppLaunchOptions(7711, dryRun = false))
    private val atLogin = windowed.copy(trayOnly = true)

    @Test
    fun `the first copy runs on every OS`() {
        for (platform in Platform.entries) {
            assertEquals(AppLaunch.LaunchDecision.Run, windowed.decide(FakeInstanceLock(), platform))
            assertEquals(AppLaunch.LaunchDecision.Run, atLogin.decide(FakeInstanceLock(), platform))
        }
    }

    @Test
    fun `Windows - a second user launch hands over to the running copy instead of failing on the busy port`() {
        assertEquals(AppLaunch.LaunchDecision.HandOver, windowed.decide(FakeInstanceLock(heldElsewhere = true), Platform.Windows))
    }

    @Test
    fun `a second login launch quits quietly on every OS`() {
        for (platform in Platform.entries) {
            assertEquals(AppLaunch.LaunchDecision.QuitQuietly, atLogin.decide(FakeInstanceLock(heldElsewhere = true), platform))
        }
    }

    @Test
    fun `macOS keeps phase 6 - LaunchServices keeps user launches to one copy`() {
        val held = FakeInstanceLock(heldElsewhere = true)
        assertEquals(AppLaunch.LaunchDecision.Run, windowed.decide(held, Platform.Mac))
        assertEquals(windowed.proceeds(held), windowed.decide(held, Platform.Mac) == AppLaunch.LaunchDecision.Run)
    }

    @Test
    fun `show requests - beside the lock, only new ones count`() = runTest {
        val dir = Files.createTempDirectory("handover")
        try {
            val lock = FileInstanceLock.forPlatform("dev.youdroid.mobideck.companion.beta", Platform.Windows, env = { if (it == "LOCALAPPDATA") dir.toString() else null })
            val requests = FileShowRequests.besideLock(lock.path)
            assertEquals(dir.resolve("dev.youdroid.mobideck").resolve("dev.youdroid.mobideck.companion.beta.show"), requests.file)

            var counter = 0
            val io = StandardTestDispatcher(testScheduler)
            val sender = FileShowRequests(requests.file, newToken = { "token ${++counter}" })
            assertTrue(sender.send()) // an old request, before the running copy watches
            val watcher = FileShowRequests(requests.file, pollMs = 100, io = io)
            var shown = 0
            val job = watcher.watch(this) { shown++ }
            advanceTimeBy(350)
            assertEquals(0, shown, "a request left from earlier is ignored")

            assertTrue(sender.send())
            advanceTimeBy(150)
            assertEquals(1, shown)
            advanceTimeBy(500)
            assertEquals(1, shown, "one request, one show")
            sender.send()
            advanceTimeBy(150)
            assertEquals(2, shown)
            job.cancel()
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a request that cannot be written says so`() {
        val file = Files.createTempFile("not-a-dir", ".tmp")
        try {
            assertFalse(FileShowRequests(file.resolve("x.show")).send())
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
