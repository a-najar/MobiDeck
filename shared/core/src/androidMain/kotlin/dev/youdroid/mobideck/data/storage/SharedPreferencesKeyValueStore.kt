package dev.youdroid.mobideck.data.storage

import android.content.SharedPreferences
import androidx.core.content.edit

/** [KeyValueStore] over one Android [SharedPreferences] file; edits are applied asynchronously (`apply`). */
class SharedPreferencesKeyValueStore(private val prefs: SharedPreferences) : KeyValueStore {

    override fun getString(key: String): String? = typed(key) { prefs.getString(key, null) }
    override fun getInt(key: String): Int? = typed(key) { prefs.getInt(key, 0) }
    override fun getBoolean(key: String): Boolean? = typed(key) { prefs.getBoolean(key, false) }
    override fun contains(key: String): Boolean = prefs.contains(key)

    override fun edit(block: KeyValueEditor.() -> Unit) {
        prefs.edit { EditorAdapter(this).block() }
    }

    /** Missing, or stored with another type (SharedPreferences throws then): both read as null. */
    private inline fun <T> typed(key: String, read: () -> T): T? {
        if (!prefs.contains(key)) return null
        return try {
            read()
        } catch (_: ClassCastException) {
            null
        }
    }

    private class EditorAdapter(private val editor: SharedPreferences.Editor) : KeyValueEditor {
        override fun putString(key: String, value: String) {
            editor.putString(key, value)
        }

        override fun putBoolean(key: String, value: Boolean) {
            editor.putBoolean(key, value)
        }

        override fun remove(key: String) {
            editor.remove(key)
        }
    }
}
