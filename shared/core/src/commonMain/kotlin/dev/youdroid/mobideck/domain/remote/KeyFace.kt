package dev.youdroid.mobideck.domain.remote

/**
 * What a key shows once its v1.4 [KeyStateOverride] is applied to the layout. Pure.
 *
 * Art precedence: the override's image → the override's icon → the layout's art (image → icon →
 * glyph). The override's label replaces the layout's; caption, gauge and badge only come from
 * the override. A toggle is [lit] only when the desktop says `on == true` — the phone never flips
 * it itself.
 */
data class KeyFace(
    val label: String,
    val caption: String?,
    val iconName: String?,
    val imageHash: String?,
    val glyph: String?,
    /** 0..1 level to draw as a gauge, or null. */
    val gauge: Float?,
    /** Text of the count badge ("7", "99+"), or null for none. */
    val badge: String?,
    val lit: Boolean,
)

/** Badges never grow wider than three characters. */
const val MAX_BADGE_SHOWN = 99

fun badgeText(count: Int?): String? = when {
    count == null || count <= 0 -> null
    count > MAX_BADGE_SHOWN -> "$MAX_BADGE_SHOWN+"
    else -> count.toString()
}

fun RemoteKey.face(override: KeyStateOverride?): KeyFace {
    val overrideImage = override?.imageHash
    val overrideIcon = override?.iconName
    val (imageHash, iconName) = when {
        overrideImage != null -> overrideImage to null
        overrideIcon != null -> null to overrideIcon
        else -> imageHash to iconName
    }
    return KeyFace(
        label = override?.label ?: label,
        caption = override?.caption?.takeIf { it.isNotBlank() },
        iconName = iconName,
        imageHash = imageHash,
        glyph = glyph,
        gauge = override?.value?.takeIf { !it.isNaN() }?.coerceIn(0f, 1f),
        badge = badgeText(override?.badge),
        lit = isToggle && override?.on == true,
    )
}
