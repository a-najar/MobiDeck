package dev.youdroid.mobideck.desktop.app.files

import dev.youdroid.mobideck.desktop.server.files.FilePicker
import dev.youdroid.mobideck.desktop.server.files.PickRequest
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Path
import javax.swing.JFileChooser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The native picker for "Send files…" / "Send folder…" / "Change…" and for `sendFiles` keys (the
 * relay endpoint's [FilePicker]). The dialog runs on the UI thread (modal); nothing else does.
 *
 * macOS: AWT's FileDialog (the system panel; folders via `apple.awt.fileDialogForDirectories`).
 * Elsewhere: Swing's JFileChooser (it can pick folders, and files and folders together).
 */
class AwtFilePicker(private val mac: Boolean = System.getProperty("os.name").orEmpty().lowercase().startsWith("mac")) : FilePicker {
    override suspend fun pick(request: PickRequest): List<Path>? = withContext(Dispatchers.Main) {
        if (mac) macDialog(request) else swingChooser(request)
    }?.map(File::toPath)?.takeIf { it.isNotEmpty() }

    private fun macDialog(request: PickRequest): List<File>? {
        System.setProperty(DIRECTORIES_PROPERTY, request.foldersOnly.toString())
        try {
            val dialog = FileDialog(null as Frame?, request.title, FileDialog.LOAD)
            dialog.isMultipleMode = request.multiple && !request.foldersOnly
            dialog.isVisible = true // modal: returns when closed
            return dialog.files?.toList()?.takeIf { it.isNotEmpty() }
        } finally {
            System.setProperty(DIRECTORIES_PROPERTY, "false")
        }
    }

    private fun swingChooser(request: PickRequest): List<File>? {
        val chooser = JFileChooser().apply {
            dialogTitle = request.title
            fileSelectionMode = when {
                request.foldersOnly -> JFileChooser.DIRECTORIES_ONLY
                request.directories -> JFileChooser.FILES_AND_DIRECTORIES
                else -> JFileChooser.FILES_ONLY
            }
            isMultiSelectionEnabled = request.multiple && !request.foldersOnly
        }
        if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return null
        return if (chooser.isMultiSelectionEnabled) chooser.selectedFiles.toList() else listOfNotNull(chooser.selectedFile)
    }

    private companion object {
        const val DIRECTORIES_PROPERTY = "apple.awt.fileDialogForDirectories"
    }
}
