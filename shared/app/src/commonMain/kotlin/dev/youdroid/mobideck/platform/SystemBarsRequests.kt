package dev.youdroid.mobideck.platform

/**
 * Whether anything on screen wants the system bars hidden, for a host that applies it itself
 * (iOS: the SwiftUI host hides the status bar and auto-hides the home indicator).
 * Requests nest: the bars stay hidden until the last one is released. Main thread only, like the UI.
 */
class SystemBarsRequests {
    private var openRequests = 0
    private val observers = mutableListOf<(Boolean) -> Unit>()

    /** True while at least one request is open. */
    val isHidden: Boolean get() = openRequests > 0

    /** Asks for hidden bars until the returned request is released. Releasing twice is a no-op. */
    fun requestHidden(): Request {
        changeCount(+1)
        return Request()
    }

    /** Calls [onChange] now with the current value, then on every change, until cancelled. */
    fun observe(onChange: (Boolean) -> Unit): Observation {
        observers += onChange
        onChange(isHidden)
        return Observation(onChange)
    }

    private fun changeCount(delta: Int) {
        val before = isHidden
        openRequests += delta
        if (isHidden != before) observers.toList().forEach { it(isHidden) }
    }

    inner class Request internal constructor() {
        private var released = false

        fun release() {
            if (released) return
            released = true
            changeCount(-1)
        }
    }

    inner class Observation internal constructor(private val onChange: (Boolean) -> Unit) {
        fun cancel() {
            observers -= onChange
        }
    }
}
