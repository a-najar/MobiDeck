package dev.youdroid.mobideck.desktop.app.firewall

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** Phase 7 WIN-PACKAGING: `<home>/desktop-firewall.json` in a temp folder (never the real ~/.mobideck). */
class FileFirewallPromptsTest {
    private val home: Path = Files.createTempDirectory("firewall-prompts")
    private val file: Path = home.resolve(FileFirewallPrompts.FILE_NAME)

    @AfterTest
    fun tearDown() = home.toFile().deleteRecursively().let { }

    @Test
    fun `nothing answered on a first run, then remembered per rule across instances`() = runTest {
        val prompts = FileFirewallPrompts(home)
        assertFalse(prompts.answered("MobiDeck Beta (TCP 7711)"))
        assertFalse(Files.exists(file)) // a read writes nothing

        prompts.remember("MobiDeck Beta (TCP 7711)")
        prompts.remember("MobiDeck Beta (TCP 7711)")
        prompts.remember("MobiDeck (TCP 7710)")

        val again = FileFirewallPrompts(home)
        assertTrue(again.answered("MobiDeck Beta (TCP 7711)") && again.answered("MobiDeck (TCP 7710)"))
        assertFalse(again.answered("MobiDeck Beta (TCP 7799)"))
        val json = Json.parseToJsonElement(Files.readString(file)) as JsonObject
        assertEquals("1", json["version"]!!.jsonPrimitive.content)
        assertEquals(listOf("MobiDeck Beta (TCP 7711)", "MobiDeck (TCP 7710)"), json["answeredPrompts"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `unknown keys survive a rewrite`() = runTest {
        Files.writeString(file, """{"version":1,"answeredPrompts":["A (TCP 1)"],"futureKey":{"x":true}}""")
        FileFirewallPrompts(home).remember("B (TCP 2)")
        val json = Json.parseToJsonElement(Files.readString(file)) as JsonObject
        assertEquals("""{"x":true}""", json["futureKey"].toString())
        assertEquals(listOf("A (TCP 1)", "B (TCP 2)"), json["answeredPrompts"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `a file that is not a JSON object is left alone`() = runTest {
        Files.writeString(file, "not json")
        val prompts = FileFirewallPrompts(home)
        assertFalse(prompts.answered("A (TCP 1)"))
        prompts.remember("A (TCP 1)")
        assertEquals("not json", Files.readString(file))
    }
}
