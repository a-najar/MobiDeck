package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

// The clipboard reader the HISTORY polls (port of desktop-companion/src/clipboard/os-reader.ts):
// macOS through a constant JXA script (NSPasteboard: change count + the concealed / transient
// markers password managers set), Windows through a constant PowerShell script. AWT cannot see those
// markers, so history polling never goes through AWT on these platforms; AWT serves the relay's
// read / write ([AwtClipboard]). The process runner is injected: tests check the exact commands and
// parse canned output without touching the real clipboard.

/** Runs one command and returns its stdout; throws when it fails or times out. Blocking. */
fun interface CaptureRunner {
    fun run(command: Command): String
}

/**
 * [ProcessBuilder] runner: argv only (no shell), the command's env on top of ours, a 5 s timeout and
 * at most 64 KiB of output (os-reader.ts `runCapture`, `execFile(..., { timeout })`).
 *
 * The deadline covers the whole run, not just the wait after stdout closes: stdout is drained on a
 * daemon thread while this thread waits, so a helper that stalls (a hung app owing lazy pasteboard
 * data, a loaded system) is killed after [timeoutMs] instead of blocking the poll forever. Output
 * past [maxOutput] kills the helper at once.
 */
class ProcessCaptureRunner(
    private val timeoutMs: Long = RUN_TIMEOUT_MS,
    private val maxOutput: Int = MAX_OUTPUT,
    private val start: (Command) -> Process = ::startProcess,
) : CaptureRunner {
    override fun run(command: Command): String {
        val process = start(command)
        try {
            val out = ByteArrayOutputStream()
            val overflow = java.util.concurrent.atomic.AtomicBoolean(false)
            val drain = Thread({ drainInto(process, out, overflow) }, "clipboard-helper-stdout").apply {
                isDaemon = true
                start()
            }
            if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                if (overflow.get()) throw IOException("clipboard helper output too large")
                throw IOException("clipboard helper timed out")
            }
            // Exited: stdout reaches EOF unless a grandchild still holds it; never wait past the deadline.
            drain.join(timeoutMs)
            if (overflow.get()) throw IOException("clipboard helper output too large")
            if (drain.isAlive) throw IOException("clipboard helper timed out")
            if (process.exitValue() != 0) throw IOException("clipboard helper exited with ${process.exitValue()}")
            return synchronized(out) { out.toString(Charsets.UTF_8) }
        } finally {
            process.destroyForcibly()
        }
    }

    private fun drainInto(process: Process, out: ByteArrayOutputStream, overflow: java.util.concurrent.atomic.AtomicBoolean) {
        try {
            process.inputStream.use { input ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) return
                    synchronized(out) {
                        if (out.size() + n > maxOutput) {
                            overflow.set(true)
                            process.destroyForcibly()
                            return
                        }
                        out.write(buffer, 0, n)
                    }
                }
            }
        } catch (_: IOException) {
            // The stream was closed under us (the helper was killed): the waiting thread reports it.
        }
    }

    companion object {
        const val RUN_TIMEOUT_MS = 5_000L
        const val MAX_OUTPUT = 64 * 1024
        private const val BUFFER = 8 * 1024

        private fun startProcess(command: Command): Process {
            val builder = ProcessBuilder(listOf(command.file) + command.args).redirectError(ProcessBuilder.Redirect.DISCARD)
            builder.environment().putAll(command.env)
            return builder.start()
        }
    }
}

/** The reference's command scripts and strict output parser (pure). */
object OsClipboardScripts {
    const val MAC_POLL_MS = 1_000L
    const val WINDOWS_POLL_MS = 2_000L

    /** Pasteboard types that mean "don't record this" (http://nspasteboard.org and vendors). */
    val MAC_CONCEALED_TYPES: List<String> = listOf(
        "org.nspasteboard.ConcealedType",
        "org.nspasteboard.TransientType",
        "org.nspasteboard.AutoGeneratedType",
        "com.agilebits.onepassword",
        "de.petermaurer.TransientPasteboardType",
        "com.typeit4me.clipping",
        "Pasteboard generator type",
    )

    /** Windows clipboard formats password managers set to stay out of clipboard history. */
    val WINDOWS_CONCEALED_FORMATS: List<String> = listOf(
        "ExcludeClipboardContentFromMonitorProcessing",
        "CanIncludeInClipboardHistory",
        "Clipboard Viewer Ignore",
    )

    // Constant source, byte for byte the reference's (the concealed list is a constant here; MD_SINCE
    // and MD_MAX come from the environment). Prints one JSON object.
    val MAC_CLIPBOARD_JXA: String = """ObjC.import('AppKit');
var HIDDEN = ${jsonArray(MAC_CONCEALED_TYPES)};
function run() {
  var env = ${'$'}.NSProcessInfo.processInfo.environment;
  var since = ObjC.unwrap(env.objectForKey('MD_SINCE')) || '';
  var max = parseInt(ObjC.unwrap(env.objectForKey('MD_MAX')), 10) || 2000;
  var pb = ${'$'}.NSPasteboard.generalPasteboard;
  var count = Number(pb.changeCount);
  if (String(count) === since) return JSON.stringify({ changeCount: count });
  var types = ObjC.deepUnwrap(pb.types) || [];
  for (var i = 0; i < types.length; i++) {
    if (HIDDEN.indexOf(types[i]) >= 0) return JSON.stringify({ changeCount: count, concealed: true });
  }
  var s = pb.stringForType(${'$'}.NSPasteboardTypeString);
  if (!s || s.isNil()) return JSON.stringify({ changeCount: count });
  var text = ObjC.unwrap(s);
  if (text.length > max) return JSON.stringify({ changeCount: count, tooLong: true });
  return JSON.stringify({ changeCount: count, text: text });
}"""

    val WINDOWS_CLIPBOARD_SCRIPT: String = listOf(
        "\$ErrorActionPreference = 'Stop'",
        "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8",
        "Add-Type -AssemblyName System.Windows.Forms",
        "\$d = [System.Windows.Forms.Clipboard]::GetDataObject()",
        "\$r = @{}",
        "\$hidden = @(${WINDOWS_CONCEALED_FORMATS.joinToString(", ") { "'$it'" }})",
        "if (\$d -ne \$null) {",
        "  if (@(\$hidden | Where-Object { \$d.GetDataPresent(\$_) }).Count -gt 0) { \$r.concealed = \$true }",
        "  elseif (\$d.GetDataPresent([System.Windows.Forms.DataFormats]::UnicodeText)) {",
        "    \$t = [string]\$d.GetData([System.Windows.Forms.DataFormats]::UnicodeText)",
        "    if (\$t.Length -gt [int]\$env:MD_MAX) { \$r.tooLong = \$true } else { \$r.text = \$t }",
        "  }",
        "}",
        "ConvertTo-Json -Compress \$r",
    ).joinToString("\n")

    /** os-reader.ts `clipboardCommand`; null on a platform without a reader. */
    fun clipboardCommand(platform: Platform, since: Long?): Command? = when (platform) {
        Platform.Mac -> Command(
            "/usr/bin/osascript",
            listOf("-l", "JavaScript", "-e", MAC_CLIPBOARD_JXA),
            mapOf("MD_MAX" to ClipboardHistoryRules.MAX_CLIP_TEXT.toString(), "MD_SINCE" to (since?.toString() ?: "")),
        )
        Platform.Windows -> Command(
            "powershell.exe",
            listOf("-NoProfile", "-NonInteractive", "-STA", "-Command", WINDOWS_CLIPBOARD_SCRIPT),
            mapOf("MD_MAX" to ClipboardHistoryRules.MAX_CLIP_TEXT.toString()),
        )
        Platform.Unsupported -> null
    }

    /** Strict parse of the helper's output (os-reader.ts `parseClipboardOutput`); anything unexpected → null. */
    fun parseClipboardOutput(stdout: String): ClipboardSnapshot? {
        val raw = try {
            Json.parseToJsonElement(stdout.trim())
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (raw !is JsonObject) return null
        var changeCount: Long? = null
        raw["changeCount"]?.let { value ->
            changeCount = safeInteger(value) ?: return null
        }
        if (raw["concealed"].isTrue()) return ClipboardSnapshot(changeCount = changeCount, concealed = true)
        if (raw["tooLong"].isTrue()) return ClipboardSnapshot(changeCount = changeCount, tooLong = true)
        val text = (raw["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (text != null && text.length > ClipboardHistoryRules.MAX_CLIP_TEXT) return ClipboardSnapshot(changeCount = changeCount, tooLong = true)
        return ClipboardSnapshot(changeCount = changeCount, text = text)
    }

    private fun safeInteger(value: kotlinx.serialization.json.JsonElement): Long? {
        val primitive = value as? JsonPrimitive ?: return null
        if (primitive.isString || primitive.booleanOrNull != null) return null
        val number = primitive.doubleOrNull ?: return null
        if (!number.isFinite() || number % 1.0 != 0.0 || kotlin.math.abs(number) > MAX_SAFE_INTEGER) return null
        return number.toLong()
    }

    private fun kotlinx.serialization.json.JsonElement?.isTrue(): Boolean =
        (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true

    /** `JSON.stringify` of a string array (the names hold no characters that need escaping beyond quotes). */
    private fun jsonArray(items: List<String>): String = kotlinx.serialization.json.JsonArray(items.map(::JsonPrimitive)).toString()

    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991.0
}

/**
 * The history's reader for this platform (os-reader.ts `createOsClipboardReader`): every call spawns
 * the helper through [run] on [io]. A failed run or unexpected output throws (the poll is retried on
 * the next tick). [readText] never returns concealed text.
 */
class OsClipboardReader(
    private val platform: Platform,
    private val run: CaptureRunner = ProcessCaptureRunner(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    init {
        require(platform != Platform.Unsupported) { "no clipboard reader on this platform" }
    }

    val pollIntervalMs: Long = if (platform == Platform.Mac) OsClipboardScripts.MAC_POLL_MS else OsClipboardScripts.WINDOWS_POLL_MS

    suspend fun poll(since: Long?): ClipboardSnapshot = withContext(io) {
        val command = checkNotNull(OsClipboardScripts.clipboardCommand(platform, since))
        OsClipboardScripts.parseClipboardOutput(run.run(command)) ?: throw IOException("unexpected clipboard helper output")
    }

    suspend fun readText(): String? = poll(null).text

    companion object {
        /** The reader for [platform], or null where there is none. */
        fun forPlatform(platform: Platform, run: CaptureRunner = ProcessCaptureRunner()): OsClipboardReader? =
            if (platform == Platform.Unsupported) null else OsClipboardReader(platform, run)
    }
}
