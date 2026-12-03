package dev.youdroid.mobideck.desktop.app.webcam

import dev.youdroid.mobideck.desktop.server.camera.CameraStatus
import dev.youdroid.mobideck.desktop.server.camera.SystemExtensionStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeSystemExtensionActivator
import dev.youdroid.mobideck.desktop.server.fakes.FakeWebcamApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** Phase 6: the Webcam card's Camera Extension install row (model + view model over the dry-run activator). */
@OptIn(ExperimentalCoroutinesApi::class)
class WebcamExtensionTest {
    // ---- model ----

    @Test
    fun `every state has a value, a sentence and at most one action`() {
        assertEquals(ExtensionAction.Install, extensionRow(SystemExtensionStatus.NotInstalled).action)
        assertEquals("Not installed", extensionRow(SystemExtensionStatus.NotInstalled).value)
        val approval = extensionRow(SystemExtensionStatus.NeedsApproval)
        assertEquals(ExtensionAction.OpenSettings, approval.action)
        assertTrue("Login Items & Extensions → Camera Extensions" in approval.detail)
        val active = extensionRow(SystemExtensionStatus.Active)
        assertEquals(WebcamTone.Ok, active.tone)
        assertNull(active.action)
        assertNull(extensionRow(SystemExtensionStatus.Activating).action, "no second request while one is in flight")
        assertNull(extensionRow(SystemExtensionStatus.Unknown).action)
        assertEquals("Restart required", extensionRow(SystemExtensionStatus.RestartRequired).value)
        val failed = extensionRow(SystemExtensionStatus.Failed("Move it to Applications."))
        assertEquals("Move it to Applications.", failed.detail)
        assertEquals(ExtensionAction.Retry, failed.action)
        val adhoc = extensionRow(SystemExtensionStatus.Unsupported("Not signed with a Developer ID."))
        assertEquals("Not available", adhoc.value)
        assertEquals("Not signed with a Developer ID.", adhoc.detail, "an ad-hoc build explains itself")
        assertNull(adhoc.action)
        SystemExtensionStatusSamples.forEach { assertTrue(extensionRow(it).detail.isNotBlank(), "$it says something") }
    }

    // ---- view model ----

    private fun TestScope.viewModel(activator: FakeSystemExtensionActivator, status: CameraStatus? = CameraStatus()) = WebcamViewModel(
        FakeWebcamApi(status),
        copyText = { true },
        scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        decode = { null },
        decodeContext = UnconfinedTestDispatcher(testScheduler),
        clock = { testScheduler.currentTime },
        systemExtension = activator,
        approvalPollMs = 5_000,
    )

    @Test
    fun `the row follows the activator and is checked once at start`() = runTest {
        val activator = FakeSystemExtensionActivator(initial = SystemExtensionStatus.Unknown)
        val vm = viewModel(activator)
        assertEquals(1, activator.refreshes)
        assertEquals("Checking…", vm.state.value.extension.value)
        activator.status.value = SystemExtensionStatus.NotInstalled
        assertEquals(ExtensionAction.Install, vm.state.value.extension.action)
    }

    @Test
    fun `install asks for activation, then approval opens System Settings`() = runTest {
        val activator = FakeSystemExtensionActivator()
        val vm = viewModel(activator)
        vm.onIntent(WebcamIntent.InstallExtension)
        assertEquals(1, activator.activations)
        assertEquals("Needs approval", vm.state.value.extension.value)
        vm.onIntent(WebcamIntent.OpenExtensionSettings)
        assertEquals(1, activator.approvalSettingsOpened)
    }

    @Test
    fun `needs approval re-checks until the user approves, then stops`() = runTest {
        val activator = FakeSystemExtensionActivator()
        val vm = viewModel(activator)
        vm.onIntent(WebcamIntent.InstallExtension)
        val before = activator.refreshes
        advanceTimeBy(5_001)
        assertEquals(before + 1, activator.refreshes)
        advanceTimeBy(5_000)
        assertEquals(before + 2, activator.refreshes)

        activator.approve()
        advanceTimeBy(5_000)
        assertEquals("Active", vm.state.value.extension.value)
        val afterApproval = activator.refreshes
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(afterApproval, activator.refreshes, "no polling once active")
    }

    @Test
    fun `no polling in other states`() = runTest {
        val activator = FakeSystemExtensionActivator(initial = SystemExtensionStatus.Unsupported("ad hoc"))
        viewModel(activator)
        advanceTimeBy(60_000)
        assertEquals(1, activator.refreshes)
    }

    @Test
    fun `retry after a failure is another activation`() = runTest {
        val activator = FakeSystemExtensionActivator(initial = SystemExtensionStatus.Failed("timeout"), afterActivate = SystemExtensionStatus.Active)
        val vm = viewModel(activator)
        assertEquals(ExtensionAction.Retry, vm.state.value.extension.action)
        vm.onIntent(WebcamIntent.InstallExtension)
        assertEquals("Active", vm.state.value.extension.value)
    }

    @Test
    fun `the default is the unsupported stand-in (development runs)`() = runTest {
        val vm = WebcamViewModel(FakeWebcamApi(CameraStatus()), copyText = { true }, scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))
        assertEquals("Not available", vm.state.value.extension.value)
    }
}

internal val SystemExtensionStatusSamples = listOf(
    SystemExtensionStatus.Unknown,
    SystemExtensionStatus.NotInstalled,
    SystemExtensionStatus.Activating,
    SystemExtensionStatus.NeedsApproval,
    SystemExtensionStatus.Active,
    SystemExtensionStatus.RestartRequired,
    SystemExtensionStatus.Failed("x"),
    SystemExtensionStatus.Unsupported("y"),
)
