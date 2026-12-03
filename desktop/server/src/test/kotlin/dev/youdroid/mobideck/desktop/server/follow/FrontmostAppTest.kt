package dev.youdroid.mobideck.desktop.server.follow

import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeLineSpawner
import dev.youdroid.mobideck.desktop.server.fakes.ManualRestartTimer
import dev.youdroid.mobideck.desktop.server.strip.HelperScripts
import dev.youdroid.mobideck.desktop.server.strip.LineWatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of desktop-companion/src/strip/frontmost.test.ts (and the line-process restart rules). */
class FrontmostAppTest {
    private val safari = """{"name":"Safari","bundleId":"com.apple.Safari","path":"/Applications/Safari.app","pid":11}"""
    private val notes = """{"name":"Notes","bundleId":"com.apple.Notes","path":"/System/Applications/Notes.app","pid":12}"""

    @Test
    fun `commands are constant scripts (macOS JXA loop, Windows PowerShell loop)`() {
        assertEquals(
            Command("/usr/bin/osascript", listOf("-l", "JavaScript", "-e", FrontmostScripts.MAC_FRONTMOST_JXA)),
            FrontmostScripts.frontmostCommand(Platform.Mac),
        )
        assertEquals(FrontmostScripts.WINDOWS_FRONTMOST_SCRIPT, PowerShell.scriptOf(FrontmostScripts.frontmostCommand(Platform.Windows)!!))
        assertNull(FrontmostScripts.frontmostCommand(Platform.Unsupported))
        assertTrue("frontmostApplication" in FrontmostScripts.MAC_FRONTMOST_JXA)
        assertTrue("runUntilDate" in FrontmostScripts.MAC_FRONTMOST_JXA) // spins the run loop so app switches are seen
        // Helpers end with MobiDeck, even after a crash.
        assertTrue("while (!mdParentGone())" in FrontmostScripts.MAC_FRONTMOST_JXA)
        assertTrue("getppid" in FrontmostScripts.MAC_FRONTMOST_JXA)
        assertTrue("MD_PARENT_PID" in FrontmostScripts.WINDOWS_FRONTMOST_SCRIPT)
        assertEquals(ProcessHandle.current().pid().toString(), FrontmostScripts.frontmostCommand(Platform.Windows)!!.env["MD_PARENT_PID"])
        assertTrue("GetForegroundWindow" in FrontmostScripts.WINDOWS_FRONTMOST_SCRIPT)
        assertFalse("\${" in FrontmostScripts.MAC_FRONTMOST_JXA, "no unexpanded Kotlin template")
        assertTrue("ConvertTo-Json" in FrontmostScripts.WINDOWS_FRONTMOST_SCRIPT && HelperScripts.POWERSHELL_PARENT_GONE in FrontmostScripts.WINDOWS_FRONTMOST_SCRIPT)
    }

    @Test
    fun `parses helper lines and rejects garbage`() {
        assertEquals(FrontmostAppInfo("Safari", "com.apple.Safari", "/Applications/Safari.app", pid = 11), FrontmostScripts.parseFrontmostLine(safari))
        assertEquals(
            FrontmostAppInfo("Google Chrome", path = "C:\\x\\chrome.exe", exe = "chrome", pid = 5),
            FrontmostScripts.parseFrontmostLine("""{"name":"Google Chrome","exe":"chrome","path":"C:\\x\\chrome.exe","pid":5}"""),
        )
        assertEquals(FrontmostAppInfo("foo", exe = "foo"), FrontmostScripts.parseFrontmostLine("""{"exe":"foo"}"""))
        assertEquals(FrontmostAppInfo("Safari"), FrontmostScripts.parseFrontmostLine("""{"name":"Safari","bundleId":"","path":"","pid":1.5}"""))
        assertNull(FrontmostScripts.parseFrontmostLine("not json"))
        assertNull(FrontmostScripts.parseFrontmostLine("""{"name":""}"""))
        assertNull(FrontmostScripts.parseFrontmostLine("null"))
        assertNull(FrontmostScripts.parseFrontmostLine("""{"name":"${"x".repeat(257)}"}"""))
    }

    @Test
    fun `recognises MobiDeck itself by pid or bundle id`() {
        assertTrue(isSelf(FrontmostAppInfo("Electron", pid = 42), ownPid = 42))
        assertTrue(isSelf(FrontmostAppInfo("MobiDeck", "dev.youdroid.mobideck.companion"), ownPid = 1))
        assertTrue(isSelf(FrontmostAppInfo("MobiDeck", "dev.youdroid.mobideck.companion.beta"), ownPid = 1))
        assertFalse(isSelf(FrontmostAppInfo("Safari", pid = 7), ownPid = 42))
    }

    @Test
    fun `sameApp ignores the pid`() {
        assertTrue(sameApp(FrontmostAppInfo("Safari", pid = 1), FrontmostAppInfo("Safari", pid = 2)))
        assertFalse(sameApp(FrontmostAppInfo("Safari"), FrontmostAppInfo("Safari", "com.apple.Safari")))
        assertTrue(sameApp(null, null))
        assertFalse(sameApp(FrontmostAppInfo("Safari"), null))
    }

    @Test
    fun `emits only on change, ignores MobiDeck (keeping the previous app), and stops cleanly`() {
        val spawner = FakeLineSpawner()
        val source = ProcessFrontmostApp(Platform.Mac, spawner = spawner, timer = ManualRestartTimer(), ignore = { it.name == "MobiDeck" })
        assertTrue(source.supported)
        val seen = mutableListOf<FrontmostAppInfo>()
        source.start { seen += it }
        val proc = spawner.procs.single()
        proc.line(safari)
        proc.line(safari)
        proc.line("""{"name":"MobiDeck","pid":1}""")
        proc.line(safari) // back from MobiDeck to the same app: not a change
        proc.line("garbage")
        proc.line(notes)
        assertEquals(listOf("Safari", "Notes"), seen.map { it.name })
        source.stop()
        assertTrue(proc.killed)
        proc.line(safari)
        assertEquals(2, seen.size, "no events after stop")
        assertFalse(ProcessFrontmostApp(Platform.Unsupported, spawner = spawner).supported)
    }

    @Test
    fun `restarts a helper that dies while active, with backoff, and not after stop`() {
        val spawner = FakeLineSpawner()
        val timer = ManualRestartTimer()
        val warnings = mutableListOf<String>()
        val lines = mutableListOf<String>()
        val watcher = LineWatcher(Command("x", emptyList()), spawner, onLine = { lines += it }, warn = { warnings += it }, name = "Test", restartMs = 5, timer = timer)
        watcher.start()
        watcher.start() // idempotent
        assertEquals(1, spawner.procs.size)
        spawner.procs[0].exit("exited with 1")
        assertEquals(1, spawner.procs.size)
        assertEquals(listOf(5L), timer.delays)
        timer.runDue()
        assertEquals(2, spawner.procs.size)
        assertTrue(warnings[0].startsWith("Test stopped (exited with 1)"), warnings.toString())
        spawner.procs[1].exit()
        assertEquals(listOf(10L), timer.delays, "backoff doubles")
        timer.runDue()
        spawner.procs[2].line("ok") // a working helper resets the backoff
        spawner.procs[0].line("stale") // an older process is ignored
        assertEquals(listOf("ok"), lines)
        spawner.procs[2].exit()
        assertEquals(listOf(5L), timer.delays)
        watcher.stop()
        assertEquals(0, timer.pending, "a stop cancels the pending restart")
        timer.runDue()
        assertEquals(3, spawner.procs.size)
        spawner.procs[2].exit()
        assertEquals(0, timer.pending)
    }
}
