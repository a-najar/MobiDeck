package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.actions.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Ports the relayActionFor part of desktop-companion/src/relay/settings-actions.test.ts. */
class RelayActionsTest {
    private val peer = "b0000000-0000-4000-8000-00000000000b"

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `never becomes a process - the server routes it (platform variants too)`() {
        assertEquals(RelayAction.SendFiles(RelayTarget.Other, "X"), relayActionFor(json("""{"type":"sendFiles","to":"other","toName":"X"}"""), Platform.Mac))
        assertEquals(RelayAction.SendClipboard(RelayTarget.Computer(peer)), relayActionFor(json("""{"windows":{"type":"sendClipboard","to":"$peer"}}"""), Platform.Windows))
        assertNull(relayActionFor(json("""{"windows":{"type":"sendClipboard","to":"$peer"}}"""), Platform.Mac))
        assertNull(relayActionFor(json("""{"type":"text","text":"x"}"""), Platform.Mac))
        assertEquals(RelayAction.SendClipboard(RelayTarget.Computer(peer)), relayActionFor(json("""{"type":"sendClipboard","to":"${peer.uppercase()}"}"""), Platform.Mac))
        assertNull(relayActionFor(json("""{"type":"sendFiles","to":"x"}"""), Platform.Mac), "invalid actions are not routed")
    }
}
