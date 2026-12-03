package dev.youdroid.mobideck.desktop.app.firewall

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.fakes.FakeFirewall
import dev.youdroid.mobideck.desktop.server.firewall.FirewallChange
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRemoval
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRule
import dev.youdroid.mobideck.desktop.server.firewall.FirewallStatus
import dev.youdroid.mobideck.desktop.server.firewall.NoFirewall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phase 7 WIN-PACKAGING: the first-run firewall prompt and the Settings row's state, over [FakeFirewall]. */
@OptIn(ExperimentalCoroutinesApi::class)
class FirewallViewModelTest {
    private val rule = FirewallRule.forChannel(ReleaseChannel.Beta, 7711, """C:\Users\me\AppData\Local\MobiDeck Beta\MobiDeck Beta.exe""")
    private val prompts = InMemoryFirewallPrompts()

    private fun TestScope.viewModel(firewall: FakeFirewall, rule: FirewallRule? = this@FirewallViewModelTest.rule) =
        FirewallViewModel(firewall, rule, prompts, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))

    @Test
    fun `a missing rule shows the prompt once at start, read-only`() = runTest {
        val firewall = FakeFirewall(FirewallStatus.Missing)
        val vm = viewModel(firewall)
        vm.check()
        val state = vm.state.value
        assertEquals(FirewallStatus.Missing, state.status)
        assertTrue(state.promptVisible && state.bannerVisible && state.canAllow && state.showInSettings)
        assertEquals(listOf(rule), firewall.checked)
        assertTrue(firewall.allowed.isEmpty()) // nothing elevated without the user's click
    }

    @Test
    fun `an answered prompt does not come back, Settings still offers the change`() = runTest {
        prompts.names += rule.name
        val vm = viewModel(FakeFirewall(FirewallStatus.Missing))
        vm.check()
        assertFalse(vm.state.value.promptVisible)
        assertTrue(vm.state.value.showInSettings && vm.state.value.canAllow)
    }

    @Test
    fun `another port or channel is another rule, so it prompts again`() = runTest {
        prompts.names += FirewallRule.forChannel(ReleaseChannel.Beta, 7799).name
        val vm = viewModel(FakeFirewall(FirewallStatus.Missing))
        vm.check()
        assertTrue(vm.state.value.promptVisible)
    }

    @Test
    fun `allowed, firewall off or no rule - no prompt`() = runTest {
        viewModel(FakeFirewall(FirewallStatus.Allowed)).apply { check() }.state.value.let {
            assertFalse(it.promptVisible)
            assertTrue(it.showInSettings) // "Allowed" in Settings
        }
        viewModel(FakeFirewall(FirewallStatus.NotNeeded("off"))).apply { check() }.state.value.let {
            assertFalse(it.promptVisible || it.showInSettings)
        }
        val none = FakeFirewall(FirewallStatus.Missing)
        viewModel(none, rule = null).apply { check() }.state.value.let {
            assertFalse(it.promptVisible || it.showInSettings)
            assertTrue(none.checked.isEmpty())
        }
        viewModel(FakeFirewall(FirewallStatus.Unknown("Access is denied."))).apply { check() }.state.value.let {
            assertFalse(it.promptVisible) // a failed check never nags
            assertTrue(it.showInSettings)
            assertEquals("Access is denied.", firewallRowText(it))
        }
    }

    @Test
    fun `allow from the prompt - one elevated change, the outcome in its place, remembered`() = runTest {
        val firewall = FakeFirewall(FirewallStatus.Missing, onAllow = FirewallChange.Added)
        val vm = viewModel(firewall)
        vm.check()
        vm.allow(fromPrompt = true)
        val state = vm.state.value
        assertEquals(listOf(rule), firewall.allowed)
        assertEquals(FirewallStatus.Allowed, state.status)
        assertFalse(state.promptVisible || state.working)
        assertEquals(FirewallMessage("Phones on this network can now reach MobiDeck Beta.", FirewallTone.Success), state.bannerMessage)
        assertNull(state.settingsMessage)
        assertTrue(prompts.answered(rule.name))
        vm.dismissBanner()
        assertFalse(vm.state.value.bannerVisible)
    }

    @Test
    fun `UAC No - not an error, and Settings can ask again`() = runTest {
        val vm = viewModel(FakeFirewall(FirewallStatus.Missing, onAllow = FirewallChange.Declined))
        vm.check()
        vm.allow(fromPrompt = true)
        val state = vm.state.value
        assertEquals(FirewallTone.Info, state.bannerMessage?.tone)
        assertTrue("Settings" in state.bannerMessage!!.text)
        assertEquals(FirewallStatus.Missing, state.status)
        assertTrue(state.canAllow)
        assertTrue(prompts.answered(rule.name))
    }

    @Test
    fun `allow from Settings - the outcome shows in the row`() = runTest {
        val vm = viewModel(FakeFirewall(FirewallStatus.Missing, onAllow = FirewallChange.Failed("Could not add the firewall rule: netsh exited with 1")))
        vm.refresh()
        vm.allow()
        val state = vm.state.value
        assertNull(state.bannerMessage)
        assertEquals(FirewallMessage("Could not add the firewall rule: netsh exited with 1", FirewallTone.Error), state.settingsMessage)
        assertFalse(state.promptVisible) // refresh never prompts
    }

    @Test
    fun `Not now hides the prompt and remembers it`() = runTest {
        val firewall = FakeFirewall(FirewallStatus.Missing)
        val vm = viewModel(firewall)
        vm.check()
        vm.notNow()
        assertFalse(vm.state.value.bannerVisible)
        assertTrue(prompts.answered(rule.name))
        assertTrue(firewall.allowed.isEmpty())
    }

    @Test
    fun `refresh follows a rule added outside the app`() = runTest {
        val firewall = FakeFirewall(FirewallStatus.Missing)
        val vm = viewModel(firewall)
        vm.refresh()
        firewall.current = FirewallStatus.Allowed
        vm.refresh()
        assertEquals(FirewallStatus.Allowed, vm.state.value.status)
        assertEquals("Windows Defender Firewall lets phones reach MobiDeck Beta on port 7711.", firewallRowText(vm.state.value))
    }

    @Test
    fun `macOS default - NoFirewall without a rule shows nothing`() = runTest {
        val vm = FirewallViewModel(NoFirewall, null, prompts, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))
        vm.check()
        vm.allow()
        assertEquals(FirewallUiState(), vm.state.value)
    }

    @Test
    fun `texts`() {
        assertTrue("MobiDeck Beta" in firewallPromptText(rule) && "7711" in firewallPromptText(rule) && "administrator" in firewallPromptText(rule))
        assertEquals("Checking Windows Defender Firewall…", firewallRowText(FirewallUiState(rule = rule)))
        assertTrue("blocks phones" in firewallRowText(FirewallUiState(rule = rule, status = FirewallStatus.Missing)))
        assertEquals("", firewallRowText(FirewallUiState()))
    }

    @Test
    fun `remove takes the rule back from Settings, re-checks, and the prompt stays away`() = runTest {
        val firewall = FakeFirewall(FirewallStatus.Allowed)
        val vm = viewModel(firewall)
        vm.check()
        assertTrue(vm.state.value.canRemove && !vm.state.value.canAllow)
        vm.remove()
        val state = vm.state.value
        assertEquals(listOf(rule), firewall.removed)
        assertEquals(FirewallStatus.Missing, state.status)
        assertEquals(removeOutcome(FirewallRemoval.Removed, rule), state.settingsMessage)
        assertFalse(state.promptVisible || state.working || state.canRemove)
        assertTrue(state.canAllow)
        assertNull(state.bannerMessage)
    }

    @Test
    fun `remove declined or failed keeps the status and says why`() = runTest {
        val firewall = FakeFirewall(FirewallStatus.Allowed, onRemove = FirewallRemoval.Declined)
        val vm = viewModel(firewall)
        vm.check()
        vm.remove()
        assertEquals(FirewallStatus.Allowed, vm.state.value.status)
        assertEquals(FirewallTone.Info, vm.state.value.settingsMessage?.tone)

        firewall.onRemove = FirewallRemoval.Failed("Could not remove the firewall rule: Access is denied")
        vm.remove()
        assertEquals(FirewallStatus.Allowed, vm.state.value.status)
        assertEquals(FirewallMessage("Could not remove the firewall rule: Access is denied", FirewallTone.Error), vm.state.value.settingsMessage)
        assertEquals(2, firewall.removed.size)
    }

    @Test
    fun `remove without a rule (macOS, dev run) does nothing`() = runTest {
        val firewall = FakeFirewall(FirewallStatus.Allowed)
        viewModel(firewall, rule = null).remove()
        assertTrue(firewall.removed.isEmpty())
    }
}
