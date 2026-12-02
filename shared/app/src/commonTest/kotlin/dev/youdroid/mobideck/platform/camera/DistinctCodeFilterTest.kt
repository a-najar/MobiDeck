package dev.youdroid.mobideck.platform.camera

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DistinctCodeFilterTest {
    @Test
    fun `reports a code the first time only`() {
        val filter = DistinctCodeFilter()
        assertTrue(filter.accept("mobideck://pair?a"))
        assertFalse(filter.accept("mobideck://pair?a"))
    }

    @Test
    fun `ignores frames without a code`() {
        val filter = DistinctCodeFilter()
        assertFalse(filter.accept(null))
        assertFalse(filter.accept(""))
    }

    @Test
    fun `a different code makes the first one reportable again`() {
        val filter = DistinctCodeFilter()
        assertTrue(filter.accept("a"))
        assertTrue(filter.accept("b"))
        assertTrue(filter.accept("a"))
    }

    @Test
    fun `an empty frame between two sightings does not re-report`() {
        val filter = DistinctCodeFilter()
        assertTrue(filter.accept("a"))
        assertFalse(filter.accept(null))
        assertFalse(filter.accept("a"))
    }
}
