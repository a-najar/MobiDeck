package dev.youdroid.mobideck.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemBarsRequestsTest {
    @Test
    fun `bars are shown until something asks to hide them`() {
        val bars = SystemBarsRequests()
        assertFalse(bars.isHidden)

        val request = bars.requestHidden()
        assertTrue(bars.isHidden)

        request.release()
        assertFalse(bars.isHidden)
    }

    @Test
    fun `observer gets the current value then each change only`() {
        val bars = SystemBarsRequests()
        val seen = mutableListOf<Boolean>()
        bars.observe { seen += it }

        val first = bars.requestHidden()
        val second = bars.requestHidden() // already hidden: no change to report
        first.release()                   // still hidden by the second
        second.release()

        assertEquals(listOf(false, true, false), seen)
    }

    @Test
    fun `releasing a request twice does not reveal bars another request still hides`() {
        val bars = SystemBarsRequests()
        val first = bars.requestHidden()
        bars.requestHidden()

        first.release()
        first.release()

        assertTrue(bars.isHidden)
    }

    @Test
    fun `a cancelled observer hears nothing more`() {
        val bars = SystemBarsRequests()
        val seen = mutableListOf<Boolean>()
        bars.observe { seen += it }.cancel()

        bars.requestHidden()

        assertEquals(listOf(false), seen)
    }

    @Test
    fun `a late observer starts from the current state`() {
        val bars = SystemBarsRequests()
        bars.requestHidden()
        val seen = mutableListOf<Boolean>()

        bars.observe { seen += it }

        assertEquals(listOf(true), seen)
    }
}
