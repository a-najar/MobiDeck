package dev.youdroid.mobideck.desktop.server.follow

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.strip.HelperScripts
import dev.youdroid.mobideck.desktop.server.strip.LineSpawner
import dev.youdroid.mobideck.desktop.server.strip.LineWatcher
import dev.youdroid.mobideck.desktop.server.strip.RestartTimer
import dev.youdroid.mobideck.desktop.server.strip.SystemLineSpawner
import dev.youdroid.mobideck.desktop.server.strip.SystemRestartTimer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

// Which app is frontmost on this computer, so the strip's app region and follow-the-app can react.
// Port of desktop-companion/src/strip/frontmost.ts:
// macOS: one long-running `osascript -l JavaScript` loop asks NSWorkspace every ~700 ms (spinning the
// run loop so NSWorkspace sees app switches) and prints a JSON line only when it changes.
// Windows: one long-running PowerShell loop reads GetForegroundWindow → process (UNTESTED).
// Scripts are constants; nothing user-supplied is ever spliced into them.

object FrontmostScripts {
    const val POLL_INTERVAL_S = 0.7

    val MAC_FRONTMOST_JXA = """ObjC.import('AppKit');
${HelperScripts.JXA_PARENT_WATCH}
function run() {
  var out = ${'$'}.NSFileHandle.fileHandleWithStandardOutput;
  var last = '';
  while (!mdParentGone()) {
    var line = '';
    var a = ${'$'}.NSWorkspace.sharedWorkspace.frontmostApplication;
    if (a && !a.isNil()) {
      line = JSON.stringify({
        name: ObjC.unwrap(a.localizedName) || '',
        bundleId: ObjC.unwrap(a.bundleIdentifier) || '',
        path: a.bundleURL.isNil() ? '' : (ObjC.unwrap(a.bundleURL.path) || ''),
        pid: a.processIdentifier
      });
    }
    if (line !== last) {
      last = line;
      if (line) out.writeData(${'$'}(line + '\n').dataUsingEncoding(${'$'}.NSUTF8StringEncoding));
    }
    ${'$'}.NSRunLoop.currentRunLoop.runUntilDate(${'$'}.NSDate.dateWithTimeIntervalSinceNow($POLL_INTERVAL_S));
  }
}"""

    val WINDOWS_FRONTMOST_SCRIPT = """${'$'}ErrorActionPreference = 'SilentlyContinue';
Add-Type @'
using System; using System.Runtime.InteropServices;
public static class MdFg {
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
}
'@;
${'$'}last = '';
while (-not ${HelperScripts.POWERSHELL_PARENT_GONE}) {
  ${'$'}line = '';
  ${'$'}h = [MdFg]::GetForegroundWindow();
  if (${'$'}h -ne [IntPtr]::Zero) {
    ${'$'}fgPid = 0; [void][MdFg]::GetWindowThreadProcessId(${'$'}h, [ref]${'$'}fgPid);
    ${'$'}p = Get-Process -Id ${'$'}fgPid;
    if (${'$'}p) {
      ${'$'}desc = ${'$'}p.Description; if (-not ${'$'}desc) { ${'$'}desc = ${'$'}p.ProcessName }
      ${'$'}line = (@{ name = ${'$'}desc; exe = ${'$'}p.ProcessName; path = ${'$'}p.Path; pid = ${'$'}p.Id } | ConvertTo-Json -Compress);
    }
  }
  if (${'$'}line -and ${'$'}line -ne ${'$'}last) { ${'$'}last = ${'$'}line; [Console]::Out.WriteLine(${'$'}line); [Console]::Out.Flush() }
  Start-Sleep -Milliseconds ${Math.round(POLL_INTERVAL_S * 1000)};
}"""

    fun frontmostCommand(platform: Platform, parentEnv: Map<String, String> = HelperScripts.parentEnv()): Command? = when (platform) {
        Platform.Mac -> Command(HelperScripts.OSASCRIPT, listOf("-l", "JavaScript", "-e", MAC_FRONTMOST_JXA))
        Platform.Windows -> Command(HelperScripts.POWERSHELL, HelperScripts.POWERSHELL_FLAGS + WINDOWS_FRONTMOST_SCRIPT, parentEnv)
        Platform.Unsupported -> null
    }

    private fun JsonObject.text(key: String, max: Int): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() && it.length <= max }

    /** One helper line → app, or null for anything malformed. */
    fun parseFrontmostLine(line: String): FrontmostAppInfo? {
        val data = runCatching { Json.parseToJsonElement(line) }.getOrNull() as? JsonObject ?: return null
        val exe = data.text("exe", MAX_NAME)
        val name = data.text("name", MAX_NAME) ?: exe ?: return null
        val pid = (data["pid"] as? JsonPrimitive)?.takeIf { !it.isString }?.let { p -> p.longOrNull ?: p.content.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 }?.toLong() }
        return FrontmostAppInfo(name, data.text("bundleId", MAX_NAME), data.text("path", MAX_PATH), exe, pid)
    }

    private const val MAX_NAME = 256
    private const val MAX_PATH = 1024
}

/** Same app as far as the strip is concerned (pid aside: a relaunched app is the same app). */
fun sameApp(a: FrontmostAppInfo?, b: FrontmostAppInfo?): Boolean {
    if (a == null || b == null) return a == b
    return a.name == b.name && a.bundleId == b.bundleId && a.path == b.path && a.exe == b.exe
}

/** Bundle ids of MobiDeck itself: the Electron app and this Kotlin build. */
val MOBIDECK_BUNDLE_IDS: Set<String> = setOf("dev.youdroid.mobideck.companion", "dev.youdroid.mobideck.companion.beta")

/** True for MobiDeck's own window: switching to it must not change the phone's strip or page. */
fun isSelf(app: FrontmostAppInfo, ownPid: Long = ProcessHandle.current().pid()): Boolean = app.pid == ownPid || app.bundleId in MOBIDECK_BUNDLE_IDS

/**
 * The real [FrontmostApp]: the platform's helper over a [LineWatcher]. Emits only changes, never
 * MobiDeck itself (switching to its window keeps the previous app).
 */
class ProcessFrontmostApp(
    platform: Platform,
    warn: (String) -> Unit = {},
    spawner: LineSpawner = SystemLineSpawner,
    timer: RestartTimer = SystemRestartTimer,
    private val ignore: (FrontmostAppInfo) -> Boolean = { isSelf(it) },
) : FrontmostApp {
    private val lock = Any()
    private var listener: ((FrontmostAppInfo) -> Unit)? = null

    /** Kept across stop / start: a restart reporting the same app doesn't re-emit it. */
    private var last: FrontmostAppInfo? = null

    private val watcher: LineWatcher? = FrontmostScripts.frontmostCommand(platform)?.let { command ->
        LineWatcher(command, spawner, onLine = ::onLine, warn = warn, name = "Frontmost-app watcher", timer = timer)
    }

    /** False on platforms without a helper (the companion then has no frontmost app). */
    val supported: Boolean get() = watcher != null

    override fun start(onChange: (FrontmostAppInfo) -> Unit) {
        synchronized(lock) { listener = onChange }
        watcher?.start()
    }

    override fun stop() {
        watcher?.stop()
        synchronized(lock) { listener = null }
    }

    private fun onLine(line: String) {
        val app = FrontmostScripts.parseFrontmostLine(line) ?: return
        val deliver = synchronized(lock) {
            if (ignore(app) || sameApp(app, last)) return
            last = app
            listener
        }
        deliver?.invoke(app)
    }
}
