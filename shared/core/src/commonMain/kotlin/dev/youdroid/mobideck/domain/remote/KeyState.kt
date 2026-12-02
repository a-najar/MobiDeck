package dev.youdroid.mobideck.domain.remote

/**
 * PROTOCOL.md v1.4 `keyState`: a partial override of what the layout says about one key, pushed by
 * the desktop for live keys (CPU, clock, now playing…) and toggles. `null` fields mean "use the
 * layout's value". The map of overrides is replaced per key (never merged field by field) and is
 * dropped on every new layout.
 */
data class KeyStateOverride(
    val id: String,
    /** Toggle state; null = not a toggle update (render the layout's default: off for toggle keys). */
    val on: Boolean? = null,
    val label: String? = null,
    /** Small secondary line (value, artist, time…). */
    val caption: String? = null,
    val iconName: String? = null,
    val imageHash: String? = null,
    /** A 0..1 level to draw as a gauge. */
    val value: Float? = null,
    /** A count to badge the key with; 0 hides it. */
    val badge: Int? = null,
) {
    /** An override with nothing in it clears the key back to the layout. */
    val isEmpty: Boolean
        get() = on == null && label == null && caption == null && iconName == null && imageHash == null && value == null && badge == null
}

/** One `keyState` message: [replace] = it is the complete set (clear everything not listed). */
data class KeyStateUpdate(val replace: Boolean, val overrides: List<KeyStateOverride>)

/** Applies one update to the current overrides (PROTOCOL.md "Replacement rule"). Pure. */
fun Map<String, KeyStateOverride>.applying(update: KeyStateUpdate): Map<String, KeyStateOverride> {
    val next = if (update.replace) LinkedHashMap() else LinkedHashMap(this)
    update.overrides.forEach { override ->
        if (override.isEmpty) next.remove(override.id) else next[override.id] = override
    }
    return next
}
