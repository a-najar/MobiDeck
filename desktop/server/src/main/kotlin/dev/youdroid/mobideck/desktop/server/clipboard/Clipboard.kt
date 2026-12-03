package dev.youdroid.mobideck.desktop.server.clipboard

import java.nio.file.Path

// Phase 4 seam: the OS clipboard, used by the clipboard history (polling, `pasteClip`,
// `{clipboard}` snippets) and the v1.6 relay (send / receive text, images, files).
// References: desktop-companion/src/clipboard/os-reader.ts (history polling, concealed items),
// src/relay/deps.ts `RelayClipboard` + os-clipboard.ts (relay read / write).
// The CLIPBOARD agent writes the AWT adapter (on Dispatchers.IO); tests use `FakeClipboard`.

/** What is on the clipboard, as the relay reads and writes it. */
sealed interface ClipContent {
    data class Text(val text: String) : ClipContent

    /** PNG bytes (an image of any other format is converted by the adapter, or reported [Unsupported]). */
    class Image(val png: ByteArray) : ClipContent {
        override fun equals(other: Any?): Boolean = other is Image && other.png.contentEquals(png)

        override fun hashCode(): Int = png.contentHashCode()

        override fun toString(): String = "Image(${png.size} bytes)"
    }

    /** Files copied in Finder / Explorer (absolute paths). */
    data class Files(val paths: List<Path>) : ClipContent

    data object Empty : ClipContent

    /** Something this adapter can't read or send (or a concealed item: never handed over). */
    data object Unsupported : ClipContent
}

/**
 * One cheap look for the history poller (os-reader.ts `ClipboardSnapshot`). [changeCount] is null
 * where the platform has none (AWT): the history then compares by text.
 */
data class ClipboardSnapshot(
    val changeCount: Long? = null,
    /** Plain text that may be kept (≤ the poll's `maxTextChars`). */
    val text: String? = null,
    /** A password manager marked it concealed / transient: never kept, its text never read. */
    val concealed: Boolean = false,
    /** Longer than the poll's `maxTextChars`: skipped, not truncated. */
    val tooLong: Boolean = false,
)

sealed interface ClipboardWrite {
    data object Written : ClipboardWrite

    /** This adapter cannot write that kind (the relay receiver answers `UNSUPPORTED`). */
    data object Unsupported : ClipboardWrite

    /** User-facing; nothing was written. */
    data class Failed(val message: String) : ClipboardWrite
}

/**
 * The OS clipboard. Every member suspends and implementations do their work on the IO dispatcher
 * (AWT `Toolkit.getSystemClipboard()` can block), so callers may use it from any thread, never
 * blocking the UI. Tests ALWAYS use the fake; nothing in a test may touch the real clipboard.
 */
interface Clipboard {
    /** How often the history should poll this clipboard. */
    val pollIntervalMs: Long get() = DEFAULT_POLL_MS

    /**
     * Whether the history may poll this clipboard at all. False where it could not see the password
     * managers' concealed markers (no native reader: the reference never polls there).
     */
    val canPollHistory: Boolean get() = true

    /**
     * History polling: when the platform's change count still equals [since], the adapter may answer
     * just `ClipboardSnapshot(changeCount)` without reading the text. Text longer than [maxTextChars]
     * is reported [ClipboardSnapshot.tooLong]; concealed items [ClipboardSnapshot.concealed].
     */
    suspend fun poll(since: Long?, maxTextChars: Int): ClipboardSnapshot

    /** The clipboard's text for `{clipboard}`, or null when it holds none. */
    suspend fun readText(): String?

    /** The whole content for the relay (text ≤ 16 MiB, PNG ≤ 64 MiB are the relay's limits, not the adapter's). */
    suspend fun read(): ClipContent

    suspend fun write(content: ClipContent): ClipboardWrite

    companion object {
        const val DEFAULT_POLL_MS = 1_000L
    }
}

/** Stand-in until the AWT adapter is wired: an empty clipboard that writes nothing. */
object NoClipboard : Clipboard {
    override val canPollHistory: Boolean get() = false

    override suspend fun poll(since: Long?, maxTextChars: Int) = ClipboardSnapshot()

    override suspend fun readText(): String? = null

    override suspend fun read(): ClipContent = ClipContent.Empty

    override suspend fun write(content: ClipContent): ClipboardWrite = ClipboardWrite.Unsupported
}
