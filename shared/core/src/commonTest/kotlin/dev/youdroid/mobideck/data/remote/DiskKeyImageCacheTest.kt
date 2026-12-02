package dev.youdroid.mobideck.data.remote

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

class DiskKeyImageCacheTest {
    private val fileSystem = FakeFileSystem()
    private val dir = "/cache/key-images".toPath()
    private val hash = "b".repeat(64)

    @Test
    fun `round-trips bytes and leaves no temp files behind`() {
        val cache = DiskKeyImageCache(dir, fileSystem)
        assertNull(cache.get(hash))

        cache.put(hash, byteArrayOf(1, 2, 3))
        assertContentEquals(byteArrayOf(1, 2, 3), DiskKeyImageCache(dir, fileSystem).get(hash))
        assertEquals(listOf(dir / "$hash.png"), fileSystem.list(dir))
    }

    @Test
    fun `a newer picture under the same hash replaces the old file`() {
        val cache = DiskKeyImageCache(dir, fileSystem)
        cache.put(hash, byteArrayOf(1))
        cache.put(hash, byteArrayOf(2, 2))
        assertContentEquals(byteArrayOf(2, 2), cache.get(hash))
        assertEquals(1, fileSystem.list(dir).size)
    }

    @Test
    fun `names that are not hashes never touch the file system`() {
        val cache = DiskKeyImageCache(dir, fileSystem)
        cache.put("../escape", byteArrayOf(1))
        cache.put("B".repeat(64), byteArrayOf(1))
        assertNull(cache.get("../escape"))
        assertEquals(emptyList(), fileSystem.allPaths.toList())
    }

    @Test
    fun `a directory where a picture should be reads as a miss`() {
        fileSystem.createDirectories(dir / "$hash.png")
        assertNull(DiskKeyImageCache(dir, fileSystem).get(hash))
    }

    @Test
    fun `a failed write is swallowed and leaves no temp file`() {
        fileSystem.createDirectories(dir / "$hash.png") // atomicMove onto a non-empty dir fails
        fileSystem.write(dir / "$hash.png" / "blocker") { writeUtf8("x") }
        val cache = DiskKeyImageCache(dir, fileSystem)

        cache.put(hash, byteArrayOf(1))
        assertEquals(listOf(dir / "$hash.png"), fileSystem.list(dir))
    }
}
