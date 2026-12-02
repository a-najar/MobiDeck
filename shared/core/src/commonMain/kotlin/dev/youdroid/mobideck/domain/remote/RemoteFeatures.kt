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
    /** v1.5: the desktop relays this phone's camera to the Mac (`cameraStatus` + binary JPEG frames). */
    const val CAMERA = "camera"
    /** v1.6: the desktop takes part in clipboard and file transfers routed through this phone. */
    const val RELAY = "relay"
}

/** What this app can render; sent on hello/pair (informational for the desktop). */
object ClientFeatures {
    /** v1.5: the phone can stream its camera (Webcam mode). */
    const val CAMERA = "camera"
    /** v1.6: the phone routes clipboard and file transfers between computers. */
    const val RELAY = "relay"

    val ALL: List<String> = listOf("keyState", "gestures", "folders", "followApp", "profiles", "pointer", "keyboard", CAMERA, RELAY)
}
