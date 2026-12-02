package dev.youdroid.mobideck.desktop.server.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class PreservingUnknownKeysTest {
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `keys this build does not know survive a rewrite`() {
        val original = obj("""{"clipboardHistory":{"enabled":false},"futureFeature":{"x":1},"remoteInput":{"enabled":false}}""")
        val rewritten = obj("""{"clipboardHistory":{"enabled":true,"maxItems":5},"remoteInput":{"enabled":false}}""")
        assertEquals(
            obj("""{"futureFeature":{"x":1},"clipboardHistory":{"enabled":true,"maxItems":5},"remoteInput":{"enabled":false}}"""),
            preservingUnknownKeys(original, rewritten, knownKeys = setOf("clipboardHistory", "remoteInput", "relay")),
        )
    }

    @Test
    fun `a known key left out of the rewrite is removed - an unknown key in the rewrite is ignored`() {
        val original = obj("""{"relay":{"downloadDir":"/x"},"other":1}""")
        val rewritten = obj("""{"stray":true}""")
        assertEquals(obj("""{"other":1}"""), preservingUnknownKeys(original, rewritten, knownKeys = setOf("relay")))
    }
}
