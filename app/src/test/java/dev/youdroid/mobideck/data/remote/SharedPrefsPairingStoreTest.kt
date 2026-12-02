package dev.youdroid.mobideck.data.remote

import android.content.SharedPreferences
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real store over an in-memory [SharedPreferences]: remembered computers and the pre-v1.6 migration. */
class SharedPrefsPairingStoreTest {

    private val prefs = InMemorySharedPreferences()
    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-mac")
    private val pc = DesktopEndpoint("192.168.1.30", 7711, "Gaming PC", serverId = "srv-pc")

    @Test
    fun `the old single last computer becomes the first remembered one and the old keys go`() {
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
        assertEquals("tok-old", store.tokenFor(remembered.single()))
        assertTrue(prefs.values.keys.none { it.startsWith("last.") })
        assertEquals("dev-1", store.deviceId)

        // Idempotent: a second store over the same file sees the same list.
        assertEquals(remembered, SharedPrefsPairingStore(prefs).rememberedComputers())
    }

    @Test
    fun `an incomplete old entry is dropped without crashing`() {
        prefs.values += mapOf("last.host" to "10.0.0.5", "last.port" to 7710) // no server id
        val store = SharedPrefsPairingStore(prefs)
        assertTrue(store.rememberedComputers().isEmpty())
        assertFalse(prefs.values.containsKey("last.host"))
    }

    @Test
    fun `every connected computer is remembered, most recent first, without duplicates`() {
        val store = SharedPrefsPairingStore(prefs)
        store.saveToken(mac, "srv-mac", "tok-mac")
        store.saveToken(pc, "srv-pc", "tok-pc")
        store.rememberServer(mac.copy(host = "192.168.1.21"), "srv-mac") // the Mac got a new address

        assertEquals(listOf("srv-mac", "srv-pc"), store.rememberedComputers().map { it.serverId })
        assertEquals("192.168.1.21", store.rememberedComputers().first().host)
        assertEquals("tok-mac", store.tokenFor(mac.copy(serverId = null, host = "192.168.1.21")))
    }

    @Test
    fun `forget drops the token and the remembered entry, nothing else`() {
        val store = SharedPrefsPairingStore(prefs)
        store.saveToken(mac, "srv-mac", "tok-mac")
        store.saveToken(pc, "srv-pc", "tok-pc")

        store.forget(mac)
        assertNull(store.tokenFor(mac))
        assertEquals(listOf("srv-pc"), store.rememberedComputers().map { it.serverId })
        assertEquals("tok-pc", store.tokenFor(pc))
    }

    @Test
    fun `a damaged list reads as nothing remembered`() {
        prefs.values["computers"] = "{not json"
        assertTrue(SharedPrefsPairingStore(prefs).rememberedComputers().isEmpty())
    }
}

/** A plain map behind the [SharedPreferences] interface; edits apply on apply()/commit(). */
internal class InMemorySharedPreferences : SharedPreferences {
    val values = HashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = HashMap(values)
    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? {
        @Suppress("UNCHECKED_CAST")
        return values[key] as? MutableSet<String> ?: defValues
    }
    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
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
