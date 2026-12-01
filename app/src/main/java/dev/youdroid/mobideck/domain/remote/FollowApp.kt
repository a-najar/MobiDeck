package dev.youdroid.mobideck.domain.remote

/**
 * PROTOCOL.md v1.4 `showPage`: the computer's frontmost app changed and the desktop profile maps it
 * to [pageId]. The phone jumps there unless the user turned "Follow computer's app" off or a key is
 * held; unknown page ids are ignored. [appName] is display-only.
 */
data class ShowPageHint(val pageId: String, val appName: String?)
