package dev.youdroid.mobideck.desktop.server

/**
 * Time source. Every rule that depends on time (rate limits, pairing timestamps, stuck-button
 * release, handshake timeout bookkeeping) takes a [Clock] so tests never sleep.
 */
fun interface Clock {
    /** Milliseconds since the Unix epoch. */
    fun nowMillis(): Long
}

/** The real wall clock. */
object SystemClock : Clock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}
