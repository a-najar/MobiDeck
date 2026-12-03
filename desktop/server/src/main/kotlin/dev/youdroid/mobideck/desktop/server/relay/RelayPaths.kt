package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.protocol.relay.XferFile
import java.nio.file.Path
import java.text.Normalizer
import java.time.LocalDateTime

// v1.6 path rules and naming for received files. PURE. Port of desktop-companion/src/relay/paths.ts.
//
// Wire paths are relative, `/`-separated, each component 1..255 UTF-8 bytes, no `.`/`..`, no control
// characters, no `\`, no `:`, no leading `/`, no Windows-reserved names; the whole path ≤ 1024
// bytes. The receiver enforces this (BAD_PATH); the sender pre-checks with the same code.

private val CONTROL = Regex("[\\u0000-\\u001f\\u007f-\\u009f]")

/** CON, PRN, AUX, NUL, COM1-9, LPT1-9 (also with an extension: "nul.txt"), case-insensitive. */
private val WINDOWS_RESERVED = Regex("^(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³])(\\..*)?$", RegexOption.IGNORE_CASE)

/**
 * UTF-8 length as Node's `Buffer.byteLength` counts it: a lone surrogate is replaced by U+FFFD
 * (3 bytes), so the length check runs before the well-formed check, as in the reference.
 */
internal fun utf8Length(text: String): Int {
    var bytes = 0
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c.code < 0x80 -> bytes += 1
            c.code < 0x800 -> bytes += 2
            c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                bytes += 4
                i++
            }
            else -> bytes += 3
        }
        i++
    }
    return bytes
}

/** `String.prototype.isWellFormed`: no lone surrogates. */
private fun isWellFormed(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c.isHighSurrogate()) {
            if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return false
            i += 2
            continue
        }
        if (c.isLowSurrogate()) return false
        i++
    }
    return true
}

/** Why a wire path is not allowed, or null when it is fine. */
fun pathProblem(path: String): String? {
    if (path.isEmpty()) return "empty path"
    if (utf8Length(path) > RelayWire.MAX_PATH_BYTES) return "path over ${RelayWire.MAX_PATH_BYTES} bytes"
    if (path.startsWith("/")) return "absolute path"
    if ('\\' in path) return "backslash in path"
    if (':' in path) return "colon in path"
    if (CONTROL.containsMatchIn(path)) return "control character in path"
    if (!isWellFormed(path)) return "path is not valid Unicode"
    for (component in path.split('/')) {
        if (component.isEmpty()) return "empty path component"
        if (component == "." || component == "..") return "\".\" or \"..\" in path"
        if (utf8Length(component) > RelayWire.MAX_PATH_COMPONENT_BYTES) return "path component over ${RelayWire.MAX_PATH_COMPONENT_BYTES} bytes"
        if (WINDOWS_RESERVED.matches(component)) return "reserved name \"${component.take(8)}\""
    }
    return null
}

/** Case- and normalisation-insensitive key: macOS and Windows file systems treat these as one. */
internal fun collisionKey(path: String): String = Normalizer.normalize(path, Normalizer.Form.NFC).lowercase()

/** The receiver's verdict on an offer (or a part of it); [reason] is a `RelayWire` reason code. */
sealed interface OfferCheck {
    data object Ok : OfferCheck

    data class Refused(val reason: String, val message: String) : OfferCheck
}

/** The receiver's checks on an offer's file list (purpose-independent). */
fun checkOfferFiles(files: List<XferFile>, total: Long): OfferCheck {
    if (files.isEmpty()) return OfferCheck.Refused(RelayWire.ERROR, "no files")
    if (files.size > RelayWire.MAX_TRANSFER_FILES) return OfferCheck.Refused(RelayWire.TOO_LARGE, "more than ${RelayWire.MAX_TRANSFER_FILES} files")
    if (total > RelayWire.MAX_TRANSFER_BYTES) return OfferCheck.Refused(RelayWire.TOO_LARGE, "more than 2 GiB")
    if (files.sumOf { it.size } != total) return OfferCheck.Refused(RelayWire.ERROR, "file sizes do not add up to total")
    val seen = LinkedHashSet<String>()
    val dirs = HashSet<String>()
    for (file in files) {
        pathProblem(file.path)?.let { return OfferCheck.Refused(RelayWire.BAD_PATH, it) }
        val key = collisionKey(file.path)
        if (!seen.add(key)) return OfferCheck.Refused(RelayWire.BAD_PATH, "the same path twice")
        val parts = key.split('/')
        for (i in 1 until parts.size) dirs += parts.subList(0, i).joinToString("/")
    }
    // "a" as a file and "a/b" as another file can't both exist.
    if (seen.any { it in dirs }) return OfferCheck.Refused(RelayWire.BAD_PATH, "a file is also used as a folder")
    return OfferCheck.Ok
}

/** True when the offer has exactly one file at the top level (it lands as `<dir>/<name>`). */
fun isSingleFile(files: List<XferFile>): Boolean = files.size == 1 && '/' !in files[0].path

// ---- Local names ----

private val WINDOWS_FORBIDDEN = Regex("[<>\"|?*]")
private val TRAILING_DOTS_SPACES = Regex("[. ]+$")

/**
 * One path component as this computer can store it. Windows forbids `<>"|?*` and trailing dots and
 * spaces, which are fine on the wire (a Mac may send them): they become `_` locally.
 */
fun localComponent(component: String, platform: Platform): String {
    if (platform != Platform.Windows) return component
    val cleaned = component.replace(WINDOWS_FORBIDDEN, "_").replace(TRAILING_DOTS_SPACES) { "_".repeat(it.value.length) }
    return cleaned.ifEmpty { "_" }
}

/** "report.pdf" → ("report", ".pdf"); ".bashrc" → (".bashrc", ""); "a.tar.gz" → ("a.tar", ".gz"). */
fun splitExtension(name: String): Pair<String, String> {
    val dot = name.lastIndexOf('.')
    if (dot <= 0) return name to ""
    return name.substring(0, dot) to name.substring(dot)
}

/** n = 1 → the name itself; n ≥ 2 → "name (n).ext" (for a folder: "name (n)"). */
fun numberedName(name: String, n: Int, isFolder: Boolean = false): String {
    if (n <= 1) return name
    if (isFolder) return "$name ($n)"
    val (stem, ext) = splitExtension(name)
    return "$stem ($n)$ext"
}

/** The first of name, "name (2)", "name (3)", … for which [exists] is false. */
suspend fun firstFreeName(name: String, isFolder: Boolean = false, exists: suspend (String) -> Boolean): String {
    for (n in 1 until MAX_NUMBERED) {
        val candidate = numberedName(name, n, isFolder)
        if (!exists(candidate)) return candidate
    }
    throw java.io.IOException("no free name")
}

private const val MAX_NUMBERED = 10_000

private val FOLDER_UNSAFE = Regex("[\\u0000-\\u001f\\u007f/\\\\:<>\"|?*]")

/** JavaScript's `\s` (Unicode white space and line terminators), not just ASCII. */
private val JS_SPACES = Regex("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+")
private val LEADING_DOTS = Regex("^\\.+")
private const val MAX_FOLDER_NAME = 64

private fun pad(n: Int) = n.toString().padStart(2, '0')

/** "<from computer name> <YYYY-MM-DD HH.MM>" (local time), safe as a folder name everywhere. */
fun receivedFolderName(fromName: String, at: LocalDateTime): String {
    val name = fromName
        .replace(FOLDER_UNSAFE, " ")
        .replace(JS_SPACES, " ")
        .trim()
        .replace(LEADING_DOTS, "")
        .take(MAX_FOLDER_NAME)
        .trim()
    val stamp = "${at.year}-${pad(at.monthValue)}-${pad(at.dayOfMonth)} ${pad(at.hour)}.${pad(at.minute)}"
    return "${name.ifEmpty { "Computer" }} $stamp"
}

/**
 * Joins a checked wire path under [root] and re-checks that the result is still inside it (defence
 * in depth on top of [pathProblem]). Null if it would escape.
 */
fun safeJoin(root: Path, wirePath: String, platform: Platform): Path? {
    if (pathProblem(wirePath) != null) return null
    val base = root.toAbsolutePath().normalize()
    var joined = base
    for (part in wirePath.split('/')) joined = joined.resolve(localComponent(part, platform))
    joined = joined.normalize()
    if (joined == base || !joined.startsWith(base)) return null
    return joined
}

/** The wire path for a local relative path (always `/`-separated). */
fun toWirePath(relative: String): String = relative.split(Regex("[\\\\/]+")).filter { it.isNotEmpty() }.joinToString("/")
