package dev.youdroid.mobideck.desktop.server.clipboard

import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.ClipboardOwner
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.datatransfer.Clipboard as AwtSystemClipboard

/**
 * The OS clipboard through AWT (`Toolkit.getSystemClipboard()`): text, images (as PNG through
 * `ImageIO`) and file lists (`javaFileListFlavor`) for the relay, plus a text-only history poll where
 * there is no native reader (no change count: the history compares by text, as on Windows in the
 * reference). Every call runs on [io]: AWT clipboard access can block.
 *
 * [clipboard] gives the clipboard to use, or null when there is none: the default answers null in a
 * headless JVM (`:desktop:server:run`), where AWT throws `HeadlessException`; every member then answers
 * "unsupported" / empty. Tests pass a private `java.awt.datatransfer.Clipboard("test")`, never the
 * system one.
 */
class AwtClipboard(
    private val clipboard: () -> AwtSystemClipboard? = ::systemClipboardOrNull,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : Clipboard {
    override suspend fun poll(since: Long?, maxTextChars: Int): ClipboardSnapshot = withContext(io) {
        val text = readTextNow() ?: return@withContext ClipboardSnapshot()
        if (text.length > maxTextChars) ClipboardSnapshot(tooLong = true) else ClipboardSnapshot(text = text)
    }

    override suspend fun readText(): String? = withContext(io) { readTextNow() }

    override suspend fun read(): ClipContent = withContext(io) {
        val board = clipboard() ?: return@withContext ClipContent.Unsupported
        try {
            val contents = board.getContents(null) ?: return@withContext ClipContent.Empty
            // Text if there is any, else a picture (app/relay-electron.ts): many macOS apps put a
            // rendered image next to copied text (Numbers cells, Pages / Word text), and that copy
            // must still travel as text. Copied Finder files come last (their names are text on macOS).
            val text = if (contents.isDataFlavorSupported(DataFlavor.stringFlavor)) contents.getTransferData(DataFlavor.stringFlavor) as? String else null
            when {
                !text.isNullOrEmpty() -> ClipContent.Text(text)
                contents.isDataFlavorSupported(DataFlavor.imageFlavor) -> image(contents)
                contents.isDataFlavorSupported(DataFlavor.javaFileListFlavor) -> files(contents)
                contents.transferDataFlavors.isEmpty() || text != null -> ClipContent.Empty
                else -> ClipContent.Unsupported
            }
        } catch (_: UnsupportedFlavorException) {
            ClipContent.Unsupported
        } catch (_: IOException) {
            ClipContent.Unsupported
        } catch (_: IllegalStateException) {
            // The clipboard is busy (another app holds it): nothing usable right now.
            ClipContent.Unsupported
        }
    }

    override suspend fun write(content: ClipContent): ClipboardWrite = withContext(io) {
        val board = clipboard() ?: return@withContext ClipboardWrite.Unsupported
        val transferable = when (content) {
            is ClipContent.Text -> StringSelection(content.text)
            is ClipContent.Image -> decodePng(content.png)?.let(::ImageSelection) ?: return@withContext ClipboardWrite.Failed("The picture could not be read.")
            is ClipContent.Files -> FileListSelection(content.paths.map(Path::toFile))
            ClipContent.Empty, ClipContent.Unsupported -> return@withContext ClipboardWrite.Unsupported
        }
        try {
            board.setContents(transferable, NO_OWNER)
            ClipboardWrite.Written
        } catch (e: IllegalStateException) {
            ClipboardWrite.Failed("The clipboard is busy: ${e.message ?: "try again"}")
        }
    }

    private fun readTextNow(): String? {
        val board = clipboard() ?: return null
        return try {
            val contents = board.getContents(null) ?: return null
            if (contents.isDataFlavorSupported(DataFlavor.stringFlavor)) contents.getTransferData(DataFlavor.stringFlavor) as? String else null
        } catch (_: UnsupportedFlavorException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun files(contents: Transferable): ClipContent {
        val list = contents.getTransferData(DataFlavor.javaFileListFlavor) as? List<*> ?: return ClipContent.Unsupported
        val paths = list.filterIsInstance<File>().map { it.toPath().toAbsolutePath() }
        return if (paths.isEmpty()) ClipContent.Empty else ClipContent.Files(paths)
    }

    private fun image(contents: Transferable): ClipContent {
        val image = contents.getTransferData(DataFlavor.imageFlavor) as? Image ?: return ClipContent.Unsupported
        return encodePng(image)?.let(ClipContent::Image) ?: ClipContent.Unsupported
    }

    private class ImageSelection(private val image: Image) : Transferable {
        override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.imageFlavor)

        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor == DataFlavor.imageFlavor

        override fun getTransferData(flavor: DataFlavor): Any {
            if (!isDataFlavorSupported(flavor)) throw UnsupportedFlavorException(flavor)
            return image
        }
    }

    private class FileListSelection(private val files: List<File>) : Transferable {
        override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.javaFileListFlavor)

        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor == DataFlavor.javaFileListFlavor

        override fun getTransferData(flavor: DataFlavor): Any {
            if (!isDataFlavorSupported(flavor)) throw UnsupportedFlavorException(flavor)
            return files
        }
    }

    companion object {
        private val NO_OWNER: ClipboardOwner? = null

        /** The system clipboard, or null in a headless JVM (no display / `java.awt.headless=true`). */
        fun systemClipboardOrNull(): AwtSystemClipboard? {
            if (GraphicsEnvironment.isHeadless()) return null
            return try {
                Toolkit.getDefaultToolkit().systemClipboard
            } catch (_: HeadlessException) {
                null
            }
        }

        /** Any AWT image → PNG bytes; null when it has no size yet. */
        internal fun encodePng(image: Image): ByteArray? {
            val buffered = image as? BufferedImage ?: run {
                val width = image.getWidth(null)
                val height = image.getHeight(null)
                if (width <= 0 || height <= 0) return null
                BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).also { copy ->
                    val graphics = copy.createGraphics()
                    try {
                        graphics.drawImage(image, 0, 0, null)
                    } finally {
                        graphics.dispose()
                    }
                }
            }
            val out = ByteArrayOutputStream()
            return if (ImageIO.write(buffered, "png", out)) out.toByteArray() else null
        }

        internal fun decodePng(png: ByteArray): BufferedImage? = try {
            ImageIO.read(ByteArrayInputStream(png))
        } catch (_: IOException) {
            null
        }
    }
}
