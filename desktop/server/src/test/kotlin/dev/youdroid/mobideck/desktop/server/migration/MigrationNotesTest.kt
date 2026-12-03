package dev.youdroid.mobideck.desktop.server.migration

import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Phase 6: the first-run note over a temp data folder (never the real ~/.mobideck). */
class MigrationNotesTest {
    private val home: Path = Files.createTempDirectory("mobideck-migration-")

    @AfterTest
    fun tearDown() {
        home.toFile().deleteRecursively()
    }

    private fun TestScope.notes() = FileMigrationNotes(home, FakeClock(1_700_000_000_000L), StandardTestDispatcher(testScheduler))

    private fun write(name: String, text: String) {
        val file = home.resolve(name)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    private fun record(): JsonObject = Json.parseToJsonElement(Files.readString(home.resolve(FileMigrationNotes.FILE_NAME))) as JsonObject

    private fun electronFolder() {
        write("server.json", """{"serverId":"x"}""")
        write("devices.json", """{"version":1,"devices":[{"deviceId":"a","deviceName":"Pixel"},{"deviceId":"b"},{"deviceId":""},{"bad":true},3]}""")
        write("profile.json", "{}")
        write("profiles/work.json", "{}")
        write("profiles/notes.txt", "")
    }

    @Test
    fun `the Electron app's files on the first run make a note, shown until dismissed`() = runTest {
        electronFolder()
        val notes = notes()
        notes.recordFirstRun()
        val expected = MigrationNote(pairedPhones = 2, decks = 2, dataFolder = home.toString())
        assertEquals(expected, notes.pending())
        assertEquals(
            Json.parseToJsonElement("""{"version":1,"firstRunAt":"2023-11-14T22:13:20Z","electronNote":"pending","electronPhones":2,"electronDecks":2}"""),
            record(),
        )

        // Later runs change nothing, even if more phones were paired meanwhile.
        write("devices.json", """{"version":1,"devices":[]}""")
        notes.recordFirstRun()
        assertEquals(expected, notes.pending())

        notes.dismiss()
        assertNull(notes.pending())
        assertEquals("seen", (record()["electronNote"] as kotlinx.serialization.json.JsonPrimitive).content)
        notes.recordFirstRun()
        assertNull(notes.pending(), "never again")
    }

    @Test
    fun `an empty folder on the first run makes no note, and the files the app then creates don't either`() = runTest {
        val notes = notes()
        notes.recordFirstRun()
        assertNull(notes.pending())
        assertEquals("none", (record()["electronNote"] as kotlinx.serialization.json.JsonPrimitive).content)

        electronFolder() // the companion's own first start (and later pairings)
        notes.recordFirstRun()
        assertNull(notes.pending())
    }

    @Test
    fun `any one Electron file is enough, and a broken devices file counts no phones`() {
        assertNull(electronFootprint(home))
        write("settings.json", "{}")
        assertEquals(MigrationNote(0, 0, home.toString()), electronFootprint(home))
        write("devices.json", "not json")
        assertEquals(MigrationNote(0, 0, home.toString()), electronFootprint(home))
        Files.delete(home.resolve("settings.json"))
        Files.delete(home.resolve("devices.json"))
        write("profiles/a.json", "{}")
        assertEquals(MigrationNote(0, 1, home.toString()), electronFootprint(home))
    }

    @Test
    fun `dismissing keeps keys this build does not know, and a broken record shows nothing`() = runTest {
        write(FileMigrationNotes.FILE_NAME, """{"electronNote":"pending","electronPhones":1,"electronDecks":-4,"future":{"x":1}}""")
        val notes = notes()
        assertEquals(MigrationNote(1, 0, home.toString()), notes.pending())
        notes.dismiss()
        assertEquals(Json.parseToJsonElement("""{"electronNote":"seen","electronPhones":1,"electronDecks":-4,"future":{"x":1}}"""), record())

        write(FileMigrationNotes.FILE_NAME, "[1]")
        electronFolder()
        notes.recordFirstRun()
        notes.dismiss()
        assertNull(notes.pending())
        assertEquals("[1]", Files.readString(home.resolve(FileMigrationNotes.FILE_NAME)), "left alone")
    }

    @Test
    fun `the stand-in has no note`() = runTest {
        NoMigrationNotes.recordFirstRun()
        NoMigrationNotes.dismiss()
        assertNull(NoMigrationNotes.pending())
    }
}
