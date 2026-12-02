package dev.youdroid.mobideck.data.storage

import dev.youdroid.mobideck.data.storage.SingleItemKeyValueStore.Companion.SNAPSHOT_ACCOUNT
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/**
 * F7 against the real Security framework. A Kotlin/Native test binary spawned in the simulator has no
 * Keychain (`errSecNotAvailable`, -25291), so the migration and atomicity logic is covered with a fake
 * in `SingleItemKeyValueStoreTest`; here the real calls must fail safely — a failing Keychain call
 * used to crash in NSLog — and must work end to end wherever a Keychain exists (an app host).
 */
class KeychainKeyValueStoreTest {

    private val service = "dev.youdroid.mobideck.test.${Uuid.random()}"
    private val items = KeychainItems(service)

    @AfterTest
    fun cleanUp() = items.deleteAll()

    @Test
    fun `per-key keychain items migrate into one item - or every call fails safely without a keychain`() {
        val keychainAvailable = items.write("deviceId", "dev-1")
        val store = KeychainKeyValueStore(service)

        if (keychainAvailable) {
            items.write("token.srv", "tok")
            assertEquals("dev-1", store.getString("deviceId"))
            assertEquals("tok", store.getString("token.srv"))
            assertEquals(listOf(SNAPSHOT_ACCOUNT), items.accounts())
        } else {
            assertEquals(SecureRead.Failed, items.read("deviceId"))
            assertNull(items.accounts())
            assertNull(store.getString("deviceId"))
        }
    }

    @Test
    fun `an edit is one keychain item and clearAll empties the service - or is dropped without a keychain`() {
        val store = KeychainKeyValueStore(service)
        store.edit {
            putString("token.srv", "tok")
            putString("computers", "[]")
        }
        val reopened = KeychainKeyValueStore(service)

        if (items.read(SNAPSHOT_ACCOUNT) is SecureRead.Found) {
            assertEquals(listOf(SNAPSHOT_ACCOUNT), items.accounts())
            assertEquals("tok", reopened.getString("token.srv"))
            store.clearAll()
            assertTrue(items.accounts().orEmpty().isEmpty())
        } else {
            assertNull(reopened.getString("token.srv"))
            store.clearAll()
        }
    }
}
