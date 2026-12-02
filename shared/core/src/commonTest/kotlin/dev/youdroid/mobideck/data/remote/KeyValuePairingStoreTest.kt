package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.data.storage.InMemoryKeyValueStore
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real store over an in-memory key-value store: remembered computers and the pre-v1.6 migration. */
class KeyValuePairingStoreTest {

    private val store = InMemoryKeyValueStore()
    private val mac = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac", serverId = "srv-mac")
    private val pc = DesktopEndpoint("192.168.1.30", 7711, "Gaming PC", serverId = "srv-pc")

    @Test
    fun `the old single last computer becomes the first remembered one and the old keys go`() {
        store.values += mapOf(
            "deviceId" to "dev-1",
            "token.srv-old" to "tok-old",
            "server.10.0.0.5:7710" to "srv-old",
            "last.host" to "10.0.0.5",
            "last.port" to 7710,
            "last.name" to "Old Mac",
            "last.serverId" to "srv-old",
        )
        val pairing = KeyValuePairingStore(store)

        val remembered = pairing.rememberedComputers()
        assertEquals(listOf(DesktopEndpoint("10.0.0.5", 7710, "Old Mac", serverId = "srv-old")), remembered)
        assertEquals("tok-old", pairing.tokenFor(remembered.single()))
        assertTrue(store.values.keys.none { it.startsWith("last.") })
        assertEquals("dev-1", pairing.deviceId)

        // Idempotent: a second store over the same data sees the same list.
        assertEquals(remembered, KeyValuePairingStore(store).rememberedComputers())
    }

    @Test
    fun `an old entry without a name is named after its address`() {
        store.values += mapOf("last.host" to "10.0.0.5", "last.port" to 7710, "last.serverId" to "srv-old")
        assertEquals("10.0.0.5:7710", KeyValuePairingStore(store).rememberedComputers().single().name)
    }

    @Test
    fun `an old entry already in the list is not added twice`() {
        KeyValuePairingStore(store).rememberServer(mac, "srv-mac")
        store.values += mapOf("last.host" to "10.0.0.9", "last.port" to 7710, "last.serverId" to "srv-mac")

        val remembered = KeyValuePairingStore(store).rememberedComputers()
        assertEquals(listOf(mac), remembered)
    }

    @Test
    fun `an incomplete old entry is dropped without crashing`() {
        store.values += mapOf("last.host" to "10.0.0.5", "last.port" to 7710) // no server id
        val pairing = KeyValuePairingStore(store)
        assertTrue(pairing.rememberedComputers().isEmpty())
        assertFalse(store.values.containsKey("last.host"))
    }

    @Test
    fun `every connected computer is remembered most recent first without duplicates`() {
        val pairing = KeyValuePairingStore(store)
        pairing.saveToken(mac, "srv-mac", "tok-mac")
        pairing.saveToken(pc, "srv-pc", "tok-pc")
        pairing.rememberServer(mac.copy(host = "192.168.1.21"), "srv-mac") // the Mac got a new address

        assertEquals(listOf("srv-mac", "srv-pc"), pairing.rememberedComputers().map { it.serverId })
        assertEquals("192.168.1.21", pairing.rememberedComputers().first().host)
        assertEquals("tok-mac", pairing.tokenFor(mac.copy(serverId = null, host = "192.168.1.21")))
    }

    @Test
    fun `at most ten computers are remembered`() {
        val pairing = KeyValuePairingStore(store)
        repeat(12) { pairing.rememberServer(DesktopEndpoint("10.0.0.$it", 7710, "PC $it"), "srv-$it") }

        val remembered = pairing.rememberedComputers().map { it.serverId }
        assertEquals((11 downTo 2).map { "srv-$it" }, remembered)
    }

    @Test
    fun `forget drops the token and the remembered entry and nothing else`() {
        val pairing = KeyValuePairingStore(store)
        pairing.saveToken(mac, "srv-mac", "tok-mac")
        pairing.saveToken(pc, "srv-pc", "tok-pc")

        pairing.forget(mac)
        assertNull(pairing.tokenFor(mac))
        assertEquals(listOf("srv-pc"), pairing.rememberedComputers().map { it.serverId })
        assertEquals("tok-pc", pairing.tokenFor(pc))
    }

    @Test
    fun `forgetting an unknown computer changes nothing`() {
        val pairing = KeyValuePairingStore(store)
        pairing.saveToken(pc, "srv-pc", "tok-pc")
        val before = store.values.toMap()

        pairing.forget(DesktopEndpoint("10.9.9.9", 7710, "Unknown"))
        assertEquals(before, store.values.toMap())
    }

    @Test
    fun `a damaged list reads as nothing remembered`() {
        store.values["computers"] = "{not json"
        assertTrue(KeyValuePairingStore(store).rememberedComputers().isEmpty())
    }

    @Test
    fun `the device id is generated once as a uuid and then kept`() {
        val id = KeyValuePairingStore(store).deviceId
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$").matches(id), id)
        assertEquals(id, KeyValuePairingStore(store).deviceId)
        assertNotEquals(id, KeyValuePairingStore(InMemoryKeyValueStore()).deviceId)
    }
}
