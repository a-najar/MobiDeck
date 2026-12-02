package dev.youdroid.mobideck.designsystem.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** Corner language: tight radii (console UI is squarer than phone UI); pills only for toggles/glyphs. */
@Immutable
data class DeckShapes(
    /** Chips, focus underline, small badges. */
    val small: Shape,
    /** Buttons, list rows, inputs. */
    val medium: Shape,
    /** Tiles, cards, panels. */
    val large: Shape,
    val pill: Shape,
) {
    companion object {
        val Default = DeckShapes(
            small = RoundedCornerShape(2.dp),
            medium = RoundedCornerShape(4.dp),
            large = RoundedCornerShape(8.dp),
            pill = CircleShape,
        )
    }
}
