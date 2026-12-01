package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.youdroid.mobideck.designsystem.theme.LocalDeckContentColor
import dev.youdroid.mobideck.designsystem.theme.LocalDeckTextStyle

/**
 * Text that inherits colour and style from the enclosing Deck component, so a label inside a
 * primary button is automatically `onAccent`. Colour precedence: [color] → [style]'s colour →
 * the current content colour.
 */
@Composable
fun DeckText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalDeckTextStyle.current,
    color: Color = Color.Unspecified,
    textAlign: TextAlign = TextAlign.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val resolvedColor = color.takeOrElse { style.color.takeOrElse { LocalDeckContentColor.current } }
    BasicText(
        text = text,
        modifier = modifier,
        style = style.merge(TextStyle(color = resolvedColor, textAlign = textAlign)),
        maxLines = maxLines,
        overflow = overflow,
    )
}

/** Sets the default content colour (and optionally text style) for Deck content below it. */
@Composable
internal fun ProvideDeckContent(
    color: Color,
    style: TextStyle? = null,
    content: @Composable () -> Unit,
) {
    if (style == null) {
        CompositionLocalProvider(LocalDeckContentColor provides color, content = content)
    } else {
        CompositionLocalProvider(
            LocalDeckContentColor provides color,
            LocalDeckTextStyle provides style,
            content = content,
        )
    }
}
