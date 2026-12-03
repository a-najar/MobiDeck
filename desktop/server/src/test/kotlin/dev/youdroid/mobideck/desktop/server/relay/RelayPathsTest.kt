package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.protocol.relay.XferFile
import java.nio.file.Paths
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Ports desktop-companion/src/relay/paths.test.ts. */
class RelayPathsTest {
    @Test
    fun `accepts ordinary relative paths`() {
        val deep = "d/".repeat(300) + "f"
        for (path in listOf("a.txt", "Photos/2024/IMG 0001.HEIC", "ünïcødé/文件.pdf", ".bashrc", "a..b", "x".repeat(255), deep.take(1023))) {
            assertNull(pathProblem(path), path)
        }
    }

    @Test
    fun `rejects every evil path in the table`() {
        val evil = listOf(
            "" to "empty",
            ".." to "\".\"",
            "../etc/passwd" to "\".\"",
            "a/../../b" to "\".\"",
            "./a" to "\".\"",
            "a/./b" to "\".\"",
            "/etc/passwd" to "absolute",
            "//server/share" to "absolute",
            "C:" to "colon",
            "C:/Windows/x" to "colon",
            "C:\\Windows\\x" to "backslash",
            "a\\..\\b" to "backslash",
            "file.txt:stream" to "colon",
            "a//b" to "empty path component",
            "a/" to "empty path component",
            "CON" to "reserved",
            "con.txt" to "reserved",
            "docs/NUL" to "reserved",
            "aux.tar.gz" to "reserved",
            "COM1" to "reserved",
            "lpt9.log" to "reserved",
            "bell\u0007" to "control",
            "new\nline" to "control",
            "tab\there" to "control",
            "del\u007f" to "control",
            "c1\u0085" to "control",
            "lone\ud800surrogate" to "Unicode",
            "x".repeat(256) to "component over 255",
            "é".repeat(128) to "component over 255", // 256 bytes in UTF-8
            "abcdefghi/".repeat(103) + "z" to "path over 1024",
        )
        for ((path, why) in evil) {
            val problem = pathProblem(path) ?: "ok"
            assertTrue(why in problem, "${path.take(40)}: $problem")
        }
    }

    @Test
    fun `checks an offer - counts, total, duplicates and file or folder clashes`() {
        assertEquals(OfferCheck.Ok, checkOfferFiles(listOf(XferFile("a", 1), XferFile("d/b", 2)), 3))
        assertTrue(checkOfferFiles(listOf(XferFile("a", 1)), 2) is OfferCheck.Refused)
        val many = List(1001) { XferFile("f$it", 0) }
        assertEquals(OfferCheck.Refused(RelayWire.TOO_LARGE, "more than 1000 files"), checkOfferFiles(many, 0))
        fun reason(files: List<XferFile>, total: Long) = (checkOfferFiles(files, total) as OfferCheck.Refused).reason
        assertEquals(RelayWire.TOO_LARGE, reason(listOf(XferFile("big", (1L shl 31) + 1)), (1L shl 31) + 1))
        assertEquals(RelayWire.BAD_PATH, reason(listOf(XferFile("A.txt", 1), XferFile("a.TXT", 1)), 2))
        assertEquals(RelayWire.BAD_PATH, reason(listOf(XferFile("café", 1), XferFile("cafe\u0301", 1)), 2))
        assertEquals(RelayWire.BAD_PATH, reason(listOf(XferFile("a", 1), XferFile("a/b", 1)), 2))
        assertEquals(RelayWire.BAD_PATH, reason(listOf(XferFile("../x", 1)), 1))
        assertEquals(RelayWire.ERROR, reason(emptyList(), 0))
        assertTrue(isSingleFile(listOf(XferFile("a.txt", 1))))
        assertTrue(!isSingleFile(listOf(XferFile("dir/a.txt", 1))))
    }

    @Test
    fun `safeJoin keeps every result inside the root`() {
        val root = Paths.get("/tmp/root").toAbsolutePath()
        assertEquals(root.resolve("a").resolve("b.txt"), safeJoin(root, "a/b.txt", Platform.Mac))
        for (evil in listOf("../x", "/etc/passwd", "a/../../x", "C:\\x", "")) assertNull(safeJoin(root, evil, Platform.Mac), evil)
    }

    @Test
    fun `splits extensions and numbers names before the extension`() {
        assertEquals("report" to ".pdf", splitExtension("report.pdf"))
        assertEquals(".bashrc" to "", splitExtension(".bashrc"))
        assertEquals("a.tar" to ".gz", splitExtension("a.tar.gz"))
        assertEquals("report.pdf", numberedName("report.pdf", 1))
        assertEquals("report (2).pdf", numberedName("report.pdf", 2))
        assertEquals("Makefile (3)", numberedName("Makefile", 3))
        assertEquals("My.folder (2)", numberedName("My.folder", 2, isFolder = true))
    }

    @Test
    fun `firstFreeName never picks a taken name`() = runBlocking {
        val taken = setOf("a.txt", "a (2).txt", "a (3).txt")
        assertEquals("a (4).txt", firstFreeName("a.txt") { it in taken })
        assertEquals("b.txt", firstFreeName("b.txt") { it in taken })
    }

    @Test
    fun `folder name is computer then YYYY-MM-DD HH dot MM - sanitised`() {
        val at = LocalDateTime.of(2026, 12, 2, 9, 5)
        assertEquals("MacBook Pro 2026-12-02 09.05", receivedFolderName("MacBook Pro", at))
        assertEquals("Ev il PC 2026-12-02 09.05", receivedFolderName("../Ev/il:PC\u0007", at))
        assertEquals("Computer 2026-12-02 09.05", receivedFolderName("", at))
    }

    @Test
    fun `Windows-only characters become underscores on Windows`() {
        assertEquals("what?.txt", localComponent("what?.txt", Platform.Mac))
        assertEquals("what_.txt", localComponent("what?.txt", Platform.Windows))
        assertEquals("a_b__c_d_", localComponent("a<b>\"c|d*", Platform.Windows))
        assertEquals("trailing__", localComponent("trailing. ", Platform.Windows))
    }

    @Test
    fun `wire paths are slash-separated`() {
        assertEquals("a/b/c.txt", toWirePath("a\\b//c.txt"))
        assertEquals("Transfer failed", describeReason("SOMETHING_NEW"))
        assertEquals("Receiving is turned off on the other computer", describeReason(RelayWire.DISABLED))
    }
}
