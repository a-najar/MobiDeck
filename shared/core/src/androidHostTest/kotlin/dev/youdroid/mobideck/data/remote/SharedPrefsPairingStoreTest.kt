package dev.youdroid.mobideck.data.remote

import android.content.SharedPreferences
import dev.youdroid.mobideck.data.storage.SharedPreferencesKeyValueStore
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Android adapter over existing prefs files: installs from before the KMP move keep their
 * pairings (same keys, `last.port` stored as an Int). Store logic is covered in commonTest.
 */
class SharedPrefsPairingStoreTest {

    private val prefs = InMemorySharedPreferences()

    @Test
    fun `an existing install keeps its device id tokens and pre-v1_6 computer`() {
        prefs.values += mapOf(
            "deviceId" to "dev-1",
            "token.srv-old" to "tok-old",
            "server.10.0.0.5:7710" to "srv-old",
            "last.host" to "10.0.0.5",
            "last.port" to 7710,
            "last.name" to "Old Mac",
            "last.serverId" to "srv-old",
        )
        val store = SharedPrefsPairingStore(prefs)

        val remembered = store.rememberedComputers()
        assertEquals(listOf(DesktopEndpoint("10.0.0.5", 7710, "Old Mac", serverId = "srv-old")), remembered)
        assertEquals("tok-old", store.tokenFor(DesktopEndpoint("10.0.0.5", 7710, "typed")))
        assertTrue(prefs.values.keys.none { it.startsWith("last.") })
        assertEquals("dev-1", store.deviceId)
    }

    @Test
    fun `tokens and the list are written under the existing keys`() {
        val store = SharedPrefsPairingStore(prefs)
        store.saveToken(DesktopEndpoint("192.168.1.20", 7710, "Studio Mac"), "srv-mac", "tok-mac")

        assertEquals("tok-mac", prefs.values["token.srv-mac"])
        assertEquals("srv-mac", prefs.values["server.192.168.1.20:7710"])
        assertTrue((prefs.values["computers"] as String).contains("srv-mac"))
    }

    @Test
    fun `a value stored with another type reads as missing`() {
        prefs.values += mapOf("last.port" to "7710", "flag" to 3)
        val kv = SharedPreferencesKeyValueStore(prefs)
        assertNull(kv.getInt("last.port"))
        assertNull(kv.getBoolean("flag"))
        assertNull(kv.getString("absent"))
        assertTrue(kv.contains("flag"))
        assertFalse(kv.contains("absent"))
    }
}

/** A plain map behind the [SharedPreferences] interface; edits apply on apply()/commit(), type mismatches throw. */
internal class InMemorySharedPreferences : SharedPreferences {
    val values = HashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = HashMap(values)
    // Like the platform: a value stored with another type throws ClassCastException.
    override fun getString(key: String, defValue: String?): String? = typed(key, defValue)
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = typed(key, defValues)
    override fun getInt(key: String, defValue: Int): Int = typed(key, defValue)
    override fun getLong(key: String, defValue: Long): Long = typed(key, defValue)
    override fun getFloat(key: String, defValue: Float): Float = typed(key, defValue)
    override fun getBoolean(key: String, defValue: Boolean): Boolean = typed(key, defValue)

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> typed(key: String, default: T): T {
        val value = values[key] ?: return default
        return value as? T ?: throw ClassCastException("$key is ${value::class.simpleName}")
    }
    override fun contains(key: String): Boolean = values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val puts = HashMap<String, Any?>()
        private val removes = HashSet<String>()
        private var clear = false

        private fun put(key: String, value: Any?): SharedPreferences.Editor {
            puts[key] = value
            return this
        }

        override fun putString(key: String, value: String?) = put(key, value)
        override fun putStringSet(key: String, values: MutableSet<String>?) = put(key, values)
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putLong(key: String, value: Long) = put(key, value)
        override fun putFloat(key: String, value: Float) = put(key, value)
        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun remove(key: String): SharedPreferences.Editor {
            removes += key
            return this
        }
        override fun clear(): SharedPreferences.Editor {
            clear = true
            return this
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            if (clear) values.clear()
            removes.forEach(values::remove)
            values.putAll(puts)
        }
    }
}
