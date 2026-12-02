package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.CameraFacing
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.domain.remote.WebcamPhase
import dev.youdroid.mobideck.testing.FakeDeckRemote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.Test

/** Webcam mode's state machine against a fake remote; no camera, the "frames" are byte arrays. */
@OptIn(ExperimentalCoroutinesApi::class)
class WebcamViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-1")
    private val remote = FakeDeckRemote()
    private val wanted = CameraDemand(want = true, width = 1280, height = 720, fps = 30)
    private var clockMs = 0L

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.newViewModel() = WebcamViewModel(remote, nowMs = { clockMs }).also { runCurrent() }

    private fun connect(features: Set<String> = setOf(ServerFeatures.CAMERA)) {
        remote.mutableState.value = ConnectionState.Connected(mac, "Studio Mac", RemoteProfile("P", 1, 1, emptyList()))
        remote.mutableServerFeatures.value = features
    }

    /** Connected, mode open, permission granted. */
    private fun TestScope.readyViewModel(): WebcamViewModel {
        connect()
        return newViewModel().apply {
            onOpen()
            onPermissionChanged(true)
            runCurrent()
        }
    }

    @Test
    fun `unavailable until connected to a desktop that offers the camera - and only while open`() = runTest(dispatcher) {
        val vm = newViewModel()
        vm.onPermissionChanged(true)
        vm.onOpen()
        runCurrent()
        assertEquals(WebcamPhase.Unavailable, vm.state.value.phase)
        connect(features = setOf("gestures"))
        runCurrent()
        assertEquals(WebcamPhase.Unavailable, vm.state.value.phase)
        remote.mutableServerFeatures.value = setOf(ServerFeatures.CAMERA)
        runCurrent()
        assertEquals(WebcamPhase.Waiting, vm.state.value.phase)
        vm.onClose()
        runCurrent()
        assertEquals(WebcamPhase.Unavailable, vm.state.value.phase)
    }

    @Test
    fun `asks for permission first and never streams without it`() = runTest(dispatcher) {
        connect()
        val vm = newViewModel()
        vm.onOpen()
        remote.mutableCameraDemand.value = wanted
        runCurrent()
        assertEquals(WebcamPhase.NeedsPermission, vm.state.value.phase)
        assertFalse(vm.state.value.isStreaming)
        assertTrue(remote.cameraStatuses.isEmpty())
    }

    @Test
    fun `streams only while a Mac app wants the camera - announcing start and stop`() = runTest(dispatcher) {
        val vm = readyViewModel()
        assertEquals(WebcamPhase.Waiting, vm.state.value.phase)
        assertTrue(remote.cameraStatuses.isEmpty()) // nothing announced before the first start

        remote.mutableCameraDemand.value = wanted
        runCurrent()
        assertEquals(WebcamPhase.Streaming(wanted), vm.state.value.phase)
        assertTrue(vm.state.value.isStreaming)
        assertEquals("Studio Mac", vm.state.value.serverName)

        remote.mutableCameraDemand.value = CameraDemand.NONE
        runCurrent()
        assertEquals(WebcamPhase.Waiting, vm.state.value.phase)
        assertEquals(listOf("streaming back", "stopped back"), remote.cameraStatuses)
    }

    @Test
    fun `flipping while streaming re-announces with the new camera`() = runTest(dispatcher) {
        val vm = readyViewModel()
        remote.mutableCameraDemand.value = wanted
        runCurrent()
        vm.onFlipCamera()
        runCurrent()
        assertEquals(CameraFacing.Front, vm.state.value.facing)
        assertEquals(listOf("streaming back", "streaming front"), remote.cameraStatuses)
    }

    @Test
    fun `stop pauses and releases the camera - resume streams again - leaving the mode stops`() = runTest(dispatcher) {
        val vm = readyViewModel()
        remote.mutableCameraDemand.value = wanted
        runCurrent()
        vm.onPause()
        runCurrent()
        assertEquals(WebcamPhase.Paused, vm.state.value.phase)
        vm.onResume()
        runCurrent()
        assertTrue(vm.state.value.isStreaming)
        vm.onClose()
        runCurrent()
        assertFalse(vm.state.value.isStreaming)
        assertEquals(listOf("streaming back", "stopped back", "streaming back", "stopped back"), remote.cameraStatuses)

        vm.onOpen() // re-opening clears a previous pause
        runCurrent()
        assertTrue(vm.state.value.isStreaming)
    }

    @Test
    fun `a camera that fails to open stops the stream until the user retries`() = runTest(dispatcher) {
        val vm = readyViewModel()
        remote.mutableCameraDemand.value = wanted
        runCurrent()
        vm.onCameraFailed()
        runCurrent()
        assertTrue(vm.state.value.cameraFailed)
        assertFalse(vm.state.value.isStreaming)
        vm.onFlipCamera()
        runCurrent()
        assertTrue(vm.state.value.isStreaming)
        assertEquals(listOf("streaming back", "stopped back", "streaming front"), remote.cameraStatuses)
    }

    @Test
    fun `a dropped connection stops streaming and a new demand resumes it`() = runTest(dispatcher) {
        val vm = readyViewModel()
        remote.mutableCameraDemand.value = wanted
        runCurrent()
        remote.mutableState.value = ConnectionState.Reconnecting(mac, "Studio Mac", RemoteProfile("P", 1, 1, emptyList()), 0)
        remote.mutableCameraDemand.value = CameraDemand.NONE
        runCurrent()
        assertEquals(WebcamPhase.Unavailable, vm.state.value.phase)
        connect()
        remote.mutableCameraDemand.value = wanted
        runCurrent()
        assertTrue(vm.state.value.isStreaming)
        assertEquals(listOf("streaming back", "stopped back", "streaming back"), remote.cameraStatuses)
    }

    @Test
    fun `frames pass through the gate and the status shows the frame rate about once a second`() = runTest(dispatcher) {
        val vm = readyViewModel()
        remote.mutableCameraDemand.value = wanted
        runCurrent()
        val gate = vm.frameGate(wanted)
        val frame = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1)
        for (i in 0 until 40) {
            clockMs = 1000 + i * 25L // a 40 fps camera for one second
            if (gate.wantsFrame()) gate.deliver(frame)
        }
        assertEquals(30, remote.cameraFrames.size)
        clockMs = 2000
        gate.deliver(frame) // a second later: the status line refreshes
        runCurrent()
        assertTrue(vm.state.value.framesPerSecond in 25..31, "fps ${vm.state.value.framesPerSecond}")

        remote.acceptFrames = false // socket backed up: the frame is dropped, not counted
        clockMs = 2100
        val before = remote.cameraFrames.size
        assertFalse(gate.deliver(frame))
        assertEquals(before, remote.cameraFrames.size)

        remote.mutableCameraDemand.value = CameraDemand.NONE
        runCurrent()
        assertEquals(0, vm.state.value.framesPerSecond)
    }
}
