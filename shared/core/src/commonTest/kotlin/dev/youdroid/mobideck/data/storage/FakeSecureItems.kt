package dev.youdroid.mobideck.data.storage

/**
 * A Keychain-shaped [SecureItems] over a map: one value per account, each call one operation.
 * [locked] makes every read and listing fail (the Keychain before first unlock); [failWrites] makes
 * writes fail and keep the old value, like a failed `SecItemUpdate`.
 */
class FakeSecureItems(initial: Map<String, String> = emptyMap()) : SecureItems {
    val items = LinkedHashMap(initial)
    var locked = false
    var failWrites = false
    val writes = mutableListOf<String>()
    /** Accounts whose item exists but is not text (bytes that aren't UTF-8). */
    val corrupt = mutableSetOf<String>()

    override fun read(account: String): SecureRead = when {
        locked -> SecureRead.Failed
        account in corrupt && account in items -> SecureRead.Corrupt
        else -> items[account]?.let(SecureRead::Found) ?: SecureRead.Missing
    }

    override fun accounts(): List<String>? = if (locked) null else items.keys.toList()

    override fun write(account: String, value: String): Boolean {
        if (locked || failWrites) return false
        writes += account
        items[account] = value
        corrupt -= account
        return true
    }

    override fun delete(account: String) {
        items.remove(account)
    }

    override fun deleteAll() = items.clear()
}
