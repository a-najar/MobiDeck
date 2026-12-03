package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.catalog.PickedPath
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class PathKind { File, Folder }

/**
 * The native "Choose file / folder" dialog: the only source of paths for "Open file or folder…"
 * (the picker remembers each answer in the catalogue's `PickedPaths` allow-list). Tests use a fake.
 */
fun interface PathChooser {
    /** The chosen path, or null when cancelled. */
    suspend fun choose(kind: PathKind): PickedPath?
}

/** AWT's native dialog (macOS sheet-style picker; folders via `apple.awt.fileDialogForDirectories`). */
object AwtPathChooser : PathChooser {
    private const val DIRECTORIES_PROPERTY = "apple.awt.fileDialogForDirectories"

    override suspend fun choose(kind: PathKind): PickedPath? {
        val file = withContext(Dispatchers.Main) { show(kind == PathKind.Folder) } ?: return null
        return withContext(Dispatchers.IO) { PickedPath(file.absolutePath, isDirectory = file.isDirectory) }
    }

    private fun show(folders: Boolean): File? {
        System.setProperty(DIRECTORIES_PROPERTY, folders.toString())
        try {
            val dialog = FileDialog(null as Frame?, if (folders) "Choose folder" else "Choose file", FileDialog.LOAD)
            dialog.isVisible = true // modal: returns when closed
            val name = dialog.file ?: return null
            return File(dialog.directory.orEmpty(), name)
        } finally {
            System.setProperty(DIRECTORIES_PROPERTY, "false")
        }
    }
}
