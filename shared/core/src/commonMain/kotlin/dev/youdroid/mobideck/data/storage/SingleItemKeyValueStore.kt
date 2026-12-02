package dev.youdroid.mobideck.data.storage

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * A [KeyValueStore] kept as **one** [SecureItems] item: every key and value, serialized as a JSON
 * object under [SNAPSHOT_ACCOUNT]. An [edit] is one item write, so it is atomic: a crash in the
 * middle of `saveToken` leaves either the old pairing state or the new one, never a token without
 * its computers-list entry.
 *
 * Migration: builds that stored one item per key are read transparently. On first use, when there is
 * no snapshot item yet, every existing item becomes a key of the snapshot (same names, same values);
 * the old items are deleted only after the snapshot is written. Leftovers from a crash in between are
 * deleted on the next launch (they are already in the snapshot).
 *
 * Values are text, as before: booleans are `"true"`/`"false"`, ints their decimal form.
 *
 * When the storage can't be read (the Keychain is locked, for example), reads return null and edits are
 * dropped rather than written over data that is still there.
 */
class SingleItemKeyValueStore(
    private val items: SecureItems,
    private val log: (String) -> Unit = {},
) : KeyValueStore {

    private val lock = SynchronizedObject()
    private var cache: Map<String, String>? = null

    override fun getString(key: String): String? = snapshot()?.get(key)
    override fun getInt(key: String): Int? = getString(key)?.toIntOrNull()
    override fun getBoolean(key: String): Boolean? = getString(key)?.toBooleanStrictOrNull()
    override fun contains(key: String): Boolean = getString(key) != null

    override fun edit(block: KeyValueEditor.() -> Unit) = synchronized(lock) {
        val current = loadedLocked()
        if (current == null) {
            log("secure storage unreadable: edit dropped")
            return@synchronized
        }
        val next = current.toMutableMap()
        object : KeyValueEditor {
            override fun putString(key: String, value: String) { next[key] = value }
            override fun putBoolean(key: String, value: Boolean) { next[key] = value.toString() }
            override fun remove(key: String) { next.remove(key) }
        }.block()
        if (next == current) return@synchronized
        if (items.write(SNAPSHOT_ACCOUNT, encode(next))) cache = next.toMap() else log("secure storage write failed: edit dropped")
    }

    /** Deletes every item (the snapshot and any per-key leftovers). */
    fun clear() = synchronized(lock) {
        items.deleteAll()
        cache = emptyMap()
    }

    private fun snapshot(): Map<String, String>? = synchronized(lock) { loadedLocked() }

    /** The cached state, loading (and migrating) it on first use. Null while the storage is unreadable. */
    private fun loadedLocked(): Map<String, String>? {
        cache?.let { return it }
        val loaded = when (val stored = items.read(SNAPSHOT_ACCOUNT)) {
            is SecureRead.Found -> decode(stored.value).also { deleteLegacyItems() }
            // Same as damaged JSON: start empty and let the next edit replace the item.
            SecureRead.Corrupt -> emptyMap<String, String>().also {
                log("secure storage snapshot is not text: reading it as empty")
                deleteLegacyItems()
            }
            SecureRead.Missing -> migrateLegacyItems()
            SecureRead.Failed -> null
        }
        cache = loaded
        return loaded
    }

    /** Folds the per-key items of older builds into one snapshot item, then deletes them. */
    private fun migrateLegacyItems(): Map<String, String>? {
        val accounts = items.accounts()?.filter { it != SNAPSHOT_ACCOUNT } ?: return null
        if (accounts.isEmpty()) return emptyMap()
        val values = mutableMapOf<String, String>()
        for (account in accounts) {
            when (val item = items.read(account)) {
                is SecureRead.Found -> values[account] = item.value
                SecureRead.Missing, SecureRead.Corrupt -> Unit // a damaged legacy key is dropped, not migrated
                SecureRead.Failed -> return null
            }
        }
        if (items.write(SNAPSHOT_ACCOUNT, encode(values))) {
            accounts.forEach(items::delete)
        } else {
            log("secure storage migration write failed: keeping per-key items")
        }
        return values
    }

    /** Per-key items left by a crash between writing the snapshot and deleting them. */
    private fun deleteLegacyItems() {
        items.accounts()?.filter { it != SNAPSHOT_ACCOUNT }?.forEach(items::delete)
    }

    companion object {
        /** The item holding the whole store. Never rename: it is persisted. */
        const val SNAPSHOT_ACCOUNT = "mobideck.snapshot.v1"
    }
}

private val snapshotJson = Json
private val snapshotSerializer = MapSerializer(String.serializer(), String.serializer())

private fun encode(values: Map<String, String>): String = snapshotJson.encodeToString(snapshotSerializer, values)

/** A damaged snapshot reads as empty rather than crashing the launch; the next edit replaces it. */
private fun decode(text: String): Map<String, String> = try {
    snapshotJson.decodeFromString(snapshotSerializer, text)
} catch (_: SerializationException) {
    emptyMap()
} catch (_: IllegalArgumentException) {
    emptyMap()
}
