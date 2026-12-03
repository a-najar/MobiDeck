package dev.youdroid.mobideck.desktop.server.input

import java.io.IOException

/**
 * A fake helper child process (port of desktop-companion/src/testing/remote-input-fakes.ts).
 * Records every stdin line and answers with `reply(line)` — never runs anything.
 */
class FakeHelperSpawner(private val reply: (String) -> String? = { "ok" }) : HelperSpawner {
    val specs: MutableList<SpawnSpec> = java.util.Collections.synchronizedList(mutableListOf())
    val lines: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    val children: MutableList<FakeChild> = java.util.Collections.synchronizedList(mutableListOf())

    /** The live child, if any. */
    fun current(): FakeChild? = children.lastOrNull { !it.ended && !it.killed }

    override fun spawn(spec: SpawnSpec, events: HelperEvents): HelperChild {
        specs += spec
        return FakeChild(events).also { children += it }
    }

    inner class FakeChild(private val events: HelperEvents) : HelperChild {
        var ended = false
            private set
        var killed = false
            private set
        var brokenPipe = false
        private var alive = true

        override fun writeLine(line: String) {
            if (brokenPipe) throw IOException("Broken pipe")
            lines += line
            reply(line)?.let { emitStdout("$it\n") }
        }

        override fun endInput() {
            ended = true
            exit()
        }

        override fun kill() {
            killed = true
            exit()
        }

        fun emitStdout(text: String) {
            if (alive) events.onStdout(text)
        }

        fun exit() {
            if (!alive) return
            alive = false
            events.onExit()
        }
    }
}
