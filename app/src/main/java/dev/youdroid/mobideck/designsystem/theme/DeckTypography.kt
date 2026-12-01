package dev.youdroid.mobideck.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * MobiDeck type scale. Deliberately small (8 roles) — if a screen needs a size that isn't
 * here, the scale is wrong or the screen is; add a role, don't inline `sp`.
 */
@Immutable
data class DeckTypography(
    /** Hero numbers and splash titles. */
    val display: TextStyle,
    /** Screen title in the top bar. */
    val title: TextStyle,
    /** Card / dialog headings. */
    val heading: TextStyle,
    val body: TextStyle,
    val bodyStrong: TextStyle,
    /** Buttons, tabs, row titles. */
    val label: TextStyle,
    /** Uppercase section headers ("RECENT", "QUICK SETTINGS"). */
    val sectionLabel: TextStyle,
    /** Secondary metadata under a row title or tile. */
    val caption: TextStyle,
) {
    companion object {
        private val family = FontFamily.SansSerif

        val Default = DeckTypography(
            display = TextStyle(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.5).sp),
            title = TextStyle(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp),
            heading = TextStyle(fontFamily = family, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
            body = TextStyle(fontFamily = family, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp),
            bodyStrong = TextStyle(fontFamily = family, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 21.sp),
            label = TextStyle(fontFamily = family, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.2.sp),
            sectionLabel = TextStyle(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 1.4.sp),
            caption = TextStyle(fontFamily = family, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
        )
    }
}
