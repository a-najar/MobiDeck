package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.apps.AppDiscovery
import dev.youdroid.mobideck.desktop.server.apps.DiscoveryFs
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The app picker's list on Windows (installed-apps.ts `discoverWindowsApps`): `.lnk` shortcuts under
 * `%ProgramData%` and `%APPDATA%` `\Microsoft\Windows\Start Menu\Programs` (6 levels deep), without
 * uninstallers / readmes / websites, the all-users copy first when both menus have one. A picked
 * shortcut becomes `openApp` with the `.lnk` path (Start-Process opens it). Scanned on the IO
 * dispatcher on first use; nothing runs when it is built.
 */
fun windowsInstalledAppsCatalog(env: (String) -> String?, fs: DiscoveryFs): InstalledAppsCatalog = InstalledAppsCatalog {
    withContext(Dispatchers.IO) { AppDiscovery.discoverWindowsApps(fs, env("ProgramData"), env("APPDATA")) }
}
