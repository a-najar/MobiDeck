package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.protocol.ClientMessage
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.RemoteProtocol
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.applying
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROTOCOL.md v1.4 "Clipboard history and snippets" on the phone (track T4): both are desktop-side
 * key actions, so clipboard and snippet keys are ordinary keys, and clipboard previews arrive as
 * plain `keyState` labels. Nothing new on the wire; these tests pin that down.
 */
class ClipboardSnippetKeysTest {

    // What the desktop sends after "Add a Clipboard page to the deck" plus a snippet key.
    private val layout = """
        {"type":"layout","profile":{"name":"P","columns":3,"rows":1,"pages":[
          {"id":"main","name":"Main","keys":[
            {"id":"sig","slot":0,"label":"Signature","icon":"snippet"}
          ]},
          {"id":"clipboard","name":"Clipboard","keys":[
            {"id":"clip-1","slot":0,"label":"Clip 1","icon":"clipboard"},
            {"id":"clip-2","slot":1,"label":"Clip 2","icon":"clipboard"},
            {"id":"clip-3","slot":2,"label":"Clip 3","icon":"clipboard"}
          ]}
        ]}}
    """.trimIndent()

    @Test
    fun `clipboard and snippet keys are ordinary tap keys with their named icons`() {
        val profile = (RemoteProtocol.decode(layout) as ServerMessage.Layout).profile.toDomain()
        assertEquals(listOf("Main", "Clipboard"), profile.visiblePages.map { it.name })
        val keys = profile.pages.flatMap { it.keys }
        assertEquals(listOf("sig", "clip-1", "clip-2", "clip-3"), keys.map { it.id })
        for (key in keys) {
            assertFalse(key.isToggle)
            assertFalse(key.isNavigation)
            assertTrue(key.gestures.isEmpty(), "no extra gestures: a tap is all it takes")
            assertNotNull(deckSymbol(key.iconName), "icon ${key.iconName} must be a DeckSymbols name")
        }
    }

    @Test
    fun `clipboard previews arrive as keyState labels and clear back to the layout label`() {
        val on = """{"type":"keyState","keys":[{"id":"clip-1","label":"git commit -m \"fix…"},{"id":"clip-2","label":"${"y".repeat(40)}"}]}"""
        val update = (RemoteProtocol.decode(on) as ServerMessage.KeyState).toDomain()
        val shown = emptyMap<String, KeyStateOverride>().applying(update)
        assertEquals("git commit -m \"fix…", shown.getValue("clip-1").label)
        assertEquals(24, shown.getValue("clip-2").label!!.length, "a preview never exceeds 24 characters")
        assertNull(shown.getValue("clip-1").on, "previews never flip toggle state")

        // History switched off on the desktop: id-only entries clear the previews.
        val off = """{"type":"keyState","keys":[{"id":"clip-1"},{"id":"clip-2"}]}"""
        val cleared = shown.applying((RemoteProtocol.decode(off) as ServerMessage.KeyState).toDomain())
        assertTrue(cleared.isEmpty())
    }

    @Test
    fun `pressing a clipboard or snippet key is a plain press`() {
        assertEquals("""{"type":"press","keyId":"clip-1","requestId":"r-1"}""", RemoteProtocol.encode(ClientMessage.Press("clip-1", "r-1")))
        assertEquals("""{"type":"press","keyId":"sig","requestId":"r-2"}""", RemoteProtocol.encode(ClientMessage.Press("sig", "r-2")))
    }
}
