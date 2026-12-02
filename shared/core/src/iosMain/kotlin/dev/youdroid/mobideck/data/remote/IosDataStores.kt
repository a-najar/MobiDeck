@file:OptIn(ExperimentalForeignApi::class)

package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.data.storage.KeychainKeyValueStore
import dev.youdroid.mobideck.data.storage.UserDefaultsKeyValueStore
import dev.youdroid.mobideck.data.storage.wipeOnFreshInstall
import dev.youdroid.mobideck.domain.remote.DeckPreferences
import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.KeyImageCache
import dev.youdroid.mobideck.domain.remote.PairingStore
import kotlinx.cinterop.ExperimentalForeignApi
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

/**
 * The iOS implementations of the data ports, for the iOS DI container. Android's counterparts are
 * `SharedPrefsPairingStore`, `SharedPrefsDeckPreferences`, `DiskKeyImageCache(File)` and
 * `NsdDesktopDiscovery`.
 */
object IosDataStores {
    private const val PAIRING_SERVICE = "dev.youdroid.mobideck.pairing"
    private const val DECK_PREFERENCES_SUITE = "dev.youdroid.mobideck.deck_preferences"
    private const val INSTALL_MARKER_SUITE = "dev.youdroid.mobideck.install"
    private const val KEY_IMAGES_DIR = "key-images"

    /**
     * Device id, tokens and remembered computers, in the Keychain (this device only, never backed up).
     * Keychain items outlive an uninstall, so a fresh install starts unpaired, as on Android.
     */
    fun pairingStore(): PairingStore {
        val keychain = KeychainKeyValueStore(PAIRING_SERVICE)
        wipeOnFreshInstall(UserDefaultsKeyValueStore(INSTALL_MARKER_SUITE)) { keychain.clearAll() }
        return KeyValuePairingStore(keychain)
    }

    fun deckPreferences(): DeckPreferences = KeyValueDeckPreferences(UserDefaultsKeyValueStore(DECK_PREFERENCES_SUITE))

    /** Under `Library/Caches`, which iOS may purge when space is tight. */
    fun keyImageCache(): KeyImageCache = DiskKeyImageCache(cachesDirectory().toPath() / KEY_IMAGES_DIR, FileSystem.SYSTEM)

    fun desktopDiscovery(): DesktopDiscovery = BonjourDesktopDiscovery()

    private fun cachesDirectory(): String =
        NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).first() as String
}
