package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.editor.singleOpenApp
import java.nio.file.Paths
import org.junit.Assume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Port of desktop-companion/src/images/source.test.ts. */
class ImageSourceTest {
    private val mac = SourceContext(Platform.Mac, Paths.get("/home/me/.mobideck"), Paths.get("/home/me"))
    private val openSpotify = json("""{"type":"openApp","app":"Spotify"}""")
    private val variant = json("""{"mac":{"type":"openApp","app":"Notes"},"windows":{"type":"openApp","app":"notepad"}}""")
    private val hotkey = json("""{"type":"hotkey","keys":["cmd","c"]}""")

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun source(image: JsonElement?, action: JsonObject, context: SourceContext = mac) =
        imageSourceFor(ConfigKey(id = "k", slot = 0, label = "", image = image, action = action), context)

    private fun text(value: String) = JsonPrimitive(value)

    @Test
    fun `maps app names to an app source`() {
        assertEquals(ImageSource.App("Spotify"), source(text("app:Spotify"), hotkey))
        assertEquals(ImageSource.App("/Applications/X.app"), source(text("app: /Applications/X.app "), hotkey))
    }

    @Test
    fun `maps paths to absolute file sources`() {
        Assume.assumeTrue("POSIX paths (the Windows shape is the next test)", Platform.current() != Platform.Windows)
        assertEquals(ImageSource.File("/home/me/icons/obs.png"), source(text("~/icons/obs.png"), hotkey))
        assertEquals(ImageSource.File("/home/me/.mobideck/icons/obs.png"), source(text("icons/obs.png"), hotkey))
        assertEquals(ImageSource.File("/home/me/y.png"), source(text("../x/../y.png"), hotkey))
        assertEquals(ImageSource.File("/abs/a.icns"), source(text("/abs/a.icns"), hotkey))
    }

    @Test
    fun `maps Windows paths - drive letters, backslashes and either tilde form - to absolute file sources`() {
        Assume.assumeTrue("Windows paths need the Windows file system", Platform.current() == Platform.Windows)
        val windows = SourceContext(Platform.Windows, Paths.get("C:\\Users\\me\\.mobideck"), Paths.get("C:\\Users\\me"))
        assertEquals(ImageSource.File("C:\\Users\\me\\icons\\obs.png"), source(text("~/icons/obs.png"), hotkey, windows))
        assertEquals(ImageSource.File("C:\\Users\\me\\icons\\obs.png"), source(text("~\\icons\\obs.png"), hotkey, windows))
        assertEquals(ImageSource.File("C:\\Users\\me\\.mobideck\\icons\\obs.png"), source(text("icons\\obs.png"), hotkey, windows))
        assertEquals(ImageSource.File("C:\\Users\\me\\y.png"), source(text("..\\x\\..\\y.png"), hotkey, windows))
        assertEquals(ImageSource.File("D:\\art\\a.ico"), source(text("D:\\art\\a.ico"), hotkey, windows))
        assertEquals(ImageSource.File("D:\\art\\a.ico"), source(text("D:/art/a.ico"), hotkey, windows))
    }

    @Test
    fun `uses the openApp icon automatically, per platform, unless image is null`() {
        assertEquals(ImageSource.App("Spotify"), source(null, openSpotify))
        assertEquals(ImageSource.App("Notes"), source(null, variant))
        assertEquals(ImageSource.App("notepad"), source(null, variant, mac.copy(platform = Platform.Windows)))
        assertNull(source(JsonNull, openSpotify))
        assertNull(source(null, hotkey))
    }

    @Test
    fun `an explicit image wins over the automatic icon`() {
        assertEquals(ImageSource.App("Music"), source(text("app:Music"), openSpotify))
    }

    @Test
    fun `singleOpenApp only counts a lone openApp on this platform`() {
        assertNull(singleOpenApp(json("""{"windows":{"type":"openApp","app":"calc"}}"""), Platform.Mac))
        assertNull(singleOpenApp(variant, Platform.Unsupported))
        assertNull(singleOpenApp(json("""{"type":"multi","delayMs":0,"actions":[{"type":"openApp","app":"Spotify"}]}"""), Platform.Mac))
    }

    @Test
    fun `a bare tilde is home and ids distinguish kinds`() {
        assertEquals(Paths.get("/home/me"), resolveUserPath("~", Paths.get("/base"), Paths.get("/home/me")))
        assertNotEquals(ImageSource.File("Spotify").id, ImageSource.App("Spotify").id)
    }
}
