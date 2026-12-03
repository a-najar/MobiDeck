package dev.youdroid.mobideck.desktop.server.apps

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One application the picker can put on a key. Reference: desktop-companion/src/apps/installed-apps.ts. */
data class InstalledApp(
    /** Display name ("Visual Studio Code"). */
    val name: String,
    /** macOS `.app` bundle path / Windows `.lnk` path: what an `openApp` action opens. */
    val path: String,
)

/**
 * The installed-apps list of the key editor's app picker. Implementations cache the list; file I/O
 * never runs on the caller's thread.
 */
interface InstalledAppsApi {
    /** Sorted by name (installed-apps.ts `sortApps`). [refresh] re-scans instead of using the cache. */
    suspend fun list(refresh: Boolean = false): List<InstalledApp>

    /** Allow-list: the app with exactly this path from the last scan, else null (installed-apps.ts `find`). */
    fun find(path: String): InstalledApp? = null
}

/** Stand-in where discovery is not wired: no apps. */
object NoInstalledApps : InstalledAppsApi {
    override suspend fun list(refresh: Boolean): List<InstalledApp> = emptyList()
}

/**
 * The scan cached for the session (installed-apps.ts `createAppCatalog`): [list] scans once,
 * `refresh` re-scans, a failed scan (an exception from [discover]) is retried next time, and [find]
 * only knows paths of the last successful scan.
 */
class InstalledAppsCatalog(private val discover: suspend () -> List<InstalledApp>) : InstalledAppsApi {
    private val lock = Mutex()

    @Volatile
    private var cached: List<InstalledApp>? = null

    @Volatile
    private var byPath: Map<String, InstalledApp> = emptyMap()

    override suspend fun list(refresh: Boolean): List<InstalledApp> = lock.withLock {
        cached?.takeUnless { refresh }?.let { return it }
        val apps = discover()
        cached = apps
        byPath = apps.associateBy { it.path }
        apps
    }

    override fun find(path: String): InstalledApp? = byPath[path]
}
