package dev.youdroid.mobideck.platform.deeplink

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * Hand-off between the platform's URL entry point (iOS `onOpenURL`) and the remote-deck screen,
 * which may not exist yet when the link arrives (cold start, or the app still inactive behind the
 * system's "Open in MobiDeck?" prompt). A link delivered before anyone listens is kept and replayed
 * to the first [receiveEach] that starts; each delivery reaches exactly one receiver, once.
 *
 * Holds at most one link: a newer link replaces an unread one. Only `mobideck:` links get in; the
 * screen still validates them with `parsePairingLink` and asks the user to confirm — a link never
 * pairs by itself.
 */
class DeepLinkInbox {
    // Each delivery is a distinct value, so the same URL opened twice is two deliveries even when a
    // slow receiver never observes the empty state in between (a StateFlow skips equal values).
    private val deliveries = MutableStateFlow<Delivery?>(null)
    private var nextId = 0L

    /** The link waiting to be handed out, or null. */
    val pending: String? get() = deliveries.value?.url

    /** Accepts [url] if it is a `mobideck:` link. Returns whether it was accepted. */
    fun deliver(url: String): Boolean {
        val link = url.trim()
        if (!link.startsWith(SCHEME_PREFIX, ignoreCase = true)) return false
        deliveries.value = Delivery(nextId++, link)
        return true
    }

    /** Takes the waiting link, or null. Atomic: a delivery is never taken twice. */
    fun take(): String? = deliveries.getAndUpdate { null }?.url

    /**
     * Hands every link — the one already waiting, then each new one — to [onLink], until cancelled.
     * It collects the flow itself rather than going through Compose state, so a link is handed over
     * as soon as the main thread runs, not on the next frame (iOS stops frames while inactive).
     */
    suspend fun receiveEach(onLink: (String) -> Unit): Nothing {
        deliveries.collect { delivery -> if (delivery != null) take()?.let(onLink) }
    }

    private data class Delivery(val id: Long, val url: String)

    private companion object {
        const val SCHEME_PREFIX = "mobideck:"
    }
}
