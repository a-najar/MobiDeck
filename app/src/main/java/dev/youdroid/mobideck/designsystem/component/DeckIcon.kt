package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.designsystem.theme.LocalDeckContentColor

/**
 * A tinted vector icon. Pass `contentDescription = null` only when the icon is decorative
 * (e.g. next to a text label that already says the same thing).
 */
@Composable
fun DeckIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalDeckContentColor.current,
    size: Dp = DeckTheme.sizes.icon,
) {
    val painter = rememberVectorPainter(imageVector)
    val semantics = if (contentDescription != null) {
        Modifier.semantics {
            this.contentDescription = contentDescription
            role = Role.Image
        }
    } else {
        Modifier
    }
    Box(
        modifier
            .then(semantics)
            .size(size)
            .paint(painter, colorFilter = ColorFilter.tint(tint), contentScale = ContentScale.Fit),
    )
}
