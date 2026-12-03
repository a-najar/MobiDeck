package dev.youdroid.mobideck.desktop.server.follow

/**
 * Which app is frontmost on this computer: the touch strip's app region and follow-the-frontmost-app
 * (`showPage`) both listen. Port of `FrontmostSource` in desktop-companion/src/strip/frontmost.ts.
 *
 * Contract (as in the reference):
 * - [start] starts watching; [onChange] gets each new frontmost app, never the same one twice in a
 *   row. [stop] ends it. One real source = one long-running helper (the reference's JXA loop over
 *   stdout, `line-process.ts`; JNA later), so the companion wraps it in a hub that fans out to
 *   several subscribers (follow/shared-frontmost.ts) — that hub is STRIP-FOLLOW's, not this port's.
 * - The helper script is a constant; nothing user-supplied is spliced into it.
 */
interface FrontmostApp {
    fun start(onChange: (FrontmostAppInfo) -> Unit)

    fun stop()
}

data class FrontmostAppInfo(
    /** Display name ("Safari"; on Windows the file description or process name). */
    val name: String,
    /** macOS bundle identifier. */
    val bundleId: String? = null,
    /** macOS .app path or Windows .exe path (used for the app's icon). */
    val path: String? = null,
    /** Windows process name without ".exe". */
    val exe: String? = null,
    val pid: Long? = null,
)
