package dev.youdroid.mobideck.desktop.server.relay

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

// v1.6 relay: the file-system edge of the transfer engine (desktop-companion/src/relay/deps.ts
// `RelayFs`). Every member BLOCKS: the engine calls them on its IO dispatcher only. Tests use the
// real file system ([NioRelayFs]) in temp folders; free space comes from the `DownloadsFolder` port.

data class FileInfo(
    val size: Long,
    val mtimeMillis: Long,
    val isFile: Boolean,
    val isDirectory: Boolean,
    val isSymbolicLink: Boolean,
)

/** An open file of a transfer: positioned reads and writes. */
interface RelayFileHandle : Closeable {
    /** Writes `data[from until from + length]` at [position]. */
    fun write(data: ByteArray, from: Int, length: Int, position: Long)

    /** Reads up to [length] bytes at [position]; fewer only at the end of the file. */
    fun read(length: Int, position: Long): ByteArray
}

interface RelayFs {
    /** lstat: never follows a symlink. Null when the path doesn't exist. */
    fun stat(path: Path): FileInfo?

    /** Creates the folder and its parents (no-op when it exists). */
    fun mkdirs(path: Path)

    fun list(path: Path): List<String>

    fun openRead(path: Path): RelayFileHandle

    /** Create-or-open for positioned writes (never truncates, never appends). */
    fun openWrite(path: Path): RelayFileHandle

    fun truncate(path: Path, length: Long)

    /** Renames within one volume; never replaces an existing [to] (throws instead). */
    fun move(from: Path, to: Path)

    /** [move] that answers false (and moves nothing) when [to] already exists; atomic per name. */
    fun moveIfAbsent(from: Path, to: Path): Boolean = try {
        move(from, to)
        true
    } catch (_: java.nio.file.FileAlreadyExistsException) {
        false
    }

    /** Creates one folder (its parent must exist); false when the name is already taken. Atomic. */
    fun createDirectory(path: Path): Boolean

    /** Deletes a file or a whole folder; no-op when missing. */
    fun deleteRecursively(path: Path)

    fun readBytes(path: Path): ByteArray?

    fun writeBytes(path: Path, data: ByteArray)

    /** SHA-256 (lowercase hex) of a whole file. */
    fun sha256(path: Path): String
}

/** [RelayFs] over java.nio; files are created 0600 where the file system has POSIX permissions. */
object NioRelayFs : RelayFs {
    private val PRIVATE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
    private const val HASH_BUFFER = 1 shl 16

    override fun stat(path: Path): FileInfo? = try {
        val a = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        FileInfo(a.size(), a.lastModifiedTime().toMillis(), a.isRegularFile, a.isDirectory, a.isSymbolicLink)
    } catch (_: NoSuchFileException) {
        null
    } catch (_: NotDirectoryException) {
        null
    }

    override fun mkdirs(path: Path) {
        Files.createDirectories(path)
    }

    override fun createDirectory(path: Path): Boolean = try {
        Files.createDirectory(path)
        true
    } catch (_: java.nio.file.FileAlreadyExistsException) {
        false
    }

    override fun list(path: Path): List<String> = Files.newDirectoryStream(path).use { stream -> stream.map { it.fileName.toString() } }

    override fun openRead(path: Path): RelayFileHandle = ChannelHandle(FileChannel.open(path, StandardOpenOption.READ))

    override fun openWrite(path: Path): RelayFileHandle {
        val channel = try {
            FileChannel.open(path, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.READ), PRIVATE)
        } catch (_: UnsupportedOperationException) {
            FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ)
        } catch (_: FileAlreadyExistsException) {
            FileChannel.open(path, StandardOpenOption.WRITE, StandardOpenOption.READ)
        }
        return ChannelHandle(channel)
    }

    override fun truncate(path: Path, length: Long) {
        FileChannel.open(path, StandardOpenOption.WRITE).use { it.truncate(length) }
    }

    override fun move(from: Path, to: Path) {
        // No REPLACE_EXISTING: a name taken since we picked it fails instead of being overwritten.
        Files.move(from, to)
    }

    override fun deleteRecursively(path: Path) {
        val info = stat(path) ?: return
        if (info.isDirectory) list(path).forEach { deleteRecursively(path.resolve(it)) }
        Files.deleteIfExists(path)
    }

    override fun readBytes(path: Path): ByteArray? = try {
        Files.readAllBytes(path)
    } catch (_: NoSuchFileException) {
        null
    }

    override fun writeBytes(path: Path, data: ByteArray) {
        openWrite(path).use { handle ->
            handle.write(data, 0, data.size, 0)
        }
        truncate(path, data.size.toLong())
    }

    override fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(HASH_BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private class ChannelHandle(private val channel: FileChannel) : RelayFileHandle {
        override fun write(data: ByteArray, from: Int, length: Int, position: Long) {
            val buffer = ByteBuffer.wrap(data, from, length)
            var at = position
            while (buffer.hasRemaining()) at += channel.write(buffer, at)
        }

        override fun read(length: Int, position: Long): ByteArray {
            val buffer = ByteBuffer.allocate(length)
            var at = position
            while (buffer.hasRemaining()) {
                val read = channel.read(buffer, at)
                if (read <= 0) break
                at += read
            }
            return if (buffer.position() == length) buffer.array() else buffer.array().copyOf(buffer.position())
        }

        override fun close() = channel.close()
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun sha256Hex(data: ByteArray, length: Int = data.size): String =
    MessageDigest.getInstance("SHA-256").apply { update(data, 0, length) }.digest().toHex()
