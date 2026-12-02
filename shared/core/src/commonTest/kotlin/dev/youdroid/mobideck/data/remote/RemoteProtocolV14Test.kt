package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.protocol.ClientMessage
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.RemoteProtocol
import dev.youdroid.mobideck.domain.remote.ClientFeatures
import dev.youdroid.mobideck.domain.remote.DeckProfileSummary
import dev.youdroid.mobideck.domain.remote.DeckProfiles
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.ShowPageHint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** PROTOCOL.md v1.4 wire format on the phone side. */
class RemoteProtocolV14Test {

    private fun encoded(message: ClientMessage): JsonObject = Json.parseToJsonElement(RemoteProtocol.encode(message)).jsonObject

    @Test
    fun `hello and pair list the client features`() {
        // The protocol default is "none" (as the reference companion reads an absent list); the
        // phone always passes its own list (WebSocketDeckRemote.clientFeatures).
        val hello = encoded(ClientMessage.Hello(1, "dev", "Pixel", "tok", ClientFeatures.ALL))
        assertEquals(ClientFeatures.ALL, hello["features"]!!.jsonArray.map { it.jsonPrimitive.content })
        val pair = encoded(ClientMessage.Pair(1, "dev", "Pixel", "123456", ClientFeatures.ALL))
        assertTrue("keyState" in pair["features"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `a tap press leaves gesture out - other gestures carry it`() {
        assertFalse("gesture" in encoded(ClientMessage.Press("k", "r-1")))
        assertEquals("hold", encoded(ClientMessage.Press("k", "r-1", "hold"))["gesture"]!!.jsonPrimitive.content)
    }

    @Test
    fun `remote input and profile messages use the PROTOCOL md shapes`() {
        assertEquals("""{"type":"selectProfile","id":"code"}""", RemoteProtocol.encode(ClientMessage.SelectProfile("code")))
        assertEquals("""{"type":"pointer","dx":1.5,"dy":-2.0}""", RemoteProtocol.encode(ClientMessage.Pointer(1.5f, -2f)))
        assertEquals("""{"type":"scroll","dx":0.0,"dy":40.0}""", RemoteProtocol.encode(ClientMessage.Scroll(0f, 40f)))
        assertEquals("""{"type":"click","button":"right","state":"down"}""", RemoteProtocol.encode(ClientMessage.Click("right", "down")))
        assertEquals("""{"type":"typeText","text":"hi\n"}""", RemoteProtocol.encode(ClientMessage.TypeText("hi\n")))
        assertEquals("""{"type":"typeKey","key":"a","modifiers":["cmd","shift"]}""", RemoteProtocol.encode(ClientMessage.TypeKey("a", listOf("cmd", "shift"))))
    }

    @Test
    fun `welcome and features messages carry the advertised set - leniently`() {
        val welcome = RemoteProtocol.decode("""{"type":"welcome","v":1,"serverId":"s","serverName":"Mac","features":["gestures",3,"bad name","pointer"]}""")
        assertEquals(setOf("gestures", "pointer"), (welcome as ServerMessage.Welcome).features.featureNames())
        val features = RemoteProtocol.decode("""{"type":"features","features":["keyboard"]}""") as ServerMessage.Features
        assertEquals(setOf("keyboard"), features.features.featureNames())
        assertEquals(emptySet<String>(), (RemoteProtocol.decode("""{"type":"welcome","v":1,"serverId":"s","serverName":"Mac"}""") as ServerMessage.Welcome).features.featureNames())
    }

    @Test
    fun `keyState entries are mapped one by one - clamped and truncated`() {
        val text = """
            {"type":"keyState","replace":true,"keys":[
              {"id":"cpu","caption":"42%","value":0.42},
              {"id":"mute","on":true,"icon":"mic-off"},
              {"id":"mail","badge":1000000},
              {"id":"np","label":"${"x".repeat(40)}","image":"${"a".repeat(64)}","value":7},
              {"id":"bad id!","on":true},
              {"label":"no id"},
              "garbage",
              {"id":"weird","on":"yes","icon":"Not Valid","image":"nothex","value":"0.5"}
            ]}
        """.trimIndent()
        val update = (RemoteProtocol.decode(text) as ServerMessage.KeyState).toDomain()
        assertTrue(update.replace)
        assertEquals(
            listOf(
                KeyStateOverride("cpu", caption = "42%", value = 0.42f),
                KeyStateOverride("mute", on = true, iconName = "mic-off"),
                KeyStateOverride("mail", badge = 99_999),
                KeyStateOverride("np", label = "x".repeat(24), imageHash = "a".repeat(64), value = 1f),
                KeyStateOverride("weird"),
            ),
            update.overrides,
        )
    }

    @Test
    fun `showPage and profiles map to the domain`() {
        assertEquals(
            ShowPageHint("browser", "Safari"),
            (RemoteProtocol.decode("""{"type":"showPage","pageId":"browser","reason":"app","app":"Safari"}""") as ServerMessage.ShowPage).toDomain(),
        )
        assertNull((RemoteProtocol.decode("""{"type":"showPage","pageId":"no spaces"}""") as ServerMessage.ShowPage).toDomain())
        val profiles = RemoteProtocol.decode(
            """{"type":"profiles","active":"code","profiles":[{"id":"default","name":"Default"},{"id":"code","name":""},{"id":"bad id"},{"id":"code","name":"dup"}]}""",
        ) as ServerMessage.Profiles
        assertEquals(DeckProfiles("code", listOf(DeckProfileSummary("default", "Default"), DeckProfileSummary("code", "code"))), profiles.toDomain())
    }

    @Test
    fun `layout v1_4 fields map to the domain and malformed values drop the field - not the layout`() {
        val text = """
            {"type":"layout","profile":{"id":"streaming","name":"P","columns":3,"rows":1,"pages":[
              {"id":"main","name":"Main","keys":[
                {"id":"t","slot":0,"label":"Mute","toggle":true,"gestures":["hold","double","tap","swipe",4]},
                {"id":"f","slot":1,"label":"Apps","folder":"apps"},
                {"id":"g","slot":2,"label":"Ghost","folder":"missing","toggle":"yes"}
              ]},
              {"id":"apps","name":"Apps","hidden":true,"keys":[{"id":"b","slot":0,"label":"Back","back":true}]}
            ]}}
        """.trimIndent()
        val profile = (RemoteProtocol.decode(text) as ServerMessage.Layout).profile.toDomain()
        assertEquals("streaming", profile.id)
        val (toggle, folder, ghost) = profile.pages[0].keys
        assertTrue(toggle.isToggle)
        assertEquals(setOf(KeyGesture.Hold, KeyGesture.Double), toggle.gestures)
        assertEquals("apps", folder.folderPageId)
        assertTrue(folder.isNavigation)
        assertNull(ghost.folderPageId, "a folder to a page the layout doesn't have is ignored")
        assertFalse(ghost.isToggle)
        assertTrue(profile.pages[1].hidden)
        assertTrue(profile.pages[1].keys.single().isBack)
        assertEquals(listOf("main"), profile.visiblePages.map { it.id })
    }

    @Test
    fun `a v1_3 layout still decodes with v1_4 defaults`() {
        val text = """{"type":"layout","profile":{"name":"P","columns":1,"rows":1,"pages":[{"id":"m","name":"M","keys":[{"id":"k","slot":0,"label":"K"}]}]}}"""
        val profile = (RemoteProtocol.decode(text) as ServerMessage.Layout).profile.toDomain()
        val key = profile.pages.single().keys.single()
        assertNull(profile.id)
        assertFalse(profile.pages.single().hidden)
        assertFalse(key.isToggle || key.isBack || key.isNavigation)
        assertTrue(key.gestures.isEmpty())
    }
}
