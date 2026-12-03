package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.DesktopCompanion
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume

/** A temp MOBIDECK_HOME holding a copy of the example profile (never the real ~/.mobideck). */
internal fun exampleHome(): Path = Files.createTempDirectory("mobideck-profiles-").also {
    Files.writeString(it.resolve(PROFILE_FILE), DesktopCompanion.bundledExampleProfile())
}

/** Ports profiles/store.test.ts. */
class DeckLibraryTest {
    private val homes = mutableListOf<Path>()

    private fun home() = exampleHome().also { homes.add(it) }

    @AfterTest
    fun cleanUp() = homes.forEach { it.toFile().deleteRecursively() }

    private fun mode(path: Path) = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))

    @Test
    fun `migration - an existing profile json becomes the default deck, untouched`() {
        val dir = home()
        val before = Files.readString(dir.resolve(PROFILE_FILE))
        val library = DeckLibrary(dir)
        val list = library.list()
        assertEquals(1, list.size)
        assertEquals(DEFAULT_PROFILE_ID, list[0].id)
        assertEquals("My Deck", list[0].name)
        assertTrue(list[0].valid)
        assertEquals(dir.resolve(PROFILE_FILE), library.pathFor("default"))
        assertEquals(before, Files.readString(dir.resolve(PROFILE_FILE)))
        assertFalse(Files.exists(dir.resolve(PROFILES_DIR)), "nothing is created until a second deck exists")
    }

    @Test
    fun `creates, duplicates, renames and deletes decks next to profile json, privately`() {
        Assume.assumeTrue("POSIX file permissions (none on Windows)", Platform.current() != Platform.Windows)
        val dir = home()
        val library = DeckLibrary(dir)
        assertEquals(StoreResult.Ok("streaming-setup"), library.create("Streaming Setup", 4, 2))
        val path = dir.resolve("profiles/streaming-setup.json")
        assertTrue(Files.exists(path))
        assertEquals("rw-------", mode(path))
        assertEquals("rwx------", mode(dir.resolve(PROFILES_DIR)))
        assertEquals(4, assertIs<ConfigResult.Ok>(library.load("streaming-setup")).config.columns)

        assertEquals(StoreResult.Ok("streaming-setup-2"), library.duplicate("default", "Streaming Setup"), "ids stay unique")
        val dup = assertIs<ConfigResult.Ok>(library.load("streaming-setup-2")).config
        val original = assertIs<ConfigResult.Ok>(library.load("default")).config
        assertEquals(original.pages, dup.pages, "a duplicate copies every page and key")

        assertEquals(StoreResult.Ok(Unit), library.rename("streaming-setup-2", "  Coding  "))
        assertEquals("Coding", library.list().single { it.id == "streaming-setup-2" }.name)
        assertEquals(StoreResult.Ok(Unit), library.rename("default", "Main deck"))
        assertEquals("Main deck", Json.parseToJsonElement(Files.readString(dir.resolve(PROFILE_FILE))).jsonObject["name"]!!.jsonPrimitive.content)

        assertEquals(listOf("default", "streaming-setup-2", "streaming-setup"), library.list().map { it.id }, "default first, then by name")
        assertEquals(StoreResult.Ok(Unit), library.remove("streaming-setup"))
        assertFalse(library.has("streaming-setup"))
        assertIs<StoreResult.Failed>(library.remove("default"), "profile.json is never deleted")
        assertTrue(Files.exists(dir.resolve(PROFILE_FILE)))
    }

    @Test
    fun `a rename keeps unknown keys`() {
        val dir = home()
        val library = DeckLibrary(dir)
        val original = Files.readString(dir.resolve(PROFILE_FILE))
        val json = Json.parseToJsonElement(original).jsonObject
        Files.writeString(dir.resolve(PROFILE_FILE), Json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), kotlinx.serialization.json.JsonObject(json + ("futureKey" to kotlinx.serialization.json.JsonPrimitive(7)))))
        assertEquals(StoreResult.Ok(Unit), library.rename("default", "Renamed"))
        val after = Json.parseToJsonElement(Files.readString(dir.resolve(PROFILE_FILE))).jsonObject
        assertEquals("7", after["futureKey"].toString())
        assertEquals("Renamed", after["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `rejects bad names and never builds a path from a bad id`() {
        val library = DeckLibrary(home())
        assertIs<StoreResult.Failed>(library.create(""))
        assertIs<StoreResult.Failed>(library.create("x".repeat(65)))
        assertIs<StoreResult.Failed>(library.create("tab\there"))
        assertNull(library.pathFor("../profile"))
        assertNull(library.pathFor(".."))
        assertNull(library.load("a/b"))
        assertIs<StoreResult.Failed>(library.rename("../../etc", "x"))
        assertTrue(isProfileId("ok_id-1"))
        assertFalse(isProfileId("no.dots"))
    }

    @Test
    fun `lists an invalid deck file as invalid, so it is not offered to phones`() {
        val dir = home()
        Files.createDirectories(dir.resolve(PROFILES_DIR))
        Files.writeString(dir.resolve("profiles/broken.json"), """{ "name": "Broken", "columns": 99 }""")
        Files.writeString(dir.resolve("profiles/notes.txt"), "ignored")
        val entry = assertNotNull(DeckLibrary(dir).list().firstOrNull { it.id == "broken" })
        assertFalse(entry.valid)
        assertEquals("Broken", entry.name)
        assertNotNull(entry.error)
        assertEquals(2, DeckLibrary(dir).list().size)
    }

    @Test
    fun `caps the number of decks`() {
        val library = DeckLibrary(home())
        for (i in 1 until MAX_PROFILES) assertIs<StoreResult.Ok<String>>(library.create("Deck $i"), "deck $i")
        assertIs<StoreResult.Failed>(library.create("One too many"))
        assertEquals(MAX_PROFILES, library.list().size)
    }

    @Test
    fun `slugs and names`() {
        assertEquals("unic-de-stream", profileSlug("Ünïcødé Stream!")) // accents dropped, other letters split
        assertEquals("deck", profileSlug("default"))
        assertEquals("deck", profileSlug("!!!"))
        assertEquals(40, profileSlug("a".repeat(80)).length)
        assertEquals(StoreResult.Ok("Hi"), checkProfileName("  Hi "))
    }
}
