package dev.youdroid.mobideck.desktop.app.relay

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeRelayApi
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedFilePicker
import dev.youdroid.mobideck.desktop.server.files.RevealResult
import dev.youdroid.mobideck.desktop.server.relay.PeerView
import dev.youdroid.mobideck.desktop.server.relay.RelayOutcome
import dev.youdroid.mobideck.desktop.server.relay.RelayTarget
import dev.youdroid.mobideck.desktop.server.relay.TransferDirection
import dev.youdroid.mobideck.desktop.server.relay.TransferState
import dev.youdroid.mobideck.desktop.server.relay.TransferView
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class TransfersViewModelTest {
    private val gaming = PeerView("b0000000-0000-4000-8000-00000000000b", "Gaming PC")
    private val laptop = PeerView("c0000000-0000-4000-8000-00000000000c", "Laptop")

    private fun TestScope.viewModel(api: FakeRelayApi, picker: ScriptedFilePicker? = ScriptedFilePicker(), platform: Platform = Platform.Mac) =
        TransfersViewModel(api, picker, platform, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))

    private fun view(id: String, state: TransferState, done: Long = 0) = TransferView(
        id = id,
        direction = TransferDirection.Send,
        purpose = XferPurpose.Files,
        peer = gaming,
        name = "a.txt",
        files = 1,
        total = 10,
        done = done,
        state = state,
        status = "Sending",
        canReveal = true,
        startedAtMillis = 0,
    )

    @Test
    fun `no peers - sending is blocked with the reference text`() = runTest {
        val vm = viewModel(FakeRelayApi())
        assertEquals(SEND_BLOCKED, vm.state.value.sendBlocked)
        assertFalse(vm.state.value.canSend)
        vm.sendClipboard()
        assertEquals(TransfersMessage(SEND_BLOCKED, true), vm.state.value.message)
    }

    @Test
    fun `the first peer is chosen until the user picks another - a gone choice falls back`() = runTest {
        val api = FakeRelayApi(peers = listOf(gaming, laptop))
        val vm = viewModel(api)
        assertEquals(gaming, vm.state.value.selectedPeer)
        vm.selectPeer(laptop.id)
        assertEquals(laptop, vm.state.value.selectedPeer)
        vm.sendClipboard()
        assertEquals(listOf<RelayTarget>(RelayTarget.Computer(laptop.id)), api.sentClipboards)
        api.peers.value = listOf(gaming)
        assertEquals(gaming, vm.state.value.selectedPeer)
    }

    @Test
    fun `send files opens the picker and sends what was chosen - a cancelled picker sends nothing`() = runTest {
        val api = FakeRelayApi(peers = listOf(gaming)).apply { sendAnswer = RelayOutcome.Ok("Sending to Gaming PC") }
        val picker = ScriptedFilePicker(listOf(Path.of("/tmp/a.txt")), null, listOf(Path.of("/tmp/Folder")))
        val vm = viewModel(api, picker)
        vm.sendFiles()
        assertEquals(listOf(listOf(Path.of("/tmp/a.txt")) to RelayTarget.Computer(gaming.id)), api.sentPaths.toList())
        assertEquals("Send to Gaming PC", picker.requests[0].title)
        assertFalse(picker.requests[0].foldersOnly)
        assertEquals(TransfersMessage("Sending to Gaming PC", false), vm.state.value.message)
        vm.sendFiles()
        assertEquals(1, api.sentPaths.size, "cancelled")
        vm.sendFolder()
        assertTrue(picker.requests[2].foldersOnly)
        assertEquals(2, api.sentPaths.size)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `a failed send shows why - the message fades after 6 s`() = runTest {
        val api = FakeRelayApi(peers = listOf(gaming)).apply { sendAnswer = RelayOutcome.Failed("The clipboard is empty.") }
        val vm = viewModel(api)
        vm.sendClipboard()
        assertEquals(TransfersMessage("The clipboard is empty.", true), vm.state.value.message)
        advanceTimeBy(TransfersViewModel.MESSAGE_MS + 1)
        assertNull(vm.state.value.message)
    }

    @Test
    fun `without a picker only the clipboard can be sent`() = runTest {
        val vm = viewModel(FakeRelayApi(peers = listOf(gaming)), picker = null)
        assertFalse(vm.state.value.canPick)
        vm.sendFiles()
        assertTrue(vm.state.value.message!!.isError)
    }

    @Test
    fun `rows show the newest 20 - cancel and reveal go to the api`() = runTest {
        val api = FakeRelayApi(peers = listOf(gaming), transfers = List(25) { view("id-$it", if (it == 0) TransferState.Active else TransferState.Done, done = 5) })
        api.revealAnswer = RevealResult.Failed("The file was moved.")
        val vm = viewModel(api)
        assertEquals(20, vm.state.value.rows.size)
        assertEquals("Sending · 50%", vm.state.value.rows[0].status)
        assertTrue(vm.state.value.anyActive)
        vm.cancel("id-0")
        vm.reveal("id-1")
        assertEquals(listOf("id-0"), api.cancelled.toList())
        assertEquals(listOf("id-1"), api.revealed.toList())
        assertEquals(TransfersMessage("The file was moved.", true), vm.state.value.message)
    }

    @Test
    fun `receive switches and the folder are saved through the api - a failed save shows why`() = runTest {
        val api = FakeRelayApi()
        val folder = Path.of("/Volumes/Data/In")
        val picker = ScriptedFilePicker(listOf(folder))
        val vm = viewModel(api, picker)
        assertEquals("/Users/me/Downloads/MobiDeck", vm.state.value.downloadFolder)
        vm.setReceiveFiles(false)
        assertEquals(RelaySettings(receiveFiles = false), api.receiveSettings.value)
        vm.setReceiveClipboard(false)
        assertEquals(RelaySettings(receiveFiles = false, receiveClipboard = false), vm.state.value.receive)
        vm.changeDownloadFolder()
        assertTrue(picker.requests.single().foldersOnly)
        // Stored absolute, as the host spells it (D:\Volumes\Data\In when the tests run on Windows).
        assertEquals(folder.toAbsolutePath().toString(), vm.state.value.downloadFolder)
        api.saveAnswer = SettingsResult.Failed("settings.json has errors")
        vm.setReceiveFiles(true)
        assertEquals(TransfersMessage("settings.json has errors", true), vm.state.value.message)
        assertFalse(vm.state.value.receive.receiveFiles)
    }

    @Test
    fun `load re-reads the settings - reveal is labelled per platform`() = runTest {
        val api = FakeRelayApi()
        val vm = viewModel(api, platform = Platform.Windows)
        vm.load()
        assertEquals(1, api.refreshes)
        assertEquals("Show in Explorer", vm.state.value.revealLabel)
        assertEquals("Show in Finder", viewModel(api).state.value.revealLabel)
    }
}
