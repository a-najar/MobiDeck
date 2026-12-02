@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.youdroid.mobideck.data.storage

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSLog
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * [KeyValueStore] in the iOS Keychain: one generic-password item per key under [service], stored
 * as UTF-8 text. Items are `AfterFirstUnlockThisDeviceOnly`: readable by a reconnect after a
 * reboot-and-unlock, and never synced to iCloud or restored onto another phone — the iOS
 * equivalent of Android's backup exclusion for pairing secrets.
 *
 * Edits are applied key by key (the Keychain has no transactions).
 */
class KeychainKeyValueStore(private val service: String) : KeyValueStore {

    override fun getString(key: String): String? = read(key)
    override fun getInt(key: String): Int? = read(key)?.toIntOrNull()
    override fun getBoolean(key: String): Boolean? = read(key)?.toBooleanStrictOrNull()
    override fun contains(key: String): Boolean = read(key) != null

    override fun edit(block: KeyValueEditor.() -> Unit) {
        object : KeyValueEditor {
            override fun putString(key: String, value: String) = write(key, value)
            override fun putBoolean(key: String, value: Boolean) = write(key, value.toString())
            override fun remove(key: String) = delete(key)
        }.block()
    }

    /** Deletes every item under [service] (all keys of this store). */
    fun clearAll() {
        val bridgedService = CFBridgingRetain(service)
        val query: CFMutableDictionaryRef? = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        try {
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, bridgedService)
            SecItemDelete(query)
        } finally {
            CFRelease(query)
            CFRelease(bridgedService)
        }
    }

    private fun read(key: String): String? = withQuery(key, kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne) { query ->
        memScoped {
            val result = alloc<CFTypeRefVar>()
            if (SecItemCopyMatching(query, result.ptr) != errSecSuccess) return@memScoped null
            val data = CFBridgingRelease(result.value) as? NSData ?: return@memScoped null
            NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString()
        }
    }

    /**
     * Updates the item in place, or adds it when there is none. Never deletes first: a failed write
     * must leave the previous value (a pairing token, the computers list) where it was.
     */
    private fun write(key: String, value: String) {
        @Suppress("CAST_NEVER_SUCCEEDS") // NSString bridging: Kotlin String is an NSString at runtime.
        val data = (value as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: return
        val bridgedData = CFBridgingRetain(data)
        try {
            val updated = withQuery(key) { query ->
                withAttributes(kSecValueData to bridgedData, kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly) { attributes ->
                    SecItemUpdate(query, attributes)
                }
            }
            val status = if (updated != errSecItemNotFound) {
                updated
            } else {
                withQuery(key, kSecValueData to bridgedData, kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly) { query ->
                    SecItemAdd(query, null)
                }
            }
            if (status != errSecSuccess) NSLog("MobiDeck: Keychain write of %@ failed (OSStatus %d)", key, status)
        } finally {
            CFRelease(bridgedData)
        }
    }

    /** Runs [action] with a dictionary of [attributes], then frees it. */
    private fun <T> withAttributes(vararg attributes: Pair<CFTypeRef?, CFTypeRef?>, action: (CFDictionaryRef?) -> T): T {
        val dictionary: CFMutableDictionaryRef? = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        try {
            attributes.forEach { (k, v) -> CFDictionaryAddValue(dictionary, k, v) }
            return action(dictionary)
        } finally {
            CFRelease(dictionary)
        }
    }

    private fun delete(key: String) {
        withQuery(key) { query -> SecItemDelete(query) }
    }

    /** Runs [action] with a generic-password query for [key] plus [extra] attributes, then frees it. */
    private fun <T> withQuery(key: String, vararg extra: Pair<CFTypeRef?, CFTypeRef?>, action: (CFDictionaryRef?) -> T): T {
        val bridgedService = CFBridgingRetain(service)
        val bridgedKey = CFBridgingRetain(key)
        val query: CFMutableDictionaryRef? = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        try {
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, bridgedService)
            CFDictionaryAddValue(query, kSecAttrAccount, bridgedKey)
            extra.forEach { (k, v) -> CFDictionaryAddValue(query, k, v) }
            return action(query)
        } finally {
            CFRelease(query)
            CFRelease(bridgedKey)
            CFRelease(bridgedService)
        }
    }
}
