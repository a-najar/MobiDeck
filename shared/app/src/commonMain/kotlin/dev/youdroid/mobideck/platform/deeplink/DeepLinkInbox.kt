package dev.youdroid.mobideck.platform.deeplink

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hand-off between the platform's URL entry point (iOS `onOpenURL`) and the remote-deck screen,
 * which may not exist yet when the link arrives (cold start). Holds at most one link: a newer
 * link replaces an unread one. Only `mobideck:` links get in; the screen still validates them with
 * `parsePairingLink` and asks the user to confirm — a link never pairs by itself.
 */
class DeepLinkInbox {
    private val _pending = MutableStateFlow<String?>(null)

    /** The link waiting to be shown, or null. */
    val pending: StateFlow<String?> = _pending.asStateFlow()

    /** Accepts [url] if it is a `mobideck:` link. Returns whether it was accepted. */
    fun deliver(url: String): Boolean {
        val link = url.trim()
        if (!link.startsWith(SCHEME_PREFIX, ignoreCase = true)) return false
        _pending.value = link
        return true
    }

    /** Marks [url] as handed to the screen. A newer link delivered meanwhile stays pending. */
    fun consume(url: String) {
        _pending.compareAndSet(url, null)
    }

    private companion object {
        const val SCHEME_PREFIX = "mobideck:"
    }
}
