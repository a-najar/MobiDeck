package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.clipboard.NoClipboard
import dev.youdroid.mobideck.desktop.server.companion.CompanionEdges
import dev.youdroid.mobideck.desktop.server.companion.windowsEdges
import dev.youdroid.mobideck.desktop.server.fakes.FakeLineSpawner
import dev.youdroid.mobideck.desktop.server.fakes.ManualRestartTimer
import dev.youdroid.mobideck.desktop.server.fakes.ScriptedWindowsProcess
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.images.ImageLoadException
import dev.youdroid.mobideck.desktop.server.images.ImageSource
import dev.youdroid.mobideck.desktop.server.input.ClickState
import dev.youdroid.mobideck.desktop.server.input.FakeHelperSpawner
import dev.youdroid.mobideck.desktop.server.input.Modifier
import dev.youdroid.mobideck.desktop.server.input.PointerButton
import dev.youdroid.mobideck.desktop.server.live.ToggleBuiltinId
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.strip.LevelsReading
import dev.youdroid.mobideck.desktop.server.strip.SliderId
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The Windows edges end to end on macOS: every slot of [windowsEdges] built with fakes for each
 * process seam (ScriptedWindowsProcess for the short processes, FakeHelperSpawner for the SendInput
 * helper, FakeLineSpawner for the monitors). Nothing here starts a process or touches the OS.
 */
class WindowsEdgesTest {
    private val scope = CoroutineScope(Job())
    private val process = ScriptedWindowsProcess()
    private val helpers = FakeHelperSpawner()
    private val lines = FakeLineSpawner()
    private val logged = mutableListOf<String>()
    private val logger = object : ServerLogger {
        override fun info(message: String) {
            logged += message
        }

        override fun warn(message: String) {
            logged += message
        }

        override fun error(message: String) {
            logged += message
        }
    }

    @AfterTest
    fun tearDown() = scope.cancel()

    private fun edges(dryRun: Boolean = false, process: WindowsProcess = this.process): CompanionEdges = windowsEdges(
        dryRun = dryRun,
        logger = logger,
        scope = scope,
        process = process,
        helpers = helpers,
        lines = lines,
        restartTimer = ManualRestartTimer(),
        transferClipboard = { NoClipboard },
    )

    private fun action(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private suspend fun CompanionEdges.press(json: String) {
        val built = assertIs<BuildResult.Ok>(commandBuilder.build(action(json), platform))
        assertTrue(actionRunner.run(built.commands).ok)
    }

    @Test
    fun `building the Windows edges starts nothing`() {
        edges()
        assertTrue(process.requests.isEmpty())
        assertTrue(helpers.specs.isEmpty())
        assertTrue(lines.procs.isEmpty())
    }

    @Test
    fun `key actions run the reference scripts through the process edge, values only in env`() = runBlocking {
        val edges = edges()
        edges.press("""{"type":"hotkey","keys":["ctrl","shift","escape"]}""")
        edges.press("""{"type":"text","text":"say \"hi\" 👍🏽"}""")
        edges.press("""{"type":"openApp","app":"C:\\ProgramData\\Microsoft\\Windows\\Start Menu\\Programs\\Spotify.lnk"}""")
        edges.press("""{"type":"media","command":"next"}""")
        edges.press("""{"type":"openUrl","url":"https://example.com/"}""")
        edges.press("""{"type":"meeting","command":"toggleMute","app":"teams"}""")
        assertEquals(
            listOf(
                WindowsScripts.SEND_KEYS.source,
                WindowsScripts.SEND_KEYS.source,
                WindowsScripts.START_APP.source,
                "(New-Object -ComObject WScript.Shell).SendKeys([char]176)",
                WindowsScripts.MEETING.source,
            ),
            process.scripts,
        )
        val env = process.commands.map { it.env }
        assertEquals("^+{ESC}", env[0]["MD_KEYS"])
        assertEquals("say \"hi\" 👍🏽", env[1]["MD_KEYS"])
        assertEquals("C:\\ProgramData\\Microsoft\\Windows\\Start Menu\\Programs\\Spotify.lnk", env[2]["MD_APP"])
        assertEquals(listOf("url.dll,FileProtocolHandler", "https://example.com/"), process.commands[4].args)
        assertEquals("""[{"p":["ms-teams","Teams"],"k":"^+m"}]""", env[5]["MD_TARGETS"])
        assertTrue(process.requests.all { it.timeoutMs == 15_000L }, "the action runner's 15 s per command")
    }

    @Test
    fun `a failed or missing PowerShell reads as the action runner's messages`() = runBlocking {
        val edges = edges()
        process.answer(WindowsScripts.START_APP, ProcessResult.failed(1, "Start-Process : This command cannot be run\r\nmore"))
        val built = assertIs<BuildResult.Ok>(edges.commandBuilder.build(action("""{"type":"openApp","app":"nope"}"""), edges.platform))
        assertEquals("Action failed: Start-Process : This command cannot be run", edges.actionRunner.run(built.commands).message)
        process.fallback = ProcessResult.NOT_STARTED
        val keys = assertIs<BuildResult.Ok>(edges.commandBuilder.build(action("""{"type":"text","text":"x"}"""), edges.platform))
        assertEquals("Required system tool not found on this computer", edges.actionRunner.run(keys.commands).message)
        process.fallback = ProcessResult(exitCode = null, timedOut = true)
        assertEquals("Action timed out", edges.actionRunner.run(keys.commands).message)
    }

    @Test
    fun `a dry run posts nothing - actions are only logged and the helper skips SendInput`() = runBlocking {
        val edges = edges(dryRun = true)
        edges.press("""{"type":"text","text":"secret"}""")
        edges.levelControl.apply(SliderId.Volume, 0.5, 0.2)
        assertTrue(process.requests.isEmpty(), "no PowerShell started")
        assertTrue(logged.none { "secret" in it }, "typed text never reaches the log")
        assertTrue(assertNotNull(edges.inputInjector).pointer(4.0, 0.0).ok)
        assertEquals(mapOf("MD_INPUT_DRY_RUN" to "1"), helpers.specs.single().env)
        assertNull(edges.downloads, "a dry run keeps received files in the data folder")
    }

    @Test
    fun `remote input - one PowerShell SendInput helper fed stdin lines`() = runBlocking {
        val input = assertNotNull(edges().inputInjector)
        assertTrue(input.pointer(3.0, -2.0).ok)
        assertTrue(input.scroll(0.0, 40.0).ok)
        assertTrue(input.click(PointerButton.Middle, ClickState.Down).ok)
        assertTrue(input.click(PointerButton.Middle, ClickState.Up).ok)
        assertTrue(input.typeKey("c", listOf(Modifier.Ctrl)).ok)
        assertTrue(input.typeKey("tab", listOf(Modifier.Alt, Modifier.Shift)).ok)
        val text = "héllo \"world\"\n\t\$(rm -rf) 👍🏽"
        assertTrue(input.typeText(text).ok)

        val spec = helpers.specs.single()
        assertEquals("powershell.exe", spec.file)
        assertEquals(WindowsScripts.INPUT_HELPER.source, PowerShell.scriptOf(dev.youdroid.mobideck.desktop.server.actions.Command(spec.file, spec.args)))
        assertEquals(emptyMap(), spec.env, "a real run: SendInput posts")
        assertEquals(listOf("m 3 -2", "s 0 40", "b m d", "b m u", "k 67 17", "k 9 18,16"), helpers.lines.take(6))
        val typed = helpers.lines[6]
        assertTrue(typed.startsWith("t "))
        assertEquals(text, Base64.getDecoder().decode(typed.removePrefix("t ")).toString(Charsets.UTF_8))
    }

    @Test
    fun `remote input reports the helper's errors`() = runBlocking {
        val failing = FakeHelperSpawner { line -> if (line.startsWith("m ")) "err SendInput failed" else "ok" }
        val edges = windowsEdges(false, logger, scope, process = process, helpers = failing, lines = lines, transferClipboard = { NoClipboard })
        val input = assertNotNull(edges.inputInjector)
        val move = input.pointer(1.0, 1.0)
        assertFalse(move.ok)
        assertEquals("SendInput failed", move.message)
    }

    @Test
    fun `volume and brightness - the monitor is one PowerShell loop, setters one process each`() = runBlocking {
        val edges = edges()
        val seen = mutableListOf<LevelsReading>()
        edges.levelControl.start { seen += it }
        val monitor = lines.procs.single()
        assertEquals(WindowsScripts.LEVELS.source, PowerShell.scriptOf(monitor.command))
        assertEquals(ProcessHandle.current().pid().toString(), monitor.command.env["MD_PARENT_PID"])
        monitor.line("""{"volume":0.42,"brightness":null}""")
        assertEquals(listOf(mapOf(SliderId.Volume to 0.42)), seen)

        assertEquals(0.25, edges.levelControl.apply(SliderId.Volume, 0.25, 0.42), 1e-9)
        assertEquals(1.0, edges.levelControl.apply(SliderId.Brightness, 1.5, 0.5), 1e-9)
        assertEquals(listOf(WindowsScripts.SET_VOLUME.source, WindowsScripts.SET_BRIGHTNESS.source), process.scripts)
        assertEquals(listOf("0.2500", "100"), process.commands.map { it.env["MD_VALUE"] })

        process.answer(WindowsScripts.SET_BRIGHTNESS, ProcessResult.failed(1, "Get-CimInstance : Not supported"))
        assertFailsWith<IllegalStateException> { edges.levelControl.apply(SliderId.Brightness, 0.3, 0.5) }
        edges.levelControl.stop()
        assertTrue(monitor.killed)
    }

    @Test
    fun `foreground app - one PowerShell loop, a JSON line per change, MobiDeck itself ignored`() {
        val edges = edges()
        val frontmost = assertNotNull(edges.frontmostApp)
        val seen = mutableListOf<FrontmostAppInfo>()
        frontmost.start { seen += it }
        val watcher = lines.procs.single()
        assertEquals(WindowsScripts.FRONTMOST.source, PowerShell.scriptOf(watcher.command))
        watcher.line("""{"name":"Notepad","exe":"notepad","path":"C:\\Windows\\notepad.exe","pid":4242}""")
        watcher.line("""{"name":"Notepad","exe":"notepad","path":"C:\\Windows\\notepad.exe","pid":4243}""")
        watcher.line("""{"name":"MobiDeck","exe":"MobiDeck Beta","path":"C:\\x.exe","pid":${ProcessHandle.current().pid()}}""")
        watcher.line("""{"name":"Microsoft Teams","exe":"ms-teams","pid":7}""")
        assertEquals(listOf("notepad", "ms-teams"), seen.map { it.exe })
        assertEquals("C:\\Windows\\notepad.exe", seen[0].path)
        frontmost.stop()
    }

    @Test
    fun `clipboard history - an -STA PowerShell read per poll, concealed copies never read`() = runBlocking {
        val clipboard = edges().clipboard
        assertTrue(clipboard.canPollHistory)
        assertEquals(2_000L, clipboard.pollIntervalMs)
        process.answer(
            WindowsScripts.CLIPBOARD,
            ProcessResult.succeeded("{\"text\":\"hé \\\"q\\\" 👍\"}\r\n"),
            ProcessResult.succeeded("{\"concealed\":true}"),
            ProcessResult.succeeded("{\"tooLong\":true}"),
        )
        assertEquals("hé \"q\" 👍", clipboard.poll(null, 2_000).text)
        assertNull(clipboard.readText(), "a password manager's copy")
        assertTrue(clipboard.poll(null, 2_000).tooLong)
        val request = process.requests.first()
        assertTrue(PowerShell.isSta(request.command))
        assertEquals(mapOf("MD_MAX" to "2000"), request.command.env)
        assertEquals(5_000L, request.timeoutMs)
    }

    @Test
    fun `clipboard history - a failed or garbled read is an error, retried next tick`() {
        val clipboard = edges().clipboard
        process.answer(WindowsScripts.CLIPBOARD, ProcessResult.failed(1), ProcessResult.succeeded("garbage"), ProcessResult(exitCode = null, timedOut = true))
        repeat(3) { assertFailsWith<java.io.IOException> { runBlocking { clipboard.poll(null, 2_000) } } }
    }

    @Test
    fun `key pictures - System Drawing writes the PNG named in MD_OUT`() = runBlocking {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
        val requests = mutableListOf<ProcessRequest>()
        val writer = WindowsProcess { request ->
            requests += request
            Files.write(Path.of(request.command.env.getValue("MD_OUT")), png)
            ProcessResult.succeeded()
        }
        val loader = edges(process = writer).imageLoader
        assertTrue(png.contentEquals(loader.load(ImageSource.App("notepad"))))
        assertTrue(png.contentEquals(loader.load(ImageSource.File("C:\\Users\\me\\Pictures\\a b.jpg"))))
        assertEquals(listOf(WindowsScripts.APP_ICON.source, WindowsScripts.IMAGE_FILE.source), requests.map { PowerShell.scriptOf(it.command) })
        assertEquals("notepad", requests[0].command.env["MD_APP"])
        assertEquals("C:\\Users\\me\\Pictures\\a b.jpg", requests[1].command.env["MD_IN"])

        process.answer(WindowsScripts.APP_ICON, ProcessResult.failed(1, "Get-Command : The term 'nope' is not recognized\r\n"))
        val failure = assertFailsWith<ImageLoadException> { edges().imageLoader.load(ImageSource.App("nope")) }
        assertEquals("Get-Command : The term 'nope' is not recognized", failure.message)
    }

    @Test
    fun `live keys - Outlook unread through PowerShell, Mute the only toggle`() = runBlocking {
        val live = edges().liveSources
        process.answer(WindowsScripts.OUTLOOK_UNREAD, ProcessResult.succeeded("7\r\n"))
        val unread = assertNotNull(live.unreadMail)
        assertNull(unread.read("Mail"), "Windows: Outlook only")
        assertEquals(7, unread.read("Outlook"))
        assertEquals(7, unread.read(null))
        assertEquals(listOf(WindowsScripts.OUTLOOK_UNREAD.source, WindowsScripts.OUTLOOK_UNREAD.source), process.scripts)
        assertNull(live.nowPlaying)

        assertTrue(assertNotNull(live.toggles[ToggleBuiltinId.Mute]).press(null).ok)
        assertEquals("(New-Object -ComObject WScript.Shell).SendKeys([char]173)", process.scripts.last())
    }

    @Test
    fun `no camera, no Accessibility on Windows`() {
        val edges = edges()
        assertNull(edges.camera)
        assertNull(edges.responsibleApp())
    }
}
