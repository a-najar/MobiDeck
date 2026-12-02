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
import platform.CoreFoundation.CFRetain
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
import platform.Security.kSecMatchLimitAll
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnAttributes
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * [KeyValueStore] in the iOS Keychain. The whole store is **one** generic-password item under the
 * service (see [SingleItemKeyValueStore]), so an edit — a token and the computers-list entry that goes
 * with it — is a single Keychain write: atomic. Items written one per key by older builds are migrated
 * into it on first read, under the same logical keys.
 *
 * Items are `AfterFirstUnlockThisDeviceOnly`: readable by a reconnect after a reboot-and-unlock, and
 * never synced to iCloud or restored onto another phone — the iOS equivalent of Android's backup
 * exclusion for pairing secrets.
 */
class KeychainKeyValueStore internal constructor(private val store: SingleItemKeyValueStore) : KeyValueStore by store {

    constructor(service: String) : this(
        SingleItemKeyValueStore(KeychainItems(service), log = ::logKeychain),
    )

    /** Deletes every item under the service (all keys of this store). */
    fun clearAll() = store.clear()
}

/** Generic-password items under [service], one per account, stored as UTF-8 text. */
internal class KeychainItems(private val service: String) : SecureItems {

    override fun read(account: String): SecureRead =
        withQuery(account, kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne) { query ->
            memScoped {
                val result = alloc<CFTypeRefVar>()
                when (val status = SecItemCopyMatching(query, result.ptr)) {
                    errSecSuccess -> {
                        val data = CFBridgingRelease(result.value) as? NSData
                        val text = data?.let { NSString.create(data = it, encoding = NSUTF8StringEncoding)?.toString() }
                        // Present but not UTF-8: damaged, not "can't read now" (that would block the store forever).
                        if (text != null) SecureRead.Found(text) else SecureRead.Corrupt
                    }
                    errSecItemNotFound -> SecureRead.Missing
                    else -> {
                        logKeychain("read of $account failed (OSStatus $status)")
                        SecureRead.Failed
                    }
                }
            }
        }

    override fun accounts(): List<String>? =
        withServiceQuery(kSecReturnAttributes to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitAll) { query ->
            memScoped {
                val result = alloc<CFTypeRefVar>()
                when (val status = SecItemCopyMatching(query, result.ptr)) {
                    errSecSuccess -> {
                        val rows = CFBridgingRelease(result.value) as? List<*>
                        val accountKey = CFBridgingRelease(CFRetain(kSecAttrAccount))
                        rows?.mapNotNull { row -> (row as? Map<*, *>)?.get(accountKey) as? String }
                    }
                    errSecItemNotFound -> emptyList()
                    else -> {
                        logKeychain("listing failed (OSStatus $status)")
                        null
                    }
                }
            }
        }

    /**
     * Updates the item in place, or adds it when there is none. Never deletes first: a failed write
     * must leave the previous value where it was.
     */
    override fun write(account: String, value: String): Boolean {
        @Suppress("CAST_NEVER_SUCCEEDS") // NSString bridging: Kotlin String is an NSString at runtime.
        val data = (value as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: return false
        val bridgedData = CFBridgingRetain(data)
        try {
            val updated = withQuery(account) { query ->
                withAttributes(kSecValueData to bridgedData, kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly) { attributes ->
                    SecItemUpdate(query, attributes)
                }
            }
            val status = if (updated != errSecItemNotFound) {
                updated
            } else {
                withQuery(account, kSecValueData to bridgedData, kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly) { query ->
                    SecItemAdd(query, null)
                }
            }
            if (status != errSecSuccess) logKeychain("write of $account failed (OSStatus $status)")
            return status == errSecSuccess
        } finally {
            CFRelease(bridgedData)
        }
    }

    override fun delete(account: String) {
        withQuery(account) { query -> SecItemDelete(query) }
    }

    override fun deleteAll() {
        withServiceQuery { query -> SecItemDelete(query) }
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

    /** Runs [action] with a generic-password query for [account] plus [extra] attributes, then frees it. */
    private fun <T> withQuery(account: String, vararg extra: Pair<CFTypeRef?, CFTypeRef?>, action: (CFDictionaryRef?) -> T): T {
        val bridgedAccount = CFBridgingRetain(account)
        try {
            return withServiceQuery(kSecAttrAccount to bridgedAccount, *extra, action = action)
        } finally {
            CFRelease(bridgedAccount)
        }
    }

    /** Runs [action] with a generic-password query for every item under [service] plus [extra] attributes. */
    private fun <T> withServiceQuery(vararg extra: Pair<CFTypeRef?, CFTypeRef?>, action: (CFDictionaryRef?) -> T): T {
        val bridgedService = CFBridgingRetain(service)
        try {
            return withAttributes(kSecClass to kSecClassGenericPassword, kSecAttrService to bridgedService, *extra, action = action)
        } finally {
            CFRelease(bridgedService)
        }
    }
}

/**
 * Logs [message] as NSLog's format string itself (`%` escaped). Never pass a Kotlin `String` as a
 * variadic `%@` argument: Kotlin/Native doesn't bridge it there and NSLog crashes with SIGSEGV.
 */
private fun logKeychain(message: String) = NSLog("MobiDeck: Keychain ${message.replace("%", "%%")}")
