package dev.youdroid.mobideck.desktop.server.storage

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assume

/** File formats in the data folder, as device-store.ts, server-identity.ts and storage.ts write them. */
class FileStoresTest {
    private val root = Files.createTempDirectory("mobideck-stores-")
    private val home = root.resolve("home")

    @AfterTest
    fun tearDown() {
        root.toFile().deleteRecursively()
    }

    private fun record(id: String, name: String = "Pixel") = DeviceRecord(id, name, "a".repeat(64), "2026-01-01T00:00:00.000Z", "2026-01-01T00:00:00.000Z")

    private fun permissions(path: java.nio.file.Path) = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))

    @Test
    fun `devices json - same shape as the reference, private, atomic`() {
        Assume.assumeTrue("POSIX file permissions (none on Windows)", Platform.current() != Platform.Windows)
        val store = FileDeviceStore(home)
        assertEquals(emptyList(), store.list(), "missing file = no devices")
        store.upsert(record("a"))
        store.upsert(record("b"))
        store.upsert(record("a", "Renamed"))
        assertEquals(listOf("b", "a"), store.list().map { it.deviceId }, "upsert replaces by id and appends, like the reference")
        assertEquals("Renamed", store.get("a")?.deviceName)
        assertTrue(store.remove("b"))
        assertFalse(store.remove("b"))

        val path = home.resolve("devices.json")
        val text = Files.readString(path)
        val expected = """
            {
              "version": 1,
              "devices": [
                {
                  "deviceId": "a",
                  "deviceName": "Renamed",
                  "tokenHash": "${"a".repeat(64)}",
                  "pairedAt": "2026-01-01T00:00:00.000Z",
                  "lastSeenAt": "2026-01-01T00:00:00.000Z"
                }
              ]
            }

        """.trimIndent()
        assertEquals(expected, text, "JSON.stringify(file, null, 2) + newline")
        assertEquals("rw-------", permissions(path))
        assertEquals("rwx------", permissions(home))
        assertEquals(listOf("devices.json"), home.listDirectoryEntries().map { it.fileName.toString() }, "no temp file left behind")
    }

    @Test
    fun `devices json - re-read on every call, malformed records skipped, unknown keys kept`() {
        Files.createDirectories(home)
        Files.writeString(
            home.resolve("devices.json"),
            """{"version":1,"futureTopLevel":true,"devices":[{"deviceId":"a","deviceName":"A","tokenHash":"h","pairedAt":"p","lastSeenAt":"l","futureField":7},{"deviceId":"broken"},42]}""",
        )
        val store = FileDeviceStore(home)
        assertEquals(listOf("a"), store.list().map { it.deviceId })
        store.upsert(record("b"))
        val json = Json.parseToJsonElement(Files.readString(home.resolve("devices.json"))).jsonObject
        assertEquals("true", json["futureTopLevel"].toString())
        val first = json.getValue("devices").jsonArray[0].jsonObject
        assertEquals("7", first["futureField"].toString(), "a record's unknown fields survive a rewrite")

        // Another process revokes "a": the running store sees it immediately.
        Files.writeString(home.resolve("devices.json"), """{"version":1,"devices":[]}""")
        assertNull(store.get("a"))
    }

    @Test
    fun `devices json without a devices array is corrupt`() {
        Files.createDirectories(home)
        Files.writeString(home.resolve("devices.json"), """{"version":1}""")
        assertFailsWith<IllegalStateException> { FileDeviceStore(home).list() }
    }

    @Test
    fun `server json - created once with a UUID, name override trimmed and capped, unknown keys kept`() {
        Assume.assumeTrue("POSIX file permissions (none on Windows)", Platform.current() != Platform.Windows)
        val store = FileServerIdentityStore(home, computerName = { "  Ahmad's MacBook  " }, newId = { "0b6e3c1d-2f4a-4e5b-8c7d-9e0f1a2b3c4d" })
        val first = store.load()
        assertEquals(ServerIdentity("0b6e3c1d-2f4a-4e5b-8c7d-9e0f1a2b3c4d", "Ahmad's MacBook"), first)
        assertEquals("{\n  \"serverId\": \"0b6e3c1d-2f4a-4e5b-8c7d-9e0f1a2b3c4d\"\n}\n", Files.readString(home.resolve("server.json")))
        assertEquals("rw-------", permissions(home.resolve("server.json")))
        assertEquals(first, FileServerIdentityStore(home, computerName = { "Ahmad's MacBook" }, newId = { error("must not regenerate") }).load())

        Files.writeString(home.resolve("server.json"), """{"serverId":"x","serverName":"  ${"N".repeat(70)}  ","other":1}""")
        assertEquals(ServerIdentity("x", "N".repeat(63)), store.load())

        Files.writeString(home.resolve("server.json"), """{"serverName":"Kept?","other":1}""")
        val regenerated = store.load()
        assertEquals("0b6e3c1d-2f4a-4e5b-8c7d-9e0f1a2b3c4d", regenerated.serverId)
        val json = Json.parseToJsonElement(Files.readString(home.resolve("server.json"))).jsonObject
        assertEquals("1", json["other"].toString())
    }

    @Test
    fun `default server name falls back and caps at 63`() {
        assertEquals("MobiDeck computer", FileServerIdentityStore.defaultServerName(null))
        assertEquals("MobiDeck computer", FileServerIdentityStore.defaultServerName("   "))
        assertEquals("x".repeat(63), FileServerIdentityStore.defaultServerName("x".repeat(80)))
    }

    @Test
    fun `json documents - missing, invalid, present`() {
        Assume.assumeTrue("POSIX file permissions (none on Windows)", Platform.current() != Platform.Windows)
        val store = FileSettingsStore(home)
        assertEquals(JsonDocument.Missing, store.read())
        Files.createDirectories(home)
        Files.writeString(home.resolve("settings.json"), "{")
        assertIs<JsonDocument.Invalid>(store.read())
        Files.writeString(home.resolve("settings.json"), "[]")
        assertIs<JsonDocument.Invalid>(store.read())
        store.write(JsonObject(emptyMap()))
        assertEquals(JsonDocument.Present(JsonObject(emptyMap())), store.read())
        assertEquals("rw-------", permissions(home.resolve("settings.json")))
    }
}
