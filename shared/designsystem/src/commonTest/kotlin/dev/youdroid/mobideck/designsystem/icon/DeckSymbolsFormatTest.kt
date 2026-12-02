package dev.youdroid.mobideck.designsystem.icon

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * F16 golden table: the path-number formatter against the output of the old Android
 * `String.format(Locale.US, "%.2f", value)`, recorded on the JVM. Runs on every target (Android,
 * iOS, desktop), so the icon geometry is the same everywhere. The exhaustive JVM comparison is
 * `DeckSymbolsFormatJavaParityTest`.
 */
class DeckSymbolsFormatTest {

    @Test
    fun `path numbers match the recorded java output including rounding edge cases`() {
        val golden = listOf(
            0f to "0.00",
            -0f to "-0.00",
            0.005f to "0.00", // 0.004999999888… as a float
            0.015f to "0.01",
            0.025f to "0.03",
            0.125f to "0.13", // exact half: rounds up
            0.375f to "0.38",
            -1.125f to "-1.13",
            1.005f to "1.00",
            1.115f to "1.12",
            2.675f to "2.67",
            -2.675f to "-2.67",
            -0.001f to "-0.00",
            -0.004f to "-0.00",
            -0.005f to "-0.00",
            0.995f to "1.00",
            9.995f to "9.99",
            11.995f to "11.99",
            20.999f to "21.00",
            12.345f to "12.35",
            12.85f to "12.85",
            23.99f to "23.99",
            0.01f to "0.01",
            -0.01f to "-0.01",
            3.5f to "3.50",
            16.5f to "16.50",
            100.005f to "100.00",
            7.0710678f to "7.07",
            4.2426405f to "4.24",
            0.6180339f to "0.62",
            1.4e-45f to "0.00",
            -1.4e-45f to "-0.00",
        )

        golden.forEach { (value, expected) -> assertEquals(expected, formatPathNumber(value), "formatting $value") }
    }
}
