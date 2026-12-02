package dev.youdroid.mobideck.data.storage

/**
 * Runs [wipe] once per installation of the app, then remembers that in [marker].
 *
 * iOS keeps Keychain items after the app is deleted, so without this a reinstalled app would come
 * back still paired (old device id and tokens). [marker] must be storage the OS deletes with the
 * app (iOS `UserDefaults`), which matches Android, where uninstalling clears the pairing.
 */
fun wipeOnFreshInstall(marker: KeyValueStore, wipe: () -> Unit) {
    if (marker.getBoolean(INSTALLED_KEY) == true) return
    wipe()
    marker.edit { putBoolean(INSTALLED_KEY, true) }
}

private const val INSTALLED_KEY = "installed"
