package dev.youdroid.mobideck.desktop.server.input

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest

// Port of desktop-companion/src/remote-input/helper-process.test.ts.
class HelperProcessTest {
    private val spec = SpawnSpec("/bin/fake", listOf("x"), mapOf("A" to "1"))

    @Test
    fun `starts lazily, once, and matches replies to commands in order`() = runTest {
        val fake = FakeHelperSpawner { if (it == "b l d") "ax" else "ok $it" }
        val helper = HelperProcess(spec, fake)
        assertEquals(0, fake.specs.size)
        val replies = listOf("m 1 2", "b l d", "s 0 3").map { helper.send(it) }
        assertEquals(listOf(HelperReply.Ok("m 1 2"), HelperReply.AccessibilityBlocked, HelperReply.Ok("s 0 3")), replies)
        assertEquals(listOf(spec), fake.specs)
        helper.close()
    }

    @Test
    fun `handles replies split across and merged into chunks`() = runTest {
        val fake = FakeHelperSpawner { null }
        val helper = HelperProcess(spec, fake)
        val a = async(start = CoroutineStart.UNDISPATCHED) { helper.send("p") }
        val b = async(start = CoroutineStart.UNDISPATCHED) { helper.send("p") }
        val child = fake.current()!!
        child.emitStdout("o")
        child.emitStdout("k\nerr no")
        child.emitStdout("pe\n")
        assertEquals(HelperReply.Ok(""), a.await())
        assertEquals(HelperReply.Error("nope"), b.await())
        helper.close()
    }

    @Test
    fun `rejects lines containing newlines`() = runTest {
        val fake = FakeHelperSpawner()
        assertIs<HelperReply.Error>(HelperProcess(spec, fake).send("p\nm 1 1"))
        assertEquals(0, fake.lines.size)
    }

    @Test
    fun `fails pending commands when the helper exits and restarts on the next command`() = runTest {
        val fake = FakeHelperSpawner { null }
        val helper = HelperProcess(spec, fake)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { helper.send("m 1 1") }
        fake.current()!!.exit()
        assertIs<HelperReply.Error>(pending.await())
        val next = async(start = CoroutineStart.UNDISPATCHED) { helper.send("p") }
        fake.children[1].emitStdout("ok\n")
        assertIs<HelperReply.Ok>(next.await())
        assertEquals(2, fake.children.size)
        helper.close()
    }

    @Test
    fun `gives up respawning after repeated crashes inside the window`() = runTest {
        var now = 0L
        val fake = FakeHelperSpawner { null }
        val helper = HelperProcess(spec, fake, maxRestarts = 2, restartWindowMs = 1000, clock = { now })
        repeat(2) {
            val pending = async(start = CoroutineStart.UNDISPATCHED) { helper.send("p") }
            fake.current()!!.exit()
            pending.await()
        }
        assertEquals(HelperReply.Error(HelperProcess.HELPER_UNAVAILABLE), helper.send("p"))
        assertEquals(2, fake.children.size)
        now = 5000 // the window has passed
        val next = async(start = CoroutineStart.UNDISPATCHED) { helper.send("p") }
        fake.children[2].emitStdout("ok\n")
        assertIs<HelperReply.Ok>(next.await())
        helper.close()
    }

    @Test
    fun `a deliberate close resets the restart budget, so switching on again starts a fresh helper`() = runTest {
        val fake = FakeHelperSpawner { "ok" }
        val helper = HelperProcess(spec, fake, maxRestarts = 2, restartWindowMs = 30_000, clock = { 0L })
        repeat(4) {
            assertIs<HelperReply.Ok>(helper.send("p"), "start ${it + 1}")
            helper.close()
        }
        assertEquals(4, fake.children.size)
        assertTrue(fake.children.all { it.ended }, "each close ends the helper's stdin")
    }

    @Test
    fun `the gate is asked under the lock - refused sends nothing, and letting go never starts a helper`() = runTest {
        val fake = FakeHelperSpawner { "ok" }
        val helper = HelperProcess(spec, fake)
        assertEquals(HelperReply.Refused, helper.send("m 1 2") { SendGate.Refuse })
        assertEquals(HelperReply.Ok(""), helper.send("b l u") { SendGate.OnlyToRunningHelper })
        assertEquals(0, fake.specs.size, "no helper started while off")
        assertIs<HelperReply.Ok>(helper.send("m 1 2"))
        assertIs<HelperReply.Ok>(helper.send("b l u") { SendGate.OnlyToRunningHelper })
        assertEquals(listOf("m 1 2", "b l u"), fake.lines, "a running helper still gets the release")
        helper.close()
        assertEquals(HelperReply.Refused, helper.send("m 1 2") { SendGate.Refuse })
        assertEquals(1, fake.specs.size, "closed and switched off: no fresh helper")
    }

    @Test
    fun `times out a silent helper, kills it, and starts fresh`() = runTest {
        val fake = FakeHelperSpawner { null }
        val helper = HelperProcess(spec, fake, replyTimeoutMs = 10)
        assertEquals(HelperReply.Error("Remote input helper did not answer"), helper.send("p"))
        assertTrue(fake.children[0].killed)
        val next = async(start = CoroutineStart.UNDISPATCHED) { helper.send("p") }
        fake.children[1].emitStdout("ok\n")
        assertIs<HelperReply.Ok>(next.await())
        helper.close()
    }

    @Test
    fun `close ends stdin and fails pending`() = runTest {
        val fake = FakeHelperSpawner { null }
        val helper = HelperProcess(spec, fake)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { helper.send("b l d") }
        val child = fake.current()!!
        helper.close()
        assertTrue(child.ended)
        assertIs<HelperReply.Error>(pending.await())
    }

    @Test
    fun `reports an unavailable helper when spawning throws`() = runTest {
        val helper = HelperProcess(spec, { _, _ -> throw IOException("ENOENT") })
        assertEquals(HelperReply.Error(HelperProcess.HELPER_UNAVAILABLE), helper.send("p"))
    }

    @Test
    fun `a broken stdin pipe fails the command instead of crashing, and the next one starts fresh`() = runTest {
        val fake = FakeHelperSpawner()
        val helper = HelperProcess(spec, fake)
        assertIs<HelperReply.Ok>(helper.send("p"))
        fake.current()!!.brokenPipe = true
        assertEquals(HelperReply.Error("Remote input helper stopped"), helper.send("p"))
        assertIs<HelperReply.Ok>(helper.send("p"))
        assertEquals(2, fake.children.size)
        helper.close()
    }

    @Test
    fun `a real child that closed its stdin fails commands without crashing`() = runBlocking {
        if (Platform.current() == Platform.Windows) return@runBlocking
        // A harmless real process: closes stdin and idles (no OS input involved).
        val helper = HelperProcess(SpawnSpec("/bin/sh", listOf("-c", "exec 0<&-; sleep 3")), SystemHelperSpawner, replyTimeoutMs = 1_000)
        val replies = List(3) { helper.send("p") }
        replies.forEach { assertIs<HelperReply.Error>(it) }
        helper.close()
    }

    @Test
    fun `the real mac helper answers ping in dry run`() = runBlocking {
        if (Platform.current() != Platform.Mac) return@runBlocking
        // MD_INPUT_DRY_RUN: the JXA helper builds events but never posts them; ping posts nothing anyway.
        val backend = HelperInputBackend(Platform.Mac, dryRun = true)
        try {
            assertEquals(HelperReply.Ok("dry"), backend.send(InputCommand.Ping))
        } finally {
            backend.close()
        }
    }
}
