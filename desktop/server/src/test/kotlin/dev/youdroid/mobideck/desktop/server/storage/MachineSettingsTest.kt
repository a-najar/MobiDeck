package dev.youdroid.mobideck.desktop.server.storage

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assume

/** Ports settings.test.ts, plus the unknown-key rule. */
class MachineSettingsTest {
    private val dir = Files.createTempDirectory("mobideck-settings-")

    @AfterTest
    fun tearDown() {
        dir.toFile().deleteRecursively()
    }

    private fun parse(text: String) = Json.parseToJsonElement(text)

    @Test
    fun `privacy-sensitive features are OFF by default`() {
        assertFalse(MachineSettings.DEFAULT.clipboardHistory.enabled)
        assertFalse(MachineSettings.DEFAULT.remoteInput.enabled)
        assertEquals(
            LoadedSettings(MachineSettings(ClipboardHistorySettings(false, 8), RemoteInputSettings(false, 1.0)), emptyList()),
            loadSettings(FileSettingsStore(dir)),
        )
    }

    @Test
    fun `validates every field`() {
        assertEquals(
            SettingsResult.Ok(MachineSettings(ClipboardHistorySettings(true, 20), RemoteInputSettings(true, 2.5), activeProfile = "code")),
            validateSettings(parse("""{"clipboardHistory":{"enabled":true,"maxItems":20},"remoteInput":{"enabled":true,"pointerSpeed":2.5},"activeProfile":"code"}""")),
        )
        for (bad in listOf(
            "[]",
            """{"clipboardHistory":{"enabled":"yes"}}""",
            """{"clipboardHistory":{"maxItems":0}}""",
            """{"clipboardHistory":{"maxItems":21}}""",
            """{"clipboardHistory":{"maxItems":2.5}}""",
            """{"remoteInput":{"pointerSpeed":10}}""",
            """{"remoteInput":"on"}""",
            """{"activeProfile":"has space"}""",
            """{"relay":{"downloadDir":"relative/dir"}}""",
            """{"relay":{"receiveFiles":1}}""",
        )) {
            assertIs<SettingsResult.Invalid>(validateSettings(parse(bad)), bad)
        }
        assertEquals(
            SettingsResult.Ok(MachineSettings(relay = RelaySettings(receiveFiles = false, downloadDir = "/Users/x/Drop"))),
            validateSettings(parse("""{"relay":{"receiveFiles":false,"downloadDir":"/Users/x/Drop"}}""")),
        )
    }

    @Test
    fun `an invalid file falls back to the defaults and reports errors`() {
        Files.writeString(dir.resolve("settings.json"), """{"clipboardHistory":{"enabled":true,"maxItems":99}}""")
        val loaded = loadSettings(FileSettingsStore(dir))
        assertFalse(loaded.settings.clipboardHistory.enabled)
        assertTrue(loaded.errors.isNotEmpty())
        Files.writeString(dir.resolve("settings.json"), "{")
        assertFalse(loadSettings(FileSettingsStore(dir)).settings.remoteInput.enabled)
    }

    @Test
    fun `saves privately, round-trips, writes the reference shape`() {
        Assume.assumeTrue("POSIX file permissions (none on Windows)", Platform.current() != Platform.Windows)
        val settings = MachineSettings(ClipboardHistorySettings(true, 3), RemoteInputSettings(false, 1.0))
        val store = FileSettingsStore(dir)
        saveSettings(store, settings)
        assertEquals(LoadedSettings(settings, emptyList()), loadSettings(store))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("settings.json"))))
        assertEquals(
            """{"clipboardHistory":{"enabled":true,"maxItems":3},"remoteInput":{"enabled":false,"pointerSpeed":1}}""",
            Json.parseToJsonElement(Files.readString(dir.resolve("settings.json"))).toString(),
        )
    }

    @Test
    fun `saving keeps keys this build does not know`() {
        val store = InMemorySettingsStore(JsonDocument.Present(parse("""{"futureFeature":{"on":true},"remoteInput":{"enabled":true}}""").jsonObject))
        saveSettings(store, MachineSettings())
        val written = (store.document as JsonDocument.Present).json
        assertEquals(parse("""{"on":true}"""), written["futureFeature"])
        assertEquals(parse("""{"enabled":false,"pointerSpeed":1}"""), written["remoteInput"])
        assertEquals(setOf("futureFeature", "clipboardHistory", "remoteInput"), written.keys)
        assertIs<JsonObject>(written["clipboardHistory"])
    }

    @Test
    fun `saving keeps unknown keys inside the sections it rewrites`() {
        val store = InMemorySettingsStore(
            JsonDocument.Present(
                parse("""{"relay":{"receiveFiles":false,"autoOpen":true},"remoteInput":{"enabled":true,"acceleration":2},"clipboardHistory":"odd"}""").jsonObject,
            ),
        )
        saveSettings(store, MachineSettings(relay = RelaySettings(receiveFiles = true, receiveClipboard = false)))
        val written = (store.document as JsonDocument.Present).json
        assertEquals(parse("""{"autoOpen":true,"receiveFiles":true,"receiveClipboard":false}"""), written["relay"])
        assertEquals(parse("""{"acceleration":2,"enabled":false,"pointerSpeed":1}"""), written["remoteInput"])
        // A section that was not an object is simply replaced.
        assertEquals(parse("""{"enabled":false,"maxItems":20}""").jsonObject.keys, (written["clipboardHistory"] as JsonObject).keys)
    }
}
