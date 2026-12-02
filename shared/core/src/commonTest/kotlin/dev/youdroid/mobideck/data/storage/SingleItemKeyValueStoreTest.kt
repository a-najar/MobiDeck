package dev.youdroid.mobideck.data.storage

import dev.youdroid.mobideck.data.remote.KeyValuePairingStore
import dev.youdroid.mobideck.data.storage.SingleItemKeyValueStore.Companion.SNAPSHOT_ACCOUNT
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F7: the iOS Keychain store keeps everything in one item, so an edit is one atomic write. */
class SingleItemKeyValueStoreTest {

    private val items = FakeSecureItems()
    private val store = SingleItemKeyValueStore(items)

    @Test
    fun `an edit with several changes is a single item write`() {
        store.edit {
            putString("token.srv", "tok")
            putString("computers", "[]")
            putBoolean("flag", true)
        }

        assertEquals(listOf(SNAPSHOT_ACCOUNT), items.writes)
        assertEquals(setOf(SNAPSHOT_ACCOUNT), items.items.keys)
        assertEquals("tok", store.getString("token.srv"))
        assertEquals(true, store.getBoolean("flag"))
        assertTrue(store.contains("computers"))
    }

    @Test
    fun `values survive a new store over the same items`() {
        store.edit {
            putString("port", "7710")
            putBoolean("installed", false)
        }
        store.edit { remove("installed") }

        val reopened = SingleItemKeyValueStore(items)
        assertEquals(7710, reopened.getInt("port"))
        assertNull(reopened.getBoolean("installed"))
        assertFalse(reopened.contains("installed"))
    }

    @Test
    fun `per-key items of older builds are read under the same keys and folded into one item`() {
        items.items += mapOf("deviceId" to "dev-1", "token.srv" to "tok", "last.port" to "7710", "installed" to "true")

        assertEquals("dev-1", store.getString("deviceId"))
        assertEquals("tok", store.getString("token.srv"))
        assertEquals(7710, store.getInt("last.port"))
        assertEquals(true, store.getBoolean("installed"))
        assertEquals(setOf(SNAPSHOT_ACCOUNT), items.items.keys)
        assertEquals("dev-1", SingleItemKeyValueStore(items).getString("deviceId"))
    }

    @Test
    fun `per-key items stay when the migration write fails`() {
        items.items += mapOf("deviceId" to "dev-1")
        items.failWrites = true

        assertEquals("dev-1", store.getString("deviceId"))
        assertEquals(mapOf("deviceId" to "dev-1"), items.items)
    }

    @Test
    fun `leftovers from a crash during the migration are dropped and the snapshot wins`() {
        store.edit { putString("deviceId", "dev-new") }
        items.items["deviceId"] = "dev-old" // the per-key item the crash didn't get to delete

        val reopened = SingleItemKeyValueStore(items)

        assertEquals("dev-new", reopened.getString("deviceId"))
        assertEquals(setOf(SNAPSHOT_ACCOUNT), items.items.keys)
    }

    @Test
    fun `a failed write changes nothing - not even part of the edit`() {
        store.edit {
            putString("token.a", "tok-a")
            putString("computers", "[a]")
        }
        items.failWrites = true

        store.edit {
            putString("token.b", "tok-b")
            putString("computers", "[b,a]")
        }

        assertNull(store.getString("token.b"))
        assertEquals("[a]", store.getString("computers"))
        val reopened = SingleItemKeyValueStore(items)
        assertNull(reopened.getString("token.b"))
        assertEquals("[a]", reopened.getString("computers"))
    }

    @Test
    fun `an unreadable keychain is never overwritten`() {
        store.edit { putString("deviceId", "dev-1") }
        items.locked = true
        val whileLocked = SingleItemKeyValueStore(items)

        assertNull(whileLocked.getString("deviceId"))
        whileLocked.edit { putString("deviceId", "dev-2") }

        items.locked = false
        assertEquals("dev-1", whileLocked.getString("deviceId"))
    }

    @Test
    fun `a damaged snapshot reads as empty`() {
        items.items[SNAPSHOT_ACCOUNT] = "{not json"

        assertNull(store.getString("deviceId"))
        store.edit { putString("deviceId", "dev-1") }
        assertEquals("dev-1", SingleItemKeyValueStore(items).getString("deviceId"))
    }

    @Test
    fun `a snapshot item that is not text reads as empty and the next edit repairs it`() {
        items.items[SNAPSHOT_ACCOUNT] = "\uFFFD"
        items.corrupt += SNAPSHOT_ACCOUNT

        assertNull(store.getString("deviceId"))
        store.edit { putString("deviceId", "dev-1") }

        assertEquals(listOf(SNAPSHOT_ACCOUNT), items.writes)
        assertEquals("dev-1", SingleItemKeyValueStore(items).getString("deviceId"))
    }

    @Test
    fun `a legacy item that is not text is dropped and the rest migrates`() {
        items.items["deviceId"] = "dev-1"
        items.items["token.srv"] = "\uFFFD"
        items.corrupt += "token.srv"

        assertEquals("dev-1", store.getString("deviceId"))
        assertNull(store.getString("token.srv"))
        assertEquals(setOf(SNAPSHOT_ACCOUNT), items.items.keys)
    }

    @Test
    fun `clear removes the snapshot and every leftover`() {
        store.edit { putString("deviceId", "dev-1") }
        items.items["token.old"] = "tok"

        store.clear()

        assertTrue(items.items.isEmpty())
        assertNull(store.getString("deviceId"))
    }

    @Test
    fun `saveToken is one write and a failed one leaves token and computers list as they were`() {
        val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-mac")
        val pc = DesktopEndpoint("192.168.1.30", 7711, "Gaming PC", serverId = "srv-pc")
        val pairing = KeyValuePairingStore(store)
        pairing.saveToken(mac, "srv-mac", "tok-mac")
        items.writes.clear()

        items.failWrites = true
        pairing.saveToken(pc, "srv-pc", "tok-pc")

        val reopened = KeyValuePairingStore(SingleItemKeyValueStore(items))
        assertNull(reopened.tokenFor(pc))
        assertEquals(listOf(mac), reopened.rememberedComputers())
        assertEquals("tok-mac", reopened.tokenFor(mac))

        items.failWrites = false
        pairing.saveToken(pc, "srv-pc", "tok-pc")
        assertEquals(listOf(SNAPSHOT_ACCOUNT), items.writes)
        assertEquals("tok-pc", KeyValuePairingStore(SingleItemKeyValueStore(items)).tokenFor(pc))
    }
}
