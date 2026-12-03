package dev.youdroid.mobideck.desktop.server.apps

/** One application the picker can put on a key. Reference: desktop-companion/src/apps/installed-apps.ts. */
data class InstalledApp(
    /** Display name ("Visual Studio Code"). */
    val name: String,
    /** macOS `.app` bundle path / Windows `.lnk` path: what an `openApp` action opens. */
    val path: String,
)

/**
 * The installed-apps list of the key editor's app picker. The ACTIONS agent ports the discovery
 * (`/Applications`, `~/Applications`, `/System/Applications`, bundle names via `plutil`; Windows Start
 * menu shortcuts). Implementations cache the list; file I/O never runs on the caller's thread.
 */
interface InstalledAppsApi {
    /** Sorted by name (installed-apps.ts `sortApps`). [refresh] re-scans instead of using the cache. */
    suspend fun list(refresh: Boolean = false): List<InstalledApp>
}

/** Stand-in until the discovery port lands: no apps. */
object NoInstalledApps : InstalledAppsApi {
    override suspend fun list(refresh: Boolean): List<InstalledApp> = emptyList()
}
