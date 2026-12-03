package dev.youdroid.mobideck.desktop.app.webcam

import androidx.compose.ui.graphics.ImageBitmap
import dev.youdroid.mobideck.desktop.server.camera.CameraDemand
import dev.youdroid.mobideck.desktop.server.camera.CameraFacing
import dev.youdroid.mobideck.desktop.server.camera.CameraSource
import dev.youdroid.mobideck.desktop.server.camera.CameraStatus
import dev.youdroid.mobideck.desktop.server.fakes.FakeWebcamApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WebcamViewModelTest {
    private val url = "http://127.0.0.1:7720/webcam"
    private val phone = CameraSource("Pixel 9", CameraFacing.Back)
    private val streaming = CameraStatus(demand = CameraDemand.LOCAL, streaming = phone, fps = 30, streamUrl = url)

    /** Decoding is replaced by a lookup of a known bitmap per first byte (the real decoder has its own test). */
    private val bitmap = ImageBitmap(16, 9)

    private fun TestScope.viewModel(api: FakeWebcamApi, copied: MutableList<String> = mutableListOf(), copyResult: Boolean = true): WebcamViewModel {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return WebcamViewModel(
            api,
            copyText = { copied += it; copyResult },
            scope = scope,
            decode = { bitmap },
            decodeContext = UnconfinedTestDispatcher(testScheduler),
            clock = { testScheduler.currentTime },
        )
    }

    @Test
    fun `no camera - no card`() = runTest {
        val vm = viewModel(FakeWebcamApi(status = null))
        assertNull(vm.state.value.view)
    }

    @Test
    fun `the card follows the status`() = runTest {
        val api = FakeWebcamApi()
        val vm = viewModel(api)
        assertEquals("Extension off", vm.state.value.view?.pill)
        api.status.value = streaming
        assertEquals("Streaming", vm.state.value.view?.pill)
        assertEquals(WebcamTone.Ok, vm.state.value.view?.tone)
        api.status.value = null
        assertNull(vm.state.value.view)
    }

    @Test
    fun `opening the window is camera demand, closing it ends the demand`() = runTest {
        val api = FakeWebcamApi()
        val vm = viewModel(api)
        vm.onIntent(WebcamIntent.OpenWindow)
        assertTrue(vm.state.value.windowShown)
        assertEquals(listOf(true), api.windowCalls)
        assertTrue(vm.state.value.view!!.windowOpen, "the card shows the window as open")
        assertEquals("Open", vm.state.value.view!!.rows.first { it.label == "Webcam window" }.value)

        vm.onIntent(WebcamIntent.WindowClosed)
        assertFalse(vm.state.value.windowShown)
        assertEquals(listOf(true, false), api.windowCalls)
        vm.onIntent(WebcamIntent.WindowClosed)
        assertEquals(listOf(true, false), api.windowCalls, "closing twice is one close")
    }

    @Test
    fun `opening an open window brings it forward without a second demand`() = runTest {
        val api = FakeWebcamApi()
        val vm = viewModel(api)
        vm.onIntent(WebcamIntent.OpenWindow)
        assertEquals(0, vm.state.value.windowFocusRequests)
        vm.onIntent(WebcamIntent.OpenWindow)
        vm.onIntent(WebcamIntent.OpenWindow)
        assertEquals(2, vm.state.value.windowFocusRequests)
        assertEquals(listOf(true), api.windowCalls)
    }

    @Test
    fun `without a camera the window does not open and says why`() = runTest {
        val api = FakeWebcamApi(status = null)
        val vm = viewModel(api)
        vm.onIntent(WebcamIntent.OpenWindow)
        assertFalse(vm.state.value.windowShown)
        assertTrue(api.windowCalls.isEmpty())
        assertEquals(CAMERA_OFF, vm.state.value.message)
    }

    @Test
    fun `a restarted server is told again that the window is open`() = runTest {
        val api = FakeWebcamApi()
        val vm = viewModel(api)
        vm.onIntent(WebcamIntent.OpenWindow)
        api.status.value = null // server stopped
        api.status.value = CameraStatus() // started again: a new service knows nothing about the window
        assertEquals(listOf(true, true), api.windowCalls)
        assertTrue(api.status.value!!.windowOpen)
        api.status.value = CameraStatus(windowOpen = true, extensionConnected = true)
        assertEquals(listOf(true, true), api.windowCalls, "no re-send while the camera stays available")
    }

    @Test
    fun `a closed window is not re-announced after a restart`() = runTest {
        val api = FakeWebcamApi()
        viewModel(api)
        api.status.value = null
        api.status.value = CameraStatus()
        assertTrue(api.windowCalls.isEmpty())
    }

    @Test
    fun `the window shows the newest frame while a phone streams`() = runTest {
        val api = FakeWebcamApi(status = streaming)
        val vm = viewModel(api)
        assertEquals(WAITING_FOR_PHONE, vm.window.value.waiting)
        vm.onIntent(WebcamIntent.OpenWindow)
        assertNull(vm.window.value.frame, "nothing yet")
        api.emit(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        assertSame(bitmap, vm.window.value.frame)
        assertNull(vm.window.value.waiting)
    }

    @Test
    fun `frames are decoded only while the window is open`() = runTest {
        val api = FakeWebcamApi(status = streaming)
        val vm = viewModel(api)
        api.emit(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        assertNull(vm.window.value.frame)
        vm.onIntent(WebcamIntent.OpenWindow)
        assertNotNull(vm.window.value.frame, "the latest frame shows at once")
        vm.onIntent(WebcamIntent.WindowClosed)
        assertNull(vm.window.value.frame)
    }

    @Test
    fun `the window waits again when the phone stops and says when the camera is off`() = runTest {
        val api = FakeWebcamApi(status = streaming)
        val vm = viewModel(api)
        vm.onIntent(WebcamIntent.OpenWindow)
        api.emit(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        assertNotNull(vm.window.value.frame)

        api.status.value = streaming.copy(streaming = null)
        assertEquals(WebcamWindowState(waiting = WAITING_FOR_PHONE), vm.window.value)
        api.status.value = streaming
        assertNull(vm.window.value.frame, "a new stream never starts on the last picture")

        api.status.value = null
        assertEquals(WebcamWindowState(waiting = CAMERA_OFF), vm.window.value)
    }

    @Test
    fun `a phone that stalls without stopping - the window waits instead of freezing on the last picture`() = runTest {
        val api = FakeWebcamApi(status = streaming)
        val vm = viewModel(api)
        vm.onIntent(WebcamIntent.OpenWindow)
        api.emit(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        assertSame(bitmap, vm.window.value.frame)
        advanceTimeBy(1_000)
        assertSame(bitmap, vm.window.value.frame, "still fresh")
        advanceTimeBy(600)
        assertEquals(WebcamWindowState(waiting = WAITING_FOR_PHONE), vm.window.value, "over 1.5 s without a frame")
        api.emit(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        assertSame(bitmap, vm.window.value.frame, "frames again: shown again")
    }

    @Test
    fun `copy puts the stream URL on the clipboard and says so, then the line hides`() = runTest {
        val copied = mutableListOf<String>()
        val vm = viewModel(FakeWebcamApi(status = CameraStatus(streamUrl = url)), copied)
        vm.onIntent(WebcamIntent.CopyUrl)
        assertEquals(listOf(url), copied)
        assertEquals("Copied the stream URL.", vm.state.value.message)
        advanceTimeBy(WebcamViewModel.MESSAGE_MS + 1)
        assertNull(vm.state.value.message)
    }

    @Test
    fun `copy without a stream says the stream is not running`() = runTest {
        val copied = mutableListOf<String>()
        val vm = viewModel(FakeWebcamApi(status = CameraStatus()), copied)
        vm.onIntent(WebcamIntent.CopyUrl)
        assertTrue(copied.isEmpty())
        assertEquals(STREAM_OFF, vm.state.value.message)
    }

    @Test
    fun `a failed clipboard write is reported`() = runTest {
        val vm = viewModel(FakeWebcamApi(status = CameraStatus(streamUrl = url)), copyResult = false)
        vm.onIntent(WebcamIntent.CopyUrl)
        assertEquals("Couldn't copy the stream URL.", vm.state.value.message)
    }

    @Test
    fun `a newer message restarts the timer`() = runTest {
        val vm = viewModel(FakeWebcamApi(status = CameraStatus(streamUrl = url)))
        vm.onIntent(WebcamIntent.CopyUrl)
        advanceTimeBy(WebcamViewModel.MESSAGE_MS - 1_000)
        vm.onIntent(WebcamIntent.CopyUrl)
        advanceTimeBy(2_000)
        assertEquals("Copied the stream URL.", vm.state.value.message)
    }

    @Test
    fun `the OBS how-to toggles`() = runTest {
        val vm = viewModel(FakeWebcamApi())
        assertFalse(vm.state.value.howToOpen)
        vm.onIntent(WebcamIntent.ToggleHowTo)
        assertTrue(vm.state.value.howToOpen)
        vm.onIntent(WebcamIntent.ToggleHowTo)
        assertFalse(vm.state.value.howToOpen)
    }
}
