package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.nio.file.Paths
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.Clipboard as AwtBoard

/**
 * The AWT adapter against a PRIVATE `java.awt.datatransfer.Clipboard` (plain Java object, no OS):
 * the system clipboard is never touched, and a headless JVM answers "unsupported".
 */
class AwtClipboardTest {
    private val board = AwtBoard("test")
    private val clipboard = AwtClipboard({ board }, Dispatchers.Unconfined)
    private val headless = AwtClipboard({ null }, Dispatchers.Unconfined)

    private fun png(width: Int = 3, height: Int = 2): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply { setRGB(1, 1, 0xFF336699.toInt()) }
        return java.io.ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    @Test
    fun `text round trips and the history poll compares by text without a change count`() = runTest {
        assertEquals(ClipContent.Empty, clipboard.read())
        assertEquals(ClipboardSnapshot(), clipboard.poll(null, 2000))
        assertEquals(ClipboardWrite.Written, clipboard.write(ClipContent.Text("hello")))
        assertEquals(ClipContent.Text("hello"), clipboard.read())
        assertEquals("hello", clipboard.readText())
        assertEquals(ClipboardSnapshot(text = "hello"), clipboard.poll(null, 2000))
        assertEquals(ClipboardSnapshot(tooLong = true), clipboard.poll(null, 4))
    }

    @Test
    fun `images are written and read back as PNG`() = runTest {
        assertEquals(ClipboardWrite.Written, clipboard.write(ClipContent.Image(png())))
        val read = assertIs<ClipContent.Image>(clipboard.read())
        val decoded = ImageIO.read(read.png.inputStream())
        assertEquals(3, decoded.width)
        assertEquals(2, decoded.height)
        assertEquals(0xFF336699.toInt(), decoded.getRGB(1, 1))
        assertNull(clipboard.readText(), "an image has no text for {clipboard}")
        assertEquals(ClipboardSnapshot(), clipboard.poll(null, 2000))
    }

    @Test
    fun `bytes that are not a picture are refused without touching the clipboard`() = runTest {
        board.setContents(StringSelection("kept"), null)
        assertIs<ClipboardWrite.Failed>(clipboard.write(ClipContent.Image(byteArrayOf(1, 2, 3))))
        assertEquals("kept", clipboard.readText())
    }

    @Test
    fun `file lists are written and read as absolute paths`() = runTest {
        // Absolute on the host: "/tmp/a.txt" has no drive on Windows, and the reader returns absolute paths.
        val a = Paths.get("/tmp/a.txt").toAbsolutePath()
        val b = Paths.get("/tmp/folder").toAbsolutePath()
        assertEquals(ClipboardWrite.Written, clipboard.write(ClipContent.Files(listOf(a, b))))
        assertEquals(ClipContent.Files(listOf(a, b)), clipboard.read())
        val files = board.getData(DataFlavor.javaFileListFlavor) as List<*>
        assertEquals(listOf(a.toFile(), b.toFile()), files)
    }

    @Test
    fun `nothing to write and unknown content are unsupported`() = runTest {
        assertEquals(ClipboardWrite.Unsupported, clipboard.write(ClipContent.Empty))
        assertEquals(ClipboardWrite.Unsupported, clipboard.write(ClipContent.Unsupported))
        board.setContents(
            object : Transferable {
                private val flavor = DataFlavor("application/x-mobideck-test; class=java.lang.String")

                override fun getTransferDataFlavors() = arrayOf(flavor)

                override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == this.flavor

                override fun getTransferData(flavor: DataFlavor): Any = "x"
            },
            null,
        )
        assertEquals(ClipContent.Unsupported, clipboard.read())
        assertNull(clipboard.readText())
    }

    @Test
    fun `headless - every member answers unsupported or empty`() = runTest {
        assertEquals(ClipContent.Unsupported, headless.read())
        assertEquals(ClipboardWrite.Unsupported, headless.write(ClipContent.Text("x")))
        assertNull(headless.readText())
        assertEquals(ClipboardSnapshot(), headless.poll(null, 2000))
    }

    @Test
    fun `the default clipboard lookup answers null in a headless test JVM`() {
        if (java.awt.GraphicsEnvironment.isHeadless()) assertNull(AwtClipboard.systemClipboardOrNull())
    }

    @Test
    fun `SystemClipboard - history and clipboard placeholder through the native reader, the relay through AWT`() = runTest {
        val reader = OsClipboardReader(Platform.Mac, { "{\"changeCount\":9,\"text\":\"from jxa\"}" }, Dispatchers.Unconfined)
        val transfer = FakeClipboard(withChangeCount = false).apply { copy("from awt") }
        val system = SystemClipboard(reader, transfer)
        assertEquals(1_000L, system.pollIntervalMs)
        assertEquals(ClipboardSnapshot(changeCount = 9, text = "from jxa"), system.poll(8, 2000))
        assertEquals(ClipboardSnapshot(changeCount = 9, tooLong = true), system.poll(8, 3))
        assertEquals("from jxa", system.readText())
        assertEquals(ClipContent.Text("from awt"), system.read())
        assertEquals(ClipboardWrite.Written, system.write(ClipContent.Text("sent")))
        assertEquals(listOf<ClipContent>(ClipContent.Text("sent")), transfer.writes)
        assertTrue(transfer.polls.isEmpty(), "the history never polls AWT where a native reader exists")
    }

    @Test
    fun `SystemClipboard - without a native reader the history never polls and the relay still uses AWT`() = runTest {
        val transfer = FakeClipboard(withChangeCount = false, pollIntervalMs = 1_500).apply { copy("linux") }
        val system = SystemClipboard(null, transfer)
        assertFalse(system.canPollHistory)
        assertEquals(ClipboardSnapshot(), system.poll(null, 2000))
        assertNull(system.readText(), "{clipboard} reads nothing without a native reader, as in the reference")
        assertTrue(transfer.polls.isEmpty())
        assertEquals(ClipContent.Text("linux"), system.read())
        assertTrue(SystemClipboard(OsClipboardReader(Platform.Mac, { "{}" }, Dispatchers.Unconfined), transfer).canPollHistory)
        assertFalse(NoClipboard.canPollHistory)
    }

    private class MultiFlavor(private val data: Map<DataFlavor, Any>) : Transferable {
        override fun getTransferDataFlavors(): Array<DataFlavor> = data.keys.toTypedArray()

        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor in data

        override fun getTransferData(flavor: DataFlavor): Any = data[flavor] ?: throw UnsupportedFlavorException(flavor)
    }

    @Test
    fun `text next to a rendered picture is read as text (Numbers cells, Pages text)`() = runTest {
        val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
        board.setContents(MultiFlavor(mapOf(DataFlavor.imageFlavor to image, DataFlavor.stringFlavor to "cell A1")), null)
        assertEquals(ClipContent.Text("cell A1"), clipboard.read())
    }

    @Test
    fun `empty text next to a picture sends the picture`() = runTest {
        val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
        board.setContents(MultiFlavor(mapOf(DataFlavor.imageFlavor to image, DataFlavor.stringFlavor to "")), null)
        assertIs<ClipContent.Image>(clipboard.read())
    }

    @Test
    fun `copied Finder files travel as their names, as in the reference`() = runTest {
        val file = Paths.get("/tmp/report.pdf").toFile()
        board.setContents(MultiFlavor(mapOf(DataFlavor.javaFileListFlavor to listOf(file), DataFlavor.stringFlavor to "report.pdf")), null)
        assertEquals(ClipContent.Text("report.pdf"), clipboard.read())
    }
}
