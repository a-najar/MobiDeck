package dev.youdroid.mobideck.desktop.server.settings

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeLoginHelper
import dev.youdroid.mobideck.desktop.server.fakes.FakeLoginItem
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assume

/**
 * Phase 6 start at login: the SMAppService item over a dry-run helper, its LaunchAgent fallback in a
 * temp home (never the real ~/Library/LaunchAgents), the factory over a temp bundle, the instance lock.
 */
class LoginItemsTest {
    private val root: Path = Files.createTempDirectory("mobideck-login-items-")
    private val home: Path = root.resolve("home")

    @AfterTest
    fun tearDown() {
        root.toFile().deleteRecursively()
    }

    private fun launchAgent(channel: ReleaseChannel = ReleaseChannel.Beta) =
        LaunchAgentLoginItem.forChannel(home, channel, "/Applications/${channel.appName}.app")

    private fun agentFile(channel: ReleaseChannel = ReleaseChannel.Beta) = LaunchAgentLoginItem.agentFileFor(home, channel)

    // -- LaunchAgent (fallback) --

    @Test
    fun `the LaunchAgent opens the bundle tray only, labelled per channel`() {
        val plist = launchAgentPlist(ReleaseChannel.Stable.loginItemLabel, "/Applications/MobiDeck.app")
        assertTrue("<string>dev.youdroid.mobideck.companion.login</string>" in plist)
        val args = Regex("<array>(.*?)</array>", RegexOption.DOT_MATCHES_ALL).find(plist)!!.groupValues[1]
            .let { Regex("<string>(.*?)</string>").findAll(it).map { m -> m.groupValues[1] }.toList() }
        assertEquals(listOf("/usr/bin/open", "-a", "/Applications/MobiDeck.app", "--args", AT_LOGIN_ARGUMENT), args)
        assertEquals("--at-login", AT_LOGIN_ARGUMENT)
    }

    @Test
    fun `beta and stable write different LaunchAgents`() {
        assertEquals(home.resolve("Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.fallback.plist"), agentFile(ReleaseChannel.Beta))
        assertEquals(home.resolve("Library/LaunchAgents/dev.youdroid.mobideck.companion.login.fallback.plist"), agentFile(ReleaseChannel.Stable))
        assertEquals(LaunchAgentLoginItem.LABEL, ReleaseChannel.Beta.fallbackLoginItemLabel)

        launchAgent(ReleaseChannel.Beta).setEnabled(true)
        assertTrue(launchAgent(ReleaseChannel.Beta).isEnabled())
        assertFalse(launchAgent(ReleaseChannel.Stable).isEnabled())
        assertEquals(LoginItemStatus.Enabled, launchAgent(ReleaseChannel.Beta).status())
        launchAgent(ReleaseChannel.Beta).setEnabled(false)
        assertEquals(LoginItemStatus.Disabled, launchAgent(ReleaseChannel.Beta).status())
        launchAgent(ReleaseChannel.Beta).setEnabled(false) // idempotent
    }

    @Test
    fun `the fallback never shares the bundled agent's launchd label, and replaces an old file that did`() {
        for (channel in ReleaseChannel.entries) {
            assertTrue(channel.fallbackLoginItemLabel != channel.loginItemLabel)
            assertTrue("<string>${channel.fallbackLoginItemLabel}</string>" in launchAgentPlist(channel.fallbackLoginItemLabel, "/Applications/x.app"))
        }
        // A phase-6 beta wrote the fallback under the agent's label: it still counts as on, and any change removes it.
        val legacy = LaunchAgentLoginItem.legacyAgentFileFor(home, ReleaseChannel.Beta)
        Files.createDirectories(legacy.parent)
        Files.writeString(legacy, "<plist/>")
        assertTrue(launchAgent().isEnabled())
        launchAgent().setEnabled(true)
        assertFalse(Files.exists(legacy))
        assertTrue(Files.exists(agentFile()))
        Files.writeString(legacy, "<plist/>")
        launchAgent().setEnabled(false)
        assertFalse(Files.exists(legacy) || Files.exists(agentFile()))
        assertFalse(launchAgent().isEnabled())
    }

    @Test
    fun `forThisProcess uses the channel's label`() {
        val item = LaunchAgentLoginItem.forThisProcess(home, "/Applications/MobiDeck.app/Contents/MacOS/MobiDeck", ReleaseChannel.Stable)
        item.setEnabled(true)
        assertTrue(Files.readString(agentFile(ReleaseChannel.Stable)).contains("<string>/Applications/MobiDeck.app</string>"))
    }

    // -- SMAppService through the helper --

    @Test
    fun `helper output parses to SMAppService states`() {
        assertEquals(AgentServiceStatus.Enabled, AgentServiceStatus.parse("enabled\n"))
        assertEquals(AgentServiceStatus.RequiresApproval, AgentServiceStatus.parse("warning: x\nrequiresApproval"))
        assertEquals(AgentServiceStatus.NotRegistered, AgentServiceStatus.parse("  notRegistered  "))
        assertEquals(AgentServiceStatus.NotFound, AgentServiceStatus.parse("notFound"))
        assertNull(AgentServiceStatus.parse(""))
        assertNull(AgentServiceStatus.parse("Enabled"))
        assertEquals("boom", SmAppServiceLoginItem.describe(LoginHelperResult(1, "out", "\nboom\nmore")))
        assertEquals("out", SmAppServiceLoginItem.describe(LoginHelperResult(1, "out", "")))
        assertEquals("the login helper exited with code 3", SmAppServiceLoginItem.describe(LoginHelperResult(3)))
    }

    @Test
    fun `enabling registers the agent and removes an old LaunchAgent`() {
        val helper = FakeLoginHelper()
        val fallback = launchAgent().apply { setEnabled(true) }
        val item = SmAppServiceLoginItem(helper, "x.plist", fallback)
        item.setEnabled(true)
        assertEquals(listOf(SmAppServiceLoginItem.REGISTER, "x.plist"), helper.runs.last())
        assertFalse(Files.exists(agentFile()), "one login launch, not two")
        assertEquals(LoginItemStatus.Enabled, item.status())
        assertTrue(item.isEnabled())

        item.setEnabled(false)
        assertEquals(listOf(SmAppServiceLoginItem.UNREGISTER, "x.plist"), helper.runs.last())
        assertEquals(LoginItemStatus.Disabled, item.status())
    }

    @Test
    fun `a registration needing approval is on, but says so`() {
        val helper = FakeLoginHelper(approvalNeeded = true)
        val item = SmAppServiceLoginItem(helper, "x.plist")
        item.setEnabled(true)
        assertEquals(LoginItemStatus.RequiresApproval, item.status())
        assertTrue(item.isEnabled())
        item.openApprovalSettings()
        assertEquals(listOf(SmAppServiceLoginItem.OPEN_SETTINGS), helper.runs.last())
    }

    @Test
    fun `a refused registration falls back to the LaunchAgent`() {
        val helper = FakeLoginHelper(refuseRegister = "Operation not permitted")
        val item = SmAppServiceLoginItem(helper, "x.plist", launchAgent())
        item.setEnabled(true)
        assertTrue(Files.readString(agentFile()).contains(AT_LOGIN_ARGUMENT))
        assertEquals(LoginItemStatus.Enabled, item.status(), "not registered → the fallback's state")

        item.setEnabled(false)
        assertFalse(Files.exists(agentFile()), "disabling always removes the fallback")
        assertEquals(LoginItemStatus.Disabled, item.status())
    }

    @Test
    fun `without a fallback a refused registration is an error`() {
        val item = SmAppServiceLoginItem(FakeLoginHelper(refuseRegister = "Operation not permitted"), "x.plist")
        assertEquals("Operation not permitted", assertFailsWith<IOException> { item.setEnabled(true) }.message)
        assertEquals(LoginItemStatus.Disabled, item.status())
    }

    @Test
    fun `a broken helper or missing agent shows the fallback, else why it is unavailable`() {
        val broken = FakeLoginHelper(broken = LoginHelperResult(-1, error = "Cannot run the login helper: gone"))
        assertEquals(LoginItemStatus.Unavailable("Cannot run the login helper: gone"), SmAppServiceLoginItem(broken, "x.plist").status())
        val fallback = launchAgent().apply { setEnabled(true) }
        assertEquals(LoginItemStatus.Enabled, SmAppServiceLoginItem(broken, "x.plist", fallback).status())

        val missing = FakeLoginHelper(AgentServiceStatus.NotFound)
        assertEquals(LoginItemStatus.Unavailable(SmAppServiceLoginItem.MISSING_AGENT), SmAppServiceLoginItem(missing, "x.plist").status())
        assertFailsWith<IOException> { SmAppServiceLoginItem(broken, "x.plist").openApprovalSettings() }
    }

    @Test
    fun `a failed unregister still removes the fallback and reports the failure`() {
        val helper = object : LoginHelper {
            override fun run(args: List<String>) = when (args.first()) {
                SmAppServiceLoginItem.STATUS -> LoginHelperResult(0, "notRegistered")
                else -> LoginHelperResult(1, error = "denied")
            }
        }
        val fallback = launchAgent().apply { setEnabled(true) }
        assertFailsWith<IOException> { SmAppServiceLoginItem(helper, "x.plist", fallback).setEnabled(false) }
        assertFalse(Files.exists(agentFile()))
    }

    // -- the stable switch: the Electron app's SMAppService.mainApp item under the same bundle ID --

    private fun stableItem(helper: FakeLoginHelper) =
        SmAppServiceLoginItem(helper, "${ReleaseChannel.Stable.loginItemLabel}.plist", launchAgent(ReleaseChannel.Stable), legacyMainApp = true)

    @Test
    fun `an Electron login item left under the stable bundle ID counts as on`() {
        val helper = FakeLoginHelper(legacy = AgentServiceStatus.Enabled)
        assertEquals(LoginItemStatus.Enabled, stableItem(helper).status(), "it does start the app at login")
        assertTrue(stableItem(helper).isEnabled())
    }

    @Test
    fun `adopting replaces the Electron login item with the agent, once`() {
        val helper = FakeLoginHelper(legacy = AgentServiceStatus.Enabled)
        val item = stableItem(helper)
        item.adoptLegacy()
        assertEquals(AgentServiceStatus.Enabled, helper.state, "the agent (tray only, --at-login) is registered")
        assertEquals(AgentServiceStatus.NotRegistered, helper.legacy, "one login launch, not two")
        assertEquals(LoginItemStatus.Enabled, item.status())

        helper.runs.clear()
        item.adoptLegacy()
        assertEquals(listOf(listOf(SmAppServiceLoginItem.LEGACY_STATUS)), helper.runs, "nothing left to adopt")

        // Nothing to adopt: start at login stays off.
        val off = FakeLoginHelper()
        stableItem(off).adoptLegacy()
        assertEquals(AgentServiceStatus.NotRegistered, off.state)
    }

    @Test
    fun `switching start at login off in the stable app removes the Electron login item too`() {
        val helper = FakeLoginHelper(legacy = AgentServiceStatus.Enabled)
        val item = stableItem(helper)
        item.setEnabled(false)
        assertEquals(AgentServiceStatus.NotRegistered, helper.legacy)
        assertEquals(LoginItemStatus.Disabled, item.status())

        // Switching it on also leaves just the agent.
        helper.legacy = AgentServiceStatus.Enabled
        item.setEnabled(true)
        assertEquals(AgentServiceStatus.NotRegistered, helper.legacy)
        assertEquals(AgentServiceStatus.Enabled, helper.state)
    }

    @Test
    fun `a refused registration keeps the Electron item until the fallback is on`() {
        val noFallback = FakeLoginHelper(refuseRegister = "Operation not permitted", legacy = AgentServiceStatus.Enabled)
        val item = SmAppServiceLoginItem(noFallback, "x.plist", legacyMainApp = true)
        assertFailsWith<IOException> { item.setEnabled(true) }
        assertEquals(AgentServiceStatus.Enabled, noFallback.legacy, "start at login is not lost on a failure")

        val withFallback = FakeLoginHelper(refuseRegister = "Operation not permitted", legacy = AgentServiceStatus.Enabled)
        stableItem(withFallback).setEnabled(true)
        assertTrue(Files.exists(agentFile(ReleaseChannel.Stable)))
        assertEquals(AgentServiceStatus.NotRegistered, withFallback.legacy)
    }

    @Test
    fun `the beta never asks about mainApp`() {
        val helper = FakeLoginHelper(legacy = AgentServiceStatus.Enabled)
        val item = SmAppServiceLoginItem(helper, "x.plist", launchAgent())
        item.adoptLegacy()
        item.status()
        item.setEnabled(true)
        item.setEnabled(false)
        assertTrue(helper.runs.none { it.first().startsWith("legacy") }, helper.runs.toString())
    }

    // -- the factory --

    private fun bundle(name: String, helper: Boolean, agentPlist: Boolean, channel: ReleaseChannel = ReleaseChannel.Beta): String {
        val app = root.resolve("Applications/$name.app")
        val macos = Files.createDirectories(app.resolve("Contents/MacOS"))
        Files.writeString(macos.resolve(name), "#!/bin/sh\n")
        if (helper) {
            val file = macos.resolve(LOGIN_HELPER_NAME)
            Files.writeString(file, "#!/bin/sh\n")
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
        }
        if (agentPlist) {
            val agents = Files.createDirectories(app.resolve("Contents/Library/LaunchAgents"))
            Files.writeString(agents.resolve("${channel.loginItemLabel}.plist"), "<plist/>")
        }
        return "$app/Contents/MacOS/$name"
    }

    @Test
    fun `the factory picks SMAppService only for a bundle with the helper on macOS 13 or later`() {
        Assume.assumeTrue("POSIX file permissions (none on Windows)", Platform.current() != Platform.Windows)
        val full = bundle("MobiDeck Beta", helper = true, agentPlist = true)
        var helperPath: Path? = null
        val item = macLoginItem(home, ReleaseChannel.Beta, full, osVersion = "15.1", helperAt = { helperPath = it; FakeLoginHelper() })
        assertIs<SmAppServiceLoginItem>(item)
        assertEquals(Path.of(full).parent.resolve(LOGIN_HELPER_NAME), helperPath)

        assertIs<LaunchAgentLoginItem>(macLoginItem(home, ReleaseChannel.Beta, full, osVersion = "12.7"))
        assertIs<LaunchAgentLoginItem>(macLoginItem(home, ReleaseChannel.Beta, bundle("NoHelper", helper = false, agentPlist = true), osVersion = "26.0"))
        assertIs<LaunchAgentLoginItem>(macLoginItem(home, ReleaseChannel.Beta, bundle("NoPlist", helper = true, agentPlist = false), osVersion = "26.0"))
        // The stable app looks for its own plist name, and adopts the Electron app's mainApp item.
        assertIs<LaunchAgentLoginItem>(macLoginItem(home, ReleaseChannel.Stable, full, osVersion = "26.0"))
        val stableHelper = FakeLoginHelper()
        val stable = macLoginItem(
            home, ReleaseChannel.Stable, bundle("MobiDeck", helper = true, agentPlist = true, channel = ReleaseChannel.Stable),
            osVersion = "26.0", helperAt = { stableHelper },
        )
        stable.status()
        assertEquals(listOf(SmAppServiceLoginItem.LEGACY_STATUS), stableHelper.runs.last())
        val betaHelper = FakeLoginHelper()
        macLoginItem(home, ReleaseChannel.Beta, full, osVersion = "15.1", helperAt = { betaHelper }).status()
        assertTrue(betaHelper.runs.none { it.first() == SmAppServiceLoginItem.LEGACY_STATUS })
        assertEquals(
            LoginItemStatus.Unavailable(LaunchAgentLoginItem.DEV_RUN_MESSAGE),
            macLoginItem(home, ReleaseChannel.Beta, "/usr/bin/java", osVersion = "26.0").status(),
        )
    }

    @Test
    fun `macOS major versions`() {
        assertEquals(13, macOsMajor("13.4.1"))
        assertEquals(26, macOsMajor("26.0"))
        assertEquals(10, macOsMajor("10.15.7"))
        assertEquals(0, macOsMajor(null))
        assertEquals(0, macOsMajor("x"))
    }

    // -- the process edge, with a throwaway shell script (no ServiceManagement involved) --

    private fun script(body: String): Path = root.resolve("helper-${body.hashCode()}.sh").also {
        Files.writeString(it, "#!/bin/sh\n$body\n")
        Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rwx------"))
    }

    @Test
    fun `the process helper passes arguments and reads output, error and exit code`() {
        Assume.assumeTrue("runs POSIX tools (/bin/sh, /bin/sleep, ...): not on Windows", Platform.current() != Platform.Windows)
        val result = ProcessLoginHelper(script("echo \"\$1:\$2\"; echo oops >&2; exit 3")).run(listOf("status", "a b.plist"))
        assertEquals(LoginHelperResult(3, "status:a b.plist", "oops"), result)
        assertEquals(-1, ProcessLoginHelper(root.resolve("missing")).run(listOf("status")).exitCode)
    }

    @Test
    fun `a hung helper is killed`() {
        Assume.assumeTrue("runs POSIX tools (/bin/sh, /bin/sleep, ...): not on Windows", Platform.current() != Platform.Windows)
        val result = ProcessLoginHelper(script("sleep 30"), timeoutMs = 200).run(emptyList())
        assertEquals(LoginHelperResult(-1, error = "The login helper did not answer in time."), result)
    }

    // -- the instance lock --

    @Test
    fun `only one copy holds the instance lock until it releases it`() {
        val file = root.resolve("app.lock")
        val first = FileInstanceLock(file)
        val second = FileInstanceLock(file)
        assertTrue(first.tryAcquire())
        assertTrue(first.tryAcquire(), "re-entrant")
        assertFalse(second.tryAcquire())
        first.release()
        assertTrue(second.tryAcquire())
        second.release()
        val perApp = FileInstanceLock.forApp(ReleaseChannel.Beta.bundleId, root.toString())
        assertTrue(perApp.tryAcquire())
        assertTrue(Files.exists(root.resolve("dev.youdroid.mobideck.companion.beta.lock")))
        assertTrue(FileInstanceLock.forApp(ReleaseChannel.Stable.bundleId, root.toString()).tryAcquire(), "beta and stable apart")
        perApp.release()
        assertTrue(FileInstanceLock(root.resolve("no/such/dir/app.lock")).tryAcquire(), "an unusable lock file never blocks a start")
    }

    // -- the settings api over the login item --

    @Test
    fun `settings adopt a legacy login item on the first load only`() = runTest {
        val login = FakeLoginItem()
        val api = StoreSettingsApi(InMemorySettingsStore(), Platform.Mac, loginItem = login, io = StandardTestDispatcher(testScheduler))
        api.load()
        api.load()
        assertEquals(1, login.legacyAdoptions)
    }

    @Test
    fun `settings show the login item's state, approval included`() = runTest {
        val login = FakeLoginItem(on = true, approvalNeeded = true)
        val api = StoreSettingsApi(InMemorySettingsStore(), Platform.Mac, loginItem = login, io = StandardTestDispatcher(testScheduler))
        api.load()
        assertEquals(LoginItemStatus.RequiresApproval, api.settings.value.loginItem)
        assertTrue(api.settings.value.startAtLogin)

        login.approveWhenOpened = true
        api.openLoginItemSettings()
        assertEquals(1, login.approvalSettingsOpened)
        assertEquals(LoginItemStatus.Enabled, api.settings.value.loginItem)

        login.on = false
        api.refreshLoginItem()
        assertEquals(LoginItemStatus.Disabled, api.settings.value.loginItem)
        assertFalse(api.settings.value.startAtLogin)
    }

    @Test
    fun `an unavailable login item says why, and a failed change shows the state after it`() = runTest {
        val login = FakeLoginItem(unavailable = "Start at login works in the installed app, not in a development run.")
        val api = StoreSettingsApi(InMemorySettingsStore(), Platform.Mac, loginItem = login, io = StandardTestDispatcher(testScheduler))
        api.load()
        assertEquals(LoginItemStatus.Unavailable("Start at login works in the installed app, not in a development run."), api.settings.value.loginItem)

        val failing = FakeLoginItem(failure = "denied")
        val api2 = StoreSettingsApi(InMemorySettingsStore(), Platform.Mac, loginItem = failing, io = StandardTestDispatcher(testScheduler))
        assertEquals(SettingsResult.Failed("Cannot change start at login: denied"), api2.setStartAtLogin(true))
        assertEquals(LoginItemStatus.Disabled, api2.settings.value.loginItem)

        val throwing = object : LoginItem {
            override fun isEnabled() = false

            override fun setEnabled(enabled: Boolean) = Unit

            override fun status(): LoginItemStatus = throw IOException("no helper")
        }
        val api3 = StoreSettingsApi(InMemorySettingsStore(), Platform.Mac, loginItem = throwing, io = StandardTestDispatcher(testScheduler))
        api3.load()
        assertEquals(LoginItemStatus.Unavailable("Cannot read start at login: no helper"), api3.settings.value.loginItem)
    }

    @Test
    fun `the whole path - settings toggle over SMAppService with a refused registration`() = runTest {
        val helper = FakeLoginHelper(refuseRegister = "Operation not permitted")
        val item = SmAppServiceLoginItem(helper, "${ReleaseChannel.Beta.loginItemLabel}.plist", launchAgent())
        val api = StoreSettingsApi(InMemorySettingsStore(), Platform.Mac, loginItem = item, io = StandardTestDispatcher(testScheduler))
        api.load()
        assertEquals(LoginItemStatus.Disabled, api.settings.value.loginItem)
        assertEquals(SettingsResult.Saved, api.setStartAtLogin(true))
        assertEquals(LoginItemStatus.Enabled, api.settings.value.loginItem)
        assertTrue(Files.exists(agentFile()))
        assertEquals(SettingsResult.Saved, api.setStartAtLogin(false))
        assertEquals(LoginItemStatus.Disabled, api.settings.value.loginItem)
        assertFalse(Files.exists(agentFile()))
    }
}
