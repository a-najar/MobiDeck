package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedHelperCommand
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/** The helper's answers, the status mapping and the activator over a scripted helper (nothing is launched). */
class MacSystemExtensionActivatorTest {
    private val app = Paths.get("/Applications/MobiDeck Beta.app")
    private val helper = CameraSystemExtension.helperIn(app)
    private val name = "MobiDeck Beta"

    // ---- parse ----

    @Test
    fun `parse reads the last JSON line with a state`() {
        val out = "some log line\n{\"state\":\"not-installed\"}\n{\"state\":\"failed\",\"code\":\"timeout\",\"detail\":\"x\"}\n"
        assertEquals(HelperReply("failed", "timeout", "x"), SystemExtensionReplies.parse(out))
    }

    @Test
    fun `parse ignores garbage, missing states and non-string fields`() {
        assertNull(SystemExtensionReplies.parse(null))
        assertNull(SystemExtensionReplies.parse(""))
        assertNull(SystemExtensionReplies.parse("{not json\n"))
        assertNull(SystemExtensionReplies.parse("{\"code\":\"x\"}"))
        assertEquals(HelperReply("active"), SystemExtensionReplies.parse("{\"state\":\"active\",\"code\":7,\"extra\":true}"))
    }

    // ---- status mapping ----

    private fun status(json: String?) = SystemExtensionReplies.status(SystemExtensionReplies.parse(json), name)

    @Test
    fun `plain states map one to one`() {
        assertEquals(SystemExtensionStatus.Active, status("{\"state\":\"active\"}"))
        assertEquals(SystemExtensionStatus.NeedsApproval, status("{\"state\":\"needs-approval\"}"))
        assertEquals(SystemExtensionStatus.NotInstalled, status("{\"state\":\"not-installed\",\"code\":\"error\"}"))
        assertEquals(SystemExtensionStatus.RestartRequired, status("{\"state\":\"restart-required\"}"))
    }

    @Test
    fun `an ad-hoc build says so instead of doing nothing`() {
        val s = assertIs<SystemExtensionStatus.Unsupported>(status("{\"state\":\"unsupported\",\"code\":\"adhoc-signature\"}"))
        assertTrue("not signed with a Developer ID" in s.reason, s.reason)
        assertTrue("MobiDeck Beta" in s.reason)
        val e = assertIs<SystemExtensionStatus.Unsupported>(status("{\"state\":\"unsupported\",\"code\":\"missing-entitlement\"}"))
        assertTrue("entitlement" in e.reason)
        assertEquals(
            SystemExtensionStatus.Unsupported("This build of MobiDeck Beta has no camera extension inside."),
            status("{\"state\":\"unsupported\",\"code\":\"no-extension\"}"),
        )
    }

    @Test
    fun `failures carry user-facing messages`() {
        assertEquals(
            SystemExtensionStatus.Failed("Move “MobiDeck Beta” to the Applications folder, open it from there, and try again."),
            status("{\"state\":\"failed\",\"code\":\"not-in-applications\",\"detail\":\"raw\"}"),
        )
        assertEquals(SystemExtensionStatus.Failed("macOS did not answer in time. Try again."), status("{\"state\":\"failed\",\"code\":\"timeout\"}"))
        assertEquals(
            SystemExtensionStatus.Failed("macOS rejected the camera extension's signature: bad team"),
            status("{\"state\":\"failed\",\"code\":\"signature-invalid\",\"detail\":\"bad team\"}"),
        )
        assertEquals(SystemExtensionStatus.Failed("Something odd"), status("{\"state\":\"failed\",\"code\":\"error\",\"detail\":\"Something odd\"}"))
        assertEquals(SystemExtensionStatus.Failed("The camera extension request failed."), status("{\"state\":\"failed\"}"))
        assertIs<SystemExtensionStatus.Failed>(status(null), "no answer is a failure, never a silent no-op")
        // A helper macOS will not launch never answers: the card points at the route that works, not only "try again".
        assertTrue("OBS route" in (status(null) as SystemExtensionStatus.Failed).message)
    }

    // ---- activator ----

    private fun activator(status: ScriptedHelperCommand, activate: ScriptedHelperCommand = status, open: ScriptedHelperCommand = status, io: kotlin.coroutines.CoroutineContext) =
        MacSystemExtensionActivator(helper, name, status, activate, open, io)

    @Test
    fun `refresh asks the helper for its status`() = runTest {
        val commands = ScriptedHelperCommand(mutableMapOf("status" to "{\"state\":\"not-installed\"}"))
        val activator = activator(commands, io = UnconfinedTestDispatcher(testScheduler))
        assertEquals(SystemExtensionStatus.Unknown, activator.status.value)
        activator.refresh()
        assertEquals(SystemExtensionStatus.NotInstalled, activator.status.value)
        assertEquals(listOf(listOf(helper.toString(), "status")), commands.ran)
    }

    @Test
    fun `activate goes through Activating to the helper's answer`() = runTest {
        val seenWhileRunning = mutableListOf<SystemExtensionStatus>()
        lateinit var activator: MacSystemExtensionActivator
        val commands = object : dev.youdroid.mobideck.desktop.server.settings.ShortCommand {
            val ran = mutableListOf<List<String>>()
            override fun run(argv: List<String>): String {
                ran += argv
                seenWhileRunning += activator.status.value
                return "{\"state\":\"needs-approval\"}"
            }
        }
        activator = MacSystemExtensionActivator(helper, name, commands, commands, commands, UnconfinedTestDispatcher(testScheduler))
        activator.activate()
        assertEquals(listOf<SystemExtensionStatus>(SystemExtensionStatus.Activating), seenWhileRunning)
        assertEquals(SystemExtensionStatus.NeedsApproval, activator.status.value)
        assertEquals(listOf(helper.toString(), "activate"), commands.ran.single())
    }

    @Test
    fun `a second activate while one is in flight is ignored`() = runTest {
        val commands = ScriptedHelperCommand(mutableMapOf("activate" to "{\"state\":\"active\"}"))
        val activator = activator(commands, io = StandardTestDispatcher(testScheduler))
        // Runs eagerly up to the helper call on the (not yet advanced) IO dispatcher.
        val first = async(UnconfinedTestDispatcher(testScheduler)) { activator.activate() }
        assertEquals(SystemExtensionStatus.Activating, activator.status.value)
        activator.activate()
        first.await()
        assertEquals(1, commands.ran.count { it.last() == "activate" })
        assertEquals(SystemExtensionStatus.Active, activator.status.value)
    }

    @Test
    fun `kept-newer re-checks the status instead of showing an error`() = runTest {
        val commands = ScriptedHelperCommand(
            mutableMapOf(
                "activate" to "{\"state\":\"failed\",\"code\":\"kept-newer\",\"detail\":\"1.2\"}",
                "status" to "{\"state\":\"active\"}",
            ),
        )
        val activator = activator(commands, io = UnconfinedTestDispatcher(testScheduler))
        activator.activate()
        assertEquals(SystemExtensionStatus.Active, activator.status.value)
        assertEquals(listOf("activate", "status"), commands.ran.map { it.last() })
    }

    @Test
    fun `a crashed helper is a failure`() = runTest {
        val activator = activator(ScriptedHelperCommand(), io = UnconfinedTestDispatcher(testScheduler))
        activator.activate()
        assertIs<SystemExtensionStatus.Failed>(activator.status.value)
    }

    @Test
    fun `approval opens the Login Items and Extensions pane`() = runTest {
        val open = ScriptedHelperCommand()
        val activator = activator(ScriptedHelperCommand(), open = open, io = UnconfinedTestDispatcher(testScheduler))
        activator.openApprovalSettings()
        assertEquals(listOf("/usr/bin/open", "x-apple.systempreferences:com.apple.LoginItems-Settings.extension"), open.ran.single())
    }

    // ---- which activator ----

    private val launcher = "/Applications/MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta"

    @Test
    fun `the real activator only in a Mac bundle that carries the helper and the extension`() {
        val all: (Path) -> Boolean = { true }
        assertIs<MacSystemExtensionActivator>(CameraSystemExtension.activatorFor(Platform.Mac, name, launcher, all))

        val windows = CameraSystemExtension.activatorFor(Platform.Windows, name, launcher, all)
        assertEquals(SystemExtensionStatus.Unsupported("The MobiDeck Camera extension is for macOS."), windows.status.value)

        val dev = CameraSystemExtension.activatorFor(Platform.Mac, name, "/usr/bin/java", all)
        assertIs<NoSystemExtensionActivator>(dev)

        val noExtension = CameraSystemExtension.activatorFor(Platform.Mac, name, launcher) { it != CameraSystemExtension.extensionIn(app) }
        assertEquals(SystemExtensionStatus.Unsupported("This build of MobiDeck Beta has no camera extension inside."), noExtension.status.value)
        val noHelper = CameraSystemExtension.activatorFor(Platform.Mac, name, launcher) { it != helper }
        assertIs<NoSystemExtensionActivator>(noHelper)
    }

    @Test
    fun `the bundle layout matches the embed script`() {
        assertEquals(Paths.get("/Applications/MobiDeck Beta.app/Contents/MacOS/mobideck-sysext"), helper)
        assertEquals(
            Paths.get("/Applications/MobiDeck Beta.app/Contents/Library/SystemExtensions/dev.youdroid.mobideck.camera.extension.systemextension"),
            CameraSystemExtension.extensionIn(app),
        )
    }
}
