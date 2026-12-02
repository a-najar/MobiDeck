package dev.youdroid.mobideck.data.storage

/**
 * A small persistent string-keyed store: the seam between the data layer and the platform's
 * preferences (Android `SharedPreferences`, iOS `NSUserDefaults` / Keychain).
 *
 * Reads return null for a missing key *or* a value of another type, so a damaged or migrated
 * entry falls back to a default instead of crashing the launch.
 */
interface KeyValueStore {
    fun getString(key: String): String?
    fun getInt(key: String): Int?
    fun getBoolean(key: String): Boolean?
    fun contains(key: String): Boolean

    /** Applies every change in [block] together (atomically where the platform allows it). */
    fun edit(block: KeyValueEditor.() -> Unit)
}

/** The changes of one [KeyValueStore.edit]. */
interface KeyValueEditor {
    fun putString(key: String, value: String)
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
}
