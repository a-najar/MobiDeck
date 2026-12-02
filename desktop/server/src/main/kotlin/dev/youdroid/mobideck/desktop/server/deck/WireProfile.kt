package dev.youdroid.mobideck.desktop.server.deck

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.protocol.KeyDto
import dev.youdroid.mobideck.protocol.PageDto
import dev.youdroid.mobideck.protocol.ProfileDto
import kotlinx.serialization.json.JsonPrimitive

/**
 * The profile as phones see it (`layout.profile`). Copies an explicit allow-list of fields, so
 * neither an action nor any stray field of profile.json can reach a phone; [imageHashes] maps key id →
 * hash of its resolved image (the image source, a local path, never goes on the wire). Keys without
 * `image` or `icon` get an icon derived from what they do. Reference: `toWireProfile` in config.ts.
 */
fun toWireProfile(
    config: ProfileConfig,
    imageHashes: Map<String, String> = emptyMap(),
    platform: Platform = Platform.Unsupported,
    /** v1.4: the active profile's id when the desktop has profiles. */
    profileId: String? = null,
): ProfileDto = ProfileDto(
    name = config.name,
    columns = config.columns,
    rows = config.rows,
    pages = config.pages.map { page ->
        PageDto(
            id = page.id,
            name = page.name,
            keys = page.keys.map { key ->
                KeyDto(
                    id = key.id,
                    slot = key.slot,
                    label = key.label,
                    glyph = key.glyph,
                    background = key.background,
                    foreground = key.foreground,
                    image = imageHashes[key.id],
                    icon = keyIcon(key, platform),
                    toggle = if (key.toggle != null) JsonPrimitive(true) else null,
                    gestures = keyGestures(key).map(::JsonPrimitive),
                    folder = key.folder?.let(::JsonPrimitive),
                    back = if (key.back) JsonPrimitive(true) else null,
                )
            },
            hidden = if (page.hidden) JsonPrimitive(true) else null,
        )
    },
    id = profileId?.let(::JsonPrimitive),
)

/** v1.4: the extra gestures a key advertises (tap is implied). */
fun keyGestures(key: ConfigKey): List<String> = buildList {
    if (key.holdAction != null) add("hold")
    if (key.doubleAction != null) add("double")
}
