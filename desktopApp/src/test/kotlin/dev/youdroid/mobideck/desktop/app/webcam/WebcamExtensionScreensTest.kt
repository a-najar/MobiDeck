package dev.youdroid.mobideck.desktop.app.webcam

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.screens.Screenshots
import dev.youdroid.mobideck.desktop.app.shell.AppDestination
import dev.youdroid.mobideck.desktop.app.shell.AppFrame
import dev.youdroid.mobideck.desktop.app.status.StatusActions
import dev.youdroid.mobideck.desktop.app.status.StatusScreen
import dev.youdroid.mobideck.desktop.app.status.StatusViewModel
import dev.youdroid.mobideck.desktop.server.camera.CameraStatus
import dev.youdroid.mobideck.desktop.server.camera.SystemExtensionReplies
import dev.youdroid.mobideck.desktop.server.camera.SystemExtensionStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeCompanionApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeQrEncoder
import dev.youdroid.mobideck.desktop.server.fakes.FakeSystemExtensionActivator
import dev.youdroid.mobideck.desktop.server.fakes.FakeWebcamApi
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/** Phase 6 SIGNING-EXTENSION: headless renders of the Webcam card's extension row → build/screens/webcam-extension-*.png. */
class WebcamExtensionScreensTest {
    private fun TestScope.uiScope() = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))

    private fun TestScope.renderCard(name: String, status: SystemExtensionStatus): java.io.File {
        val vm = WebcamViewModel(FakeWebcamApi(CameraStatus()), copyText = { true }, scope = uiScope(), systemExtension = FakeSystemExtensionActivator(status))
        return Screenshots.render(name, widthDp = 620, heightDp = 560) {
            Box(Modifier.fillMaxSize().background(DeckTheme.colors.background).padding(DeckTheme.spacing.lg)) {
                WebcamCard(vm.state.value, WebcamActions())
            }
        }
    }

    @Test
    fun `not installed`() = runTest {
        assertTrue(renderCard("webcam-extension-not-installed", SystemExtensionStatus.NotInstalled).length() > 0)
    }

    @Test
    fun `needs approval`() = runTest {
        assertTrue(renderCard("webcam-extension-needs-approval", SystemExtensionStatus.NeedsApproval).length() > 0)
    }

    @Test
    fun active() = runTest {
        assertTrue(renderCard("webcam-extension-active", SystemExtensionStatus.Active).length() > 0)
    }

    @Test
    fun `failed - not in Applications`() = runTest {
        val failed = SystemExtensionReplies.status(SystemExtensionReplies.parse("{\"state\":\"failed\",\"code\":\"not-in-applications\"}"), "MobiDeck Beta")
        assertTrue(renderCard("webcam-extension-failed", failed).length() > 0)
    }

    @Test
    fun `ad-hoc build explains itself`() = runTest {
        val adhoc = SystemExtensionReplies.status(SystemExtensionReplies.parse("{\"state\":\"unsupported\",\"code\":\"adhoc-signature\"}"), "MobiDeck Beta")
        assertTrue(renderCard("webcam-extension-adhoc", adhoc).length() > 0)
    }

    @Test
    fun `status screen with the extension waiting for approval`() = runTest {
        val companion = FakeCompanionApi(serverName = "Studio Mac").apply {
            start()
            discovery.value = DiscoveryStatus.Advertising("Studio Mac", listOf("192.168.1.20"))
        }
        val status = StatusViewModel(companion, uiScope(), FakeQrEncoder())
        val webcam = WebcamViewModel(
            FakeWebcamApi(CameraStatus(extensionConnected = false, streamUrl = "http://127.0.0.1:7720/webcam")),
            copyText = { true },
            scope = uiScope(),
            systemExtension = FakeSystemExtensionActivator(SystemExtensionStatus.NeedsApproval),
        )
        val file = Screenshots.render("webcam-extension-status-screen", heightDp = 1250) {
            AppFrame(AppDestination.Status, {}) {
                StatusScreen(status.state.value, StatusActions({}, {}, {}, {})) { WebcamCard(webcam.state.value, WebcamActions()) }
            }
        }
        assertTrue(file.length() > 0)
    }
}
