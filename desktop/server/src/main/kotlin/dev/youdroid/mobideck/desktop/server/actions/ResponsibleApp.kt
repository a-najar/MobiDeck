package dev.youdroid.mobideck.desktop.server.actions

/**
 * Which app macOS attributes our keystrokes to for the Accessibility permission: the
 * "responsible" app, i.e. the first `.app` bundle up the parent-process chain (Terminal, an IDE,
 * or MobiDeck.app itself). Reference: desktop-companion/src/responsible-app.ts. The walk is pure;
 * [lookupProcess] is the OS edge.
 */
object ResponsibleApp {
    private val BUNDLE_EXECUTABLE = Regex("\\.app/Contents/MacOS/[^/]+$")
    private val OUTERMOST_BUNDLE = Regex("^(?:.*?/)?([^/]+)\\.app/")
    private const val MAX_DEPTH = 32

    data class ProcessInfo(val parentPid: Long, val command: String)

    /**
     * "/Applications/Android Studio.app/Contents/MacOS/studio" → "Android Studio". For helpers
     * nested in another bundle the OUTERMOST bundle is the one System Settings shows, so it wins.
     */
    fun appNameFromExecutable(path: String): String? {
        if (!BUNDLE_EXECUTABLE.containsMatchIn(path)) return null
        return OUTERMOST_BUNDLE.find(path)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
    }

    /** Walks from [selfExecutable] / [startPid] up through parents until an app bundle executable. */
    fun find(selfExecutable: String, startPid: Long, lookup: (Long) -> ProcessInfo?): String? {
        appNameFromExecutable(selfExecutable)?.let { return it }
        var pid = startPid
        repeat(MAX_DEPTH) {
            if (pid <= 1) return null
            val info = lookup(pid) ?: return null
            appNameFromExecutable(info.command)?.let { return it }
            if (info.parentPid == pid) return null
            pid = info.parentPid
        }
        return null
    }

    /** The responsible app of this JVM on macOS, or null elsewhere / when it can't be told. */
    fun detect(platform: Platform = Platform.current()): String? {
        if (platform != Platform.Mac) return null
        val self = ProcessHandle.current()
        val executable = self.info().command().orElse("")
        val parent = self.parent().map { it.pid() }.orElse(0L)
        return find(executable, parent, ::lookupProcess)
    }

    private fun lookupProcess(pid: Long): ProcessInfo? {
        val handle = ProcessHandle.of(pid).orElse(null) ?: return null
        val command = handle.info().command().orElse(null) ?: return null
        return ProcessInfo(handle.parent().map { it.pid() }.orElse(0L), command)
    }
}
