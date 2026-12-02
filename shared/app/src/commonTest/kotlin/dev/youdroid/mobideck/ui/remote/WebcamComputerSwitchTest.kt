package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.ComputerConnections
import dev.youdroid.mobideck.domain.remote.ConnectOutcome
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.testing.FakeDeckRemote
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.BeforeTest
import kotlin.test.Test

/** v1.6: Webcam mode streams to the computer whose deck is active, and moves with a tab switch. */
@OptIn(ExperimentalCoroutinesApi::class)
class WebcamComputerSwitchTest {

    private val dispatcher = StandardTestDispatcher()
    private val remotes = mutableListOf<FakeDeckRemote>()
    private val connections = ComputerConnections({ FakeDeckRemote().also(remotes::add) }, InMemoryPairingStore())
    private val wanted = CameraDemand(want = true, width = 1280, height = 720, fps = 30)

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun connect(endpoint: DesktopEndpoint): String {
        val id = (connections.connect(endpoint) as ConnectOutcome.Started).computerId
        remotes.last().apply {
            mutableState.value = ConnectionState.Connected(endpoint, endpoint.name, RemoteProfile("P", 1, 1, emptyList()))
            mutableServerFeatures.value = setOf(ServerFeatures.CAMERA)
            mutableCameraDemand.value = wanted
        }
        return id
    }

    @Test
    fun `switching tabs stops the stream on the old computer and starts it on the new one`() = runTest(dispatcher) {
        val macTab = connect(DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", "srv-mac"))
        val pcTab = connect(DesktopEndpoint("192.168.1.30", 7710, "Gaming PC", "srv-pc"))
        connections.switchTo(macTab)
        val vm = WebcamViewModel(connections.active, nowMs = { 0L })
        vm.onOpen()
        vm.onPermissionChanged(true)
        runCurrent()
        assertEquals(listOf("streaming back"), remotes[0].cameraStatuses.toList())

        connections.switchTo(pcTab)
        runCurrent()
        assertEquals(listOf("streaming back", "stopped back"), remotes[0].cameraStatuses.toList())
        assertEquals(listOf("streaming back"), remotes[1].cameraStatuses.toList())
        assertEquals(true, connections.active.sendCameraFrame(byteArrayOf(1)))
        assertEquals(1, remotes[1].cameraFrames.size)
    }
}
