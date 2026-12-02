package dev.youdroid.mobideck.desktop.server.companion

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.DryRunActionRunner
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.discovery.JmDnsDiscovery
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

class SystemEdgesTest {
    private class RecordingLogger : ServerLogger {
        val lines = mutableListOf<String>()

        override fun info(message: String) {
            lines += message
        }

        override fun warn(message: String) {
            lines += "warn: $message"
        }

        override fun error(message: String) {
            lines += "error: $message"
        }
    }

    @Test
    fun `the bundled example profile passes the full action validator`() {
        val example = Json.parseToJsonElement(DesktopCompanion.bundledExampleProfile())
        val result = validateProfileConfig(example, ReferenceActionValidator)
        assertIs<ConfigResult.Ok>(result, (result as? ConfigResult.Invalid)?.errors.toString())
    }

    @Test
    fun `content rules reach the profile loader with their path`() {
        val errors = mutableListOf<ValidationError>()
        val bad = Json.parseToJsonElement("""{"type":"hotkey","keys":["cmd","notakey"]}""")
        assertNull(ReferenceActionValidator.validate(bad, "pages[0].keys[1].action", errors))
        assertTrue(errors.isNotEmpty())
        assertTrue(errors.all { it.path.startsWith("pages[0].keys[1].action") }, errors.toString())

        val good = Json.parseToJsonElement("""{"type":"openUrl","url":"https://example.com"}""")
        assertEquals<Any?>(good, ReferenceActionValidator.validate(good, "action", mutableListOf()))
    }

    @Test
    fun `dry-run edges build real commands, log instead of running, and skip input on unsupported platforms`() = runTest {
        val logger = RecordingLogger()
        val scope = CoroutineScope(Job())
        val edges = systemEdges(dryRun = true, logger = logger, platform = Platform.Unsupported, scope = scope)

        assertIs<ReferenceCommandBuilder>(edges.commandBuilder)
        assertIs<DryRunActionRunner>(edges.actionRunner)
        assertIs<JmDnsDiscovery>(edges.discovery)
        assertSame(ReferenceActionValidator, edges.actionValidator)
        assertNull(edges.inputInjector)

        val result = edges.actionRunner.run(listOf(Command("/usr/bin/open", listOf("https://example.com"))))
        assertTrue(result.ok)
        assertEquals(1, logger.lines.size)
        assertTrue(logger.lines.single().startsWith("dry run: /usr/bin/open"), logger.lines.toString())
        scope.cancel()
    }

    @Test
    fun `supported platforms get the input helper`() {
        val scope = CoroutineScope(Job())
        val edges = systemEdges(dryRun = true, logger = ServerLogger.SILENT, platform = Platform.Mac, scope = scope)
        assertNotNull(edges.inputInjector)
        edges.inputInjector?.close()
        scope.cancel()
    }
}
