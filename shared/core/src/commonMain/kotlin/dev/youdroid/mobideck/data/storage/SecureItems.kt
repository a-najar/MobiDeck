package dev.youdroid.mobideck.data.storage

/**
 * The platform's secret-item storage, one string value per account name: the iOS Keychain's
 * generic-password items under one service. [SingleItemKeyValueStore] builds an atomic
 * [KeyValueStore] on top of it.
 *
 * Each call is a single platform operation; there are no transactions across items.
 */
interface SecureItems {
    /**
     * The value stored under [account]; [SecureRead.Failed] when the storage can't be read (locked, I/O);
     * [SecureRead.Corrupt] when the item is there but its bytes are not text.
     */
    fun read(account: String): SecureRead

    /** Every account name, or null when the storage can't be listed. */
    fun accounts(): List<String>?

    /** Adds or replaces [account] in one call. False when it failed; the previous value is then kept. */
    fun write(account: String, value: String): Boolean

    fun delete(account: String)

    /** Deletes every item. */
    fun deleteAll()
}

/** The outcome of [SecureItems.read]. "Missing" and "can't read" must not be confused: the second must never be overwritten. */
sealed interface SecureRead {
    data class Found(val value: String) : SecureRead
    data object Missing : SecureRead
    data object Failed : SecureRead

    /**
     * The item exists but can't be decoded (not UTF-8). Unlike [Failed] this will never get better by
     * waiting, so it is treated as damaged data and replaced by the next write.
     */
    data object Corrupt : SecureRead
}
