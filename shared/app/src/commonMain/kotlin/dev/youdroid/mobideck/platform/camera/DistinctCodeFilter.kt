package dev.youdroid.mobideck.platform.camera

/**
 * The camera sees the same code many times a second; report each distinct text once.
 * A different code in between makes the first one reportable again (the user re-aimed).
 * Not thread-safe: call it from one thread (the camera callback queue).
 */
class DistinctCodeFilter {
    private var last: String? = null

    /** True when [text] is a decoded code that differs from the previous one reported. */
    fun accept(text: String?): Boolean {
        if (text.isNullOrEmpty() || text == last) return false
        last = text
        return true
    }
}
