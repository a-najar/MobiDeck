package dev.youdroid.mobideck.data.remote

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The Android factory on the real file system (the logic itself is covered in commonTest). */
class DiskKeyImageCacheAndroidTest {
    @get:Rule val temp = TemporaryFolder()

    private val hash = "b".repeat(64)

    @Test
    fun `round-trips bytes and leaves no temp files behind`() {
        val dir = File(temp.root, "key-images")
        val cache = DiskKeyImageCache(dir)
        assertNull(cache.get(hash))

        cache.put(hash, byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), DiskKeyImageCache(dir).get(hash))
        assertEquals(listOf("$hash.png"), dir.list()!!.toList())
    }

    @Test
    fun `names that are not hashes never touch the file system`() {
        val cache = DiskKeyImageCache(temp.root)
        cache.put("../escape", byteArrayOf(1))
        assertNull(cache.get("../escape"))
        assertEquals(0, temp.root.list()!!.size)
    }
}
