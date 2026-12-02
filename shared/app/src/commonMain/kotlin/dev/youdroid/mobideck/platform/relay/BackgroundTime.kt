package dev.youdroid.mobideck.platform.relay

/**
 * Extra running time the OS may grant after the app leaves the foreground (iOS: a UIKit background
 * task). A port, so the relay's background policy ([RelayBackgroundKeeper]) is common and tested
 * without UIKit. Main thread only.
 */
interface BackgroundTime {

    /**
     * Asks for time to finish work. Returns null when the OS grants none (no time left).
     *
     * [onExpired] runs on the main thread when the OS is about to suspend the app; the grant ends
     * itself right after it, so the app is never killed for overrunning. Work started inside it may
     * not finish: it is the last resort, not the place to wind down.
     */
    fun request(name: String, onExpired: () -> Unit): Grant?

    /**
     * Milliseconds left before the OS suspends the app, or null while the app is in the foreground
     * (no deadline). Polled to wind down ahead of the deadline.
     */
    fun remainingMs(): Long?

    /** Held while the work runs. [release] is safe to call more than once. */
    fun interface Grant {
        fun release()
    }
}
