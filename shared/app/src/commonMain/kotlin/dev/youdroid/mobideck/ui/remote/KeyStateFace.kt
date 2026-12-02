package dev.youdroid.mobideck.ui.remote

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckKey
import dev.youdroid.mobideck.designsystem.component.DeckKeyStatus
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.face

/**
 * A deck key with its v1.4 live state applied (track T1): the desktop's [override] decides the
 * label, caption, art, gauge, badge and — for toggle keys — whether it is lit. The key never
 * changes its own on/off state; it only shows what the computer reports.
 */
@Composable
internal fun KeyStateDeckKey(
    key: RemoteKey,
    override: KeyStateOverride?,
    images: Map<String, ByteArray>,
    background: Color?,
    status: DeckKeyStatus,
    enabled: Boolean,
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    input: ((MutableInteractionSource) -> Modifier)? = null,
) {
    val face = remember(key, override) { key.face(override) }
    // Decode off the main thread; keyed by hash, so each picture is decoded once per key.
    val image by rememberDecodedImage(face.imageHash, face.imageHash?.let(images::get))
    val toggleState = when {
        !key.isToggle -> null
        face.lit -> stringResource(Res.string.remote_toggle_on)
        else -> stringResource(Res.string.remote_toggle_off)
    }
    DeckKey(
        label = face.label,
        glyph = face.glyph,
        icon = deckSymbol(face.iconName),
        image = image,
        background = background,
        status = status,
        enabled = enabled,
        onPress = onPress,
        caption = face.caption,
        gauge = face.gauge,
        badge = face.badge,
        lit = face.lit,
        input = input,
        modifier = if (toggleState == null) modifier else modifier.semantics { stateDescription = toggleState },
    )
}
