package dev.youdroid.mobideck.designsystem.icon

import java.util.Locale
import kotlin.math.nextDown
import kotlin.math.nextUp
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * F16: the multiplatform path-number formatter against the `String.format(Locale.US, "%.2f", value)`
 * it replaced, so DeckSymbols geometry is byte-for-byte what Android drew before the migration.
 * (A one-off run over every float in ±64 found only `-0.0` differing; it is fixed and covered here.)
 */
class DeckSymbolsFormatJavaParityTest {

    @Test
    fun `every rounding boundary in the icon grid matches java`() {
        // Each x.xx5 boundary in ±32 (the grid is 24 wide) and the floats on either side of it.
        for (k in -6_400..6_400) {
            val boundary = (k * 2 + 1) / 200f
            listOf(boundary, boundary.nextUp(), boundary.nextDown(), k / 100f).forEach(::assertMatchesJava)
        }
    }

    @Test
    fun `a dense sweep of floats matches java`() {
        val end = 32f.toRawBits()
        var bits = 0
        while (bits <= end) {
            val value = Float.fromBits(bits)
            assertMatchesJava(value)
            assertMatchesJava(-value)
            bits += SWEEP_STRIDE
        }
    }

    @Test
    fun `signed zero and the smallest floats match java`() {
        listOf(0f, -0f, Float.MIN_VALUE, -Float.MIN_VALUE).forEach(::assertMatchesJava)
    }

    private fun assertMatchesJava(value: Float) {
        assertEquals("formatting $value", String.format(Locale.US, "%.2f", value), formatPathNumber(value))
    }

    private companion object {
        /** A prime stride: ~1M samples spread over every exponent in [0, 32]. */
        const val SWEEP_STRIDE = 1_031
    }
}
