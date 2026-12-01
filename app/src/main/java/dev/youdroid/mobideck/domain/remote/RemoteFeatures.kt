package dev.youdroid.mobideck.domain.remote

/**
 * PROTOCOL.md v1.4 capability names. The server advertises [ServerFeatures]; a client must only
 * send a v1.4 client→server message (or a non-tap gesture) when its feature is advertised.
 */
object ServerFeatures {
    const val GESTURES = "gestures"
    const val PROFILES = "profiles"
    const val POINTER = "pointer"
    const val KEYBOARD = "keyboard"
}

/** What this app can render; sent on hello/pair (informational for the desktop). */
object ClientFeatures {
    val ALL: List<String> = listOf("keyState", "gestures", "folders", "followApp", "profiles", "pointer", "keyboard")
}
