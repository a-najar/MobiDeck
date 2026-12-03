package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi

/**
 * In-memory installed-apps catalogue with the allow-list lookup ([find]) the real one has: only
 * apps it listed can be used. [failNext] makes the next scan throw.
 */
class FakeAppCatalog(
    var apps: List<InstalledApp> = listOf(
        InstalledApp("Safari", "/Applications/Safari.app"),
        InstalledApp("Spotify", "/Applications/Spotify.app"),
        InstalledApp("Visual Studio Code", "/Applications/Visual Studio Code.app"),
    ),
) : InstalledAppsApi {
    var scans = 0
        private set
    var refreshes = 0
        private set
    var failNext = false

    override suspend fun list(refresh: Boolean): List<InstalledApp> {
        scans++
        if (refresh) refreshes++
        if (failNext) {
            failNext = false
            error("scan failed")
        }
        return apps
    }

    override fun find(path: String): InstalledApp? = apps.firstOrNull { it.path == path }
}
