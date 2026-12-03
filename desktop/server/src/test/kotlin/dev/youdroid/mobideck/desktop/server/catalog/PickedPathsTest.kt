package dev.youdroid.mobideck.desktop.server.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Port of desktop-companion/src/picked-paths.test.ts. */
class PickedPathsTest {
    private var now = 1_000L
    private val paths = PickedPaths(nowMillis = { now }, ttlMillis = 100, max = 3)

    @Test
    fun `remembers exact paths for a while`() {
        paths.remember(PickedPath("/a", isDirectory = true))
        assertEquals(PickedPath("/a", true), paths.find("/a"))
        assertNull(paths.find("/a/"), "only the exact path")
        assertNull(paths.find("/b"))
        now += 101
        assertNull(paths.find("/a"), "expired")
    }

    @Test
    fun `keeps only the newest entries, re-picking refreshes one`() {
        listOf("/1", "/2", "/3").forEach { paths.remember(PickedPath(it, false)) }
        paths.remember(PickedPath("/1", false)) // newest again
        paths.remember(PickedPath("/4", false))
        assertNull(paths.find("/2"), "oldest dropped")
        listOf("/1", "/3", "/4").forEach { assertEquals(PickedPath(it, false), paths.find(it)) }
    }

    @Test
    fun `the reference limits`() {
        assertEquals(10L * 60 * 1000, PickedPaths.TTL_MILLIS)
        assertEquals(16, PickedPaths.MAX_ENTRIES)
    }
}
