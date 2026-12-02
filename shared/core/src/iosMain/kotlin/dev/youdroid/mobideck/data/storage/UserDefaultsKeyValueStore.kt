package dev.youdroid.mobideck.data.storage

import platform.Foundation.NSNumber
import platform.Foundation.NSUserDefaults

/**
 * [KeyValueStore] over an `NSUserDefaults` suite (its own plist, like an Android prefs file).
 * For non-secret values only: user defaults are included in device backups.
 */
class UserDefaultsKeyValueStore(suiteName: String) : KeyValueStore {

    private val defaults: NSUserDefaults = NSUserDefaults(suiteName = suiteName)

    override fun getString(key: String): String? = defaults.objectForKey(key) as? String
    override fun getInt(key: String): Int? = (defaults.objectForKey(key) as? NSNumber)?.intValue
    override fun getBoolean(key: String): Boolean? = (defaults.objectForKey(key) as? NSNumber)?.boolValue
    override fun contains(key: String): Boolean = defaults.objectForKey(key) != null

    override fun edit(block: KeyValueEditor.() -> Unit) {
        object : KeyValueEditor {
            override fun putString(key: String, value: String) = defaults.setObject(value, forKey = key)
            override fun putBoolean(key: String, value: Boolean) = defaults.setBool(value, forKey = key)
            override fun remove(key: String) = defaults.removeObjectForKey(key)
        }.block()
    }
}
