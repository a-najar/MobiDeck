package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.actions.Platform

/**
 * The companion's [Clipboard]: history polling and `{clipboard}` go through the platform's native
 * [reader] when there is one (macOS JXA / Windows PowerShell: they see the password managers'
 * concealed markers, AWT does not), the relay's whole-content [read] / [write] through [transfer]
 * (AWT). Without a reader (Linux) the history never polls and `{clipboard}` reads nothing, as in the
 * reference (`createOsClipboardReader('unsupported')` is undefined): AWT cannot tell a password
 * manager's copy from any other, so it is used for the relay only.
 */
class SystemClipboard(
    private val reader: OsClipboardReader?,
    private val transfer: Clipboard,
) : Clipboard {
    override val pollIntervalMs: Long get() = reader?.pollIntervalMs ?: transfer.pollIntervalMs

    override val canPollHistory: Boolean get() = reader != null

    override suspend fun poll(since: Long?, maxTextChars: Int): ClipboardSnapshot {
        val history = reader ?: return ClipboardSnapshot()
        val snapshot = history.poll(since)
        // The helper caps at MAX_CLIP_TEXT; a caller asking for less still gets "too long", never the text.
        val text = snapshot.text
        return if (text != null && text.length > maxTextChars) snapshot.copy(text = null, tooLong = true) else snapshot
    }

    /** Never a concealed item's text (the native reader reports those without it). */
    override suspend fun readText(): String? = reader?.readText()

    override suspend fun read(): ClipContent = transfer.read()

    override suspend fun write(content: ClipContent): ClipboardWrite = transfer.write(content)

    companion object {
        /** The real one for [platform]: the native reader where the reference has one, AWT for the rest. */
        fun forPlatform(platform: Platform): SystemClipboard = SystemClipboard(OsClipboardReader.forPlatform(platform), AwtClipboard())
    }
}
