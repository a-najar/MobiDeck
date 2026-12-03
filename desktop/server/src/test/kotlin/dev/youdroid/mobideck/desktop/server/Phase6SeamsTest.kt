package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.camera.NoSystemExtensionActivator
import dev.youdroid.mobideck.desktop.server.camera.SystemExtensionStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeLoginItem
import dev.youdroid.mobideck.desktop.server.fakes.FakeSystemExtensionActivator
import dev.youdroid.mobideck.desktop.server.settings.LaunchAgentLoginItem
import dev.youdroid.mobideck.desktop.server.settings.LoginItem
import dev.youdroid.mobideck.desktop.server.settings.LoginItemStatus
import dev.youdroid.mobideck.desktop.server.settings.UnavailableLoginItem
import dev.youdroid.mobideck.desktop.server.settings.UnsupportedLoginItem
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/** Phase 6 FOUNDATION seams: release channels, the headless CLI's default port, login item status, the extension activator. */
class Phase6SeamsTest {
    @Test
    fun `release channels - beta beside Electron, stable takes its place`() {
        assertEquals(ReleaseChannel.Beta, ReleaseChannel.DEFAULT)
        assertEquals(Triple("MobiDeck Beta", "dev.youdroid.mobideck.companion.beta", 7711), ReleaseChannel.Beta.let { Triple(it.appName, it.bundleId, it.defaultPort) })
        assertEquals(Triple("MobiDeck", "dev.youdroid.mobideck.companion", 7710), ReleaseChannel.Stable.let { Triple(it.appName, it.bundleId, it.defaultPort) })
        assertEquals(ServerConfig.DEV_PORT, ReleaseChannel.Beta.defaultPort)
        assertEquals(ServerConfig.PROTOCOL_PORT, ReleaseChannel.Stable.defaultPort)
    }

    @Test
    fun `release channel ids parse leniently and reject the rest`() {
        assertEquals(ReleaseChannel.Beta, ReleaseChannel.fromId("beta"))
        assertEquals(ReleaseChannel.Stable, ReleaseChannel.fromId(" Stable "))
        for (id in listOf(null, "", "prod", "dev")) assertNull(ReleaseChannel.fromId(id), id.toString())
    }

    @Test
    fun `the login labels - bundled agent and per-user fallback apart`() {
        assertEquals(LaunchAgentLoginItem.LABEL, ReleaseChannel.Beta.fallbackLoginItemLabel)
        assertEquals("dev.youdroid.mobideck.companion.login", ReleaseChannel.Stable.loginItemLabel)
        assertEquals("dev.youdroid.mobideck.companion.login.fallback", ReleaseChannel.Stable.fallbackLoginItemLabel)
    }

    @Test
    fun `start takes the caller's default port`() {
        assertEquals(CliCommand.Start(7710), parseCli(listOf("start"), defaultPort = 7710))
        assertEquals(CliCommand.Start(7712, dryRun = true), parseCli(listOf("start", "--port", "7712", "--dry-run"), defaultPort = 7710))
        assertEquals(true, usage("MobiDeck --headless", 7710).contains("default 7710"))
    }

    @Test
    fun `--no-os turns every OS edge off and implies the dry run`() {
        val command = parseCli(listOf("start", "--port", "7745", "--no-os"), defaultPort = 7711)
        assertEquals(CliCommand.Start(7745, dryRun = true, noOs = true), command)
        val edges = cliEdges(command as CliCommand.Start, dev.youdroid.mobideck.desktop.server.session.ServerLogger.SILENT)
        assertEquals(null, edges.inputInjector)
        assertEquals(null, edges.frontmostApp)
        assertEquals(null, edges.camera)
        assertEquals(null, edges.downloads)
        assertEquals(null, edges.reveal)
        assertEquals(dev.youdroid.mobideck.desktop.server.clipboard.NoClipboard, edges.clipboard)
        assertEquals(dev.youdroid.mobideck.desktop.server.images.ImageLoader.NONE, edges.imageLoader)
        assertEquals(dev.youdroid.mobideck.desktop.server.live.LiveSources.NONE, edges.liveSources)
        assertEquals(dev.youdroid.mobideck.desktop.server.strip.NoLevelControl, edges.levelControl)
        kotlin.test.assertIs<dev.youdroid.mobideck.desktop.server.companion.NoDiscovery>(edges.discovery)
        kotlin.test.assertIs<dev.youdroid.mobideck.desktop.server.actions.DryRunActionRunner>(edges.actionRunner)
        assertEquals(true, usage("MobiDeck --headless", 7711).contains("--no-os"))
    }

    @Test
    fun `login item status - default from isEnabled, stand-ins unavailable`() {
        val plain = object : LoginItem {
            var on = false

            override fun isEnabled() = on

            override fun setEnabled(enabled: Boolean) {
                on = enabled
            }
        }
        assertEquals(LoginItemStatus.Disabled, plain.status())
        plain.setEnabled(true)
        assertEquals(LoginItemStatus.Enabled, plain.status())
        assertIs<LoginItemStatus.Unavailable>(UnsupportedLoginItem.status())
        assertEquals(LoginItemStatus.Unavailable("Not here."), UnavailableLoginItem("Not here.").status())
    }

    @Test
    fun `fake login item - approval, unavailable, failure`() {
        val item = FakeLoginItem(approvalNeeded = true)
        item.setEnabled(true)
        assertEquals(LoginItemStatus.RequiresApproval, item.status())
        item.approvalNeeded = false
        assertEquals(LoginItemStatus.Enabled, item.status())
        item.failure = "disk full"
        assertFailsWith<IOException> { item.setEnabled(false) }
        assertEquals(true, item.isEnabled())
        assertEquals(listOf(true, false), item.changes)
        item.unavailable = "Not in a dev run."
        assertFailsWith<UnsupportedOperationException> { item.setEnabled(false) }
        assertEquals(LoginItemStatus.Unavailable("Not in a dev run."), item.status())
    }

    @Test
    fun `no extension activator is unsupported and inert`(): Unit = runBlocking {
        val none = NoSystemExtensionActivator()
        none.activate()
        none.refresh()
        none.openApprovalSettings()
        assertIs<SystemExtensionStatus.Unsupported>(none.status.value)
    }

    @Test
    fun `fake extension activator - install, approve, refresh`(): Unit = runBlocking {
        val fake = FakeSystemExtensionActivator()
        assertEquals(SystemExtensionStatus.NotInstalled, fake.status.value)
        fake.activate()
        assertEquals(SystemExtensionStatus.NeedsApproval, fake.status.value)
        fake.openApprovalSettings()
        fake.refresh()
        assertEquals(SystemExtensionStatus.NeedsApproval, fake.status.value)
        fake.approve()
        fake.refresh()
        assertEquals(SystemExtensionStatus.Active, fake.status.value)
        assertEquals(Triple(1, 2, 1), Triple(fake.activations, fake.refreshes, fake.approvalSettingsOpened))

        val failing = FakeSystemExtensionActivator(afterActivate = SystemExtensionStatus.Failed("Not signed."))
        failing.activate()
        assertEquals(SystemExtensionStatus.Failed("Not signed."), failing.status.value)
    }
}
