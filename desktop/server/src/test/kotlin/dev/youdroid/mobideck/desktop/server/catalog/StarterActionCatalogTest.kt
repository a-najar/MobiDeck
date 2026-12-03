package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.editor.NewKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

class StarterActionCatalogTest {
    private val catalog = StarterActionCatalog()
    private val mac = object : CatalogContext {
        override val platform = Platform.Mac
    }

    private fun built(entry: String, params: ActionParams = ActionParams()): NewKey =
        assertIs<CatalogBuild.Built>(catalog.build(entry, params, mac)).key

    @Test
    fun `builds keys the way action-catalog does`() {
        assertEquals(NewKey("sound-mute", "Mute", "mute", Json.parseToJsonElement("""{"type":"media","command":"mute"}""") as JsonObject), built("mute"))
        assertEquals("media-pause", built("play-pause", ActionParams(label = "  Pause ")).idBase)
        val site = built("open-website", ActionParams(url = "www.example.com/docs"))
        assertEquals("example.com", site.label)
        assertEquals("""{"type":"openUrl","url":"https://www.example.com/docs"}""", site.action.toString())
    }

    @Test
    fun `refuses unknown entries, bad players and bad urls`() {
        assertIs<CatalogBuild.Refused>(catalog.build("rocket", ActionParams(), mac))
        assertIs<CatalogBuild.Refused>(catalog.build("play-pause", ActionParams(player = "Winamp"), mac))
        assertIs<CatalogBuild.Refused>(catalog.build("open-website", ActionParams(url = ""), mac))
        assertIs<CatalogBuild.Refused>(catalog.build("open-website", ActionParams(url = "ftp://x"), mac))
    }

    @Test
    fun `the view lists every category in order with the limits`() {
        val view = catalog.view(Platform.Mac)
        assertEquals(ActionCategoryId.entries.toList(), view.categories.map { it.id })
        assertTrue(view.categories.flatMap { it.entries }.all { it.available })
        assertEquals(24, view.limits.label)
    }
}
