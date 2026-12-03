package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Ports desktop-companion/src/relay/collect.test.ts (real file system, temp folders). */
class CollectFilesTest {
    private val dirs = mutableListOf<Path>()

    private val windows = Platform.current() == Platform.Windows
    private val restoreAcls = mutableListOf<() -> Unit>()

    @AfterTest
    fun cleanUp() {
        restoreAcls.forEach { runCatching(it) }
        dirs.forEach { root ->
            if (!windows) {
                runCatching { Files.setPosixFilePermissions(root.resolve("Folder/secret.txt"), PosixFilePermissions.fromString("rw-------")) }
            }
            deleteTreeNoFollow(root)
        }
    }

    /**
     * Takes away the right to read [file]: mode 000 on POSIX; on Windows (no POSIX modes) a DENY
     * READ_DATA entry for the file's owner, first in the ACL so it wins, removed again after the test.
     */
    private fun makeUnreadable(file: Path) {
        if (!windows) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"))
            return
        }
        val view = Files.getFileAttributeView(file, AclFileAttributeView::class.java)
        val original = view.acl
        val deny = AclEntry.newBuilder()
            .setType(AclEntryType.DENY)
            .setPrincipal(view.owner)
            .setPermissions(AclEntryPermission.READ_DATA)
            .build()
        view.acl = listOf(deny) + original
        restoreAcls += { view.acl = original }
    }

    /**
     * Deletes [root] without following symbolic links. `File.deleteRecursively` follows them (it
     * walks with `isDirectory`), so the `link-to-etc` fixture below made it walk into /etc and hang
     * there; links are removed as links here.
     */
    private fun deleteTreeNoFollow(root: Path) {
        if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.delete(it) } } }
    }

    private fun tree(): Path {
        val root = Files.createTempDirectory("mobideck-collect-").also { dirs.add(it) }
        Files.createDirectories(root.resolve("Folder/sub/deeper"))
        Files.writeString(root.resolve("Folder/a.txt"), "aaa")
        Files.write(root.resolve("Folder/sub/b.bin"), ByteArray(10))
        Files.writeString(root.resolve("Folder/sub/deeper/c"), "")
        Files.writeString(root.resolve("Folder/.DS_Store"), "junk")
        Files.writeString(root.resolve("single.pdf"), "pdf")
        Files.createDirectories(root.resolve("Empty"))
        return root
    }

    @Test
    fun `a folder becomes many files with relative paths - a file keeps its name - OS litter is skipped`() {
        val root = tree()
        val result = collectFiles(NioRelayFs, listOf(root.resolve("Folder"), root.resolve("single.pdf")))
        result as CollectResult.Ok
        assertEquals(
            listOf("Folder/a.txt" to 3L, "Folder/sub/b.bin" to 10L, "Folder/sub/deeper/c" to 0L, "single.pdf" to 3L),
            result.files.map { it.path to it.size },
        )
        assertEquals(16, result.total)
        assertEquals(root.resolve("Folder").resolve("a.txt"), result.files[0].localPath)
    }

    @Test
    fun `skips symlinks (never followed) with a warning`() {
        val root = tree()
        Files.createSymbolicLink(root.resolve("Folder/link-to-etc"), Paths.get("/etc"))
        Files.createSymbolicLink(root.resolve("Folder/link.pdf"), root.resolve("single.pdf"))
        val result = collectFiles(NioRelayFs, listOf(root.resolve("Folder")))
        result as CollectResult.Ok
        assertTrue(result.files.none { "link" in it.path })
        assertEquals(2, result.warnings.count { "link" in it })
        val direct = collectFiles(NioRelayFs, listOf(root.resolve("Folder/link.pdf")))
        assertTrue(direct is CollectResult.Failed, "a picked symlink is skipped too")
    }

    @Test
    fun `skips unreadable files with a warning`() {
        if (System.getProperty("user.name") == "root") return // root can read everything
        val root = tree()
        val secret = root.resolve("Folder/secret.txt")
        Files.writeString(secret, "x")
        makeUnreadable(secret)
        val result = collectFiles(NioRelayFs, listOf(root.resolve("Folder")))
        result as CollectResult.Ok
        assertTrue(result.files.none { it.path.endsWith("secret.txt") })
        assertTrue(result.warnings.any { Regex("secret\\.txt.*cannot read").containsMatchIn(it) }, result.warnings.toString())
    }

    @Test
    fun `nothing to send - names that break the path rules - and too many files`() {
        val root = tree()
        assertEquals(CollectResult.Failed("Nothing to send.", emptyList()), collectFiles(NioRelayFs, listOf(root.resolve("Empty"))))
        if (!windows) { // ':' cannot be in a Windows file name at all (InvalidPathException)
            Files.writeString(root.resolve("Folder/a:b"), "x")
            val result = collectFiles(NioRelayFs, listOf(root.resolve("Folder")))
            assertTrue(result is CollectResult.Ok && result.warnings.any { "colon" in it })
        }
        val many = root.resolve("Many")
        Files.createDirectories(many)
        repeat(1001) { Files.writeString(many.resolve("f$it"), "") }
        val tooMany = collectFiles(NioRelayFs, listOf(many))
        tooMany as CollectResult.Failed
        assertTrue("more than 1000 files" in tooMany.message)
    }

    @Test
    fun `a path that is gone is skipped and nothing is left to send`() {
        val root = tree()
        val result = collectFiles(NioRelayFs, listOf(root.resolve("missing.txt")))
        assertEquals(CollectResult.Failed("None of those files can be sent.", listOf("Skipped \"missing.txt\": it no longer exists.")), result)
    }
}
