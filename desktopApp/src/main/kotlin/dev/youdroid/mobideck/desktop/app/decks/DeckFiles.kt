package dev.youdroid.mobideck.desktop.app.decks

import dev.youdroid.mobideck.desktop.server.profiles.DeckLimits
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A deck file the user picked for import, already read (or why it could not be). */
sealed interface PickedDeckFile {
    data class Read(val text: String) : PickedDeckFile

    data class Unreadable(val message: String) : PickedDeckFile
}

sealed interface SavedDeckFile {
    data class Saved(val path: Path) : SavedDeckFile

    data object Cancelled : SavedDeckFile

    data class Failed(val message: String) : SavedDeckFile
}

/**
 * The file dialogs of the Decks section (app/main.ts `pickDeckImport` / `exportProfile`). Only a
 * file the user picked in OUR dialog is read; nothing in it is run or saved here. A port so the view
 * model is tested without AWT.
 */
interface DeckFiles {
    /** Null when the user cancelled. */
    suspend fun pickImport(): PickedDeckFile?

    suspend fun saveExport(suggestedName: String, text: String): SavedDeckFile
}

/** The native macOS / Windows file dialogs (AWT [FileDialog]); file I/O on the IO dispatcher. */
class AwtDeckFiles(private val documents: () -> Path = { Paths.get(System.getProperty("user.home"), "Documents") }) : DeckFiles {
    override suspend fun pickImport(): PickedDeckFile? {
        val file = withContext(Dispatchers.Main) {
            dialog("Import deck", FileDialog.LOAD) { it.setFilenameFilter { _, name -> name.endsWith(".json") || name.endsWith(".mobideck") } }
        } ?: return null
        return withContext(Dispatchers.IO) { readDeckFile(file.toPath()) }
    }

    override suspend fun saveExport(suggestedName: String, text: String): SavedDeckFile {
        val file = withContext(Dispatchers.Main) {
            dialog("Export deck", FileDialog.SAVE) { it.file = suggestedName }
        } ?: return SavedDeckFile.Cancelled
        return withContext(Dispatchers.IO) {
            try {
                Files.writeString(file.toPath(), text)
                runCatching { Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------")) }
                SavedDeckFile.Saved(file.toPath())
            } catch (e: IOException) {
                SavedDeckFile.Failed("Cannot write ${file.name}: ${e.message}")
            }
        }
    }

    private fun dialog(title: String, mode: Int, configure: (FileDialog) -> Unit): File? {
        val dialog = FileDialog(null as Frame?, title, mode)
        dialog.directory = documents().toString()
        configure(dialog)
        dialog.isVisible = true // modal: returns when the user picked or cancelled
        val name = dialog.file ?: return null
        return File(dialog.directory, name)
    }
}

/** Reads a picked deck file, refusing anything larger than a deck file can be. Pure apart from the read. */
fun readDeckFile(path: Path): PickedDeckFile = try {
    val size = Files.size(path)
    if (size > DeckLimits.MAX_FILE_BYTES) {
        PickedDeckFile.Unreadable("That file is larger than ${DeckLimits.MAX_FILE_BYTES / (1024 * 1024)} MiB; it is not a MobiDeck deck.")
    } else {
        PickedDeckFile.Read(Files.readString(path))
    }
} catch (e: IOException) {
    PickedDeckFile.Unreadable("Cannot read ${path.fileName}: ${e.message}")
}
