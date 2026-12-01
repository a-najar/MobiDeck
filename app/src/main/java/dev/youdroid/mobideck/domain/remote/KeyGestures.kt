package dev.youdroid.mobideck.domain.remote

/** PROTOCOL.md v1.4 press gestures. [wire] is the `gesture` value on the wire. */
enum class KeyGesture(val wire: String) {
    Tap("tap"),
    Hold("hold"),
    Double("double"),
    ;

    companion object {
        /** Keys advertise only the extra gestures (tap is implied); unknown names are ignored. */
        fun fromWire(name: String): KeyGesture? = entries.firstOrNull { it.wire == name }
    }
}

/** Client gesture timing (normative, PROTOCOL.md v1.4 "Gestures"). */
object GestureTiming {
    /** Finger down this long on a key that advertises hold → `hold` fires (release then sends nothing). */
    const val HOLD_MS = 500L

    /** A second tap starting this soon after the first release → `double` (only on keys that advertise it). */
    const val DOUBLE_TAP_MS = 300L
}

/** Folder navigation limits (PROTOCOL.md v1.4 "Layout additions"). */
object FolderRules {
    const val MAX_DEPTH = 8
}
