package dev.youdroid.mobideck

import dev.youdroid.mobideck.platform.deeplink.DeepLinkInbox

/** Links opened while the app runs or that launched it; read by the root composable (MainViewController). */
internal val iosDeepLinks = DeepLinkInbox()

/**
 * Swift entry point for `mobideck://` URLs (`DeepLinkKt.handleDeepLink(url:)` from SwiftUI `onOpenURL`).
 * The link only opens the pairing confirmation screen; it never pairs by itself.
 */
fun handleDeepLink(url: String) {
    iosDeepLinks.deliver(url)
}
