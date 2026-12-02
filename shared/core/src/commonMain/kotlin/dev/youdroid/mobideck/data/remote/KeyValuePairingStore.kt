package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.data.storage.KeyValueEditor
import dev.youdroid.mobideck.data.storage.KeyValueStore
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PairingStore
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Pairing data over a platform [KeyValueStore]. The store must keep it on this device only:
 * Android excludes the prefs file from backup and device transfer (backup_rules.xml,
 * data_extraction_rules.xml); iOS keeps it in the Keychain as "this device only". A token
 * never follows the user to another phone.
 *
 * Tokens are keyed by the desktop's `serverId` (stable), with an address → serverId index so a
 * manually typed address still finds its token. IP addresses can change; serverIds don't.
 *
 * v1.6: every computer the phone was connected to is remembered (most recent first) so all of them
 * reconnect on launch. Older builds kept only one, under `last.*`; that entry is migrated on first use.
 *
 * The key names are persisted on existing Android installs: never rename them.
 */
class KeyValuePairingStore(private val store: KeyValueStore) : PairingStore {

    override val deviceId: String by lazy {
        store.getString(KEY_DEVICE_ID) ?: Uuid.random().toString().also { id ->
            store.edit { putString(KEY_DEVICE_ID, id) }
        }
    }

    private var migrationChecked = false

    override fun tokenFor(endpoint: DesktopEndpoint): String? =
        serverIdFor(endpoint)?.let { store.getString(tokenKey(it)) }

    override fun saveToken(endpoint: DesktopEndpoint, serverId: String, token: String) {
        val computers = remembering(endpoint, serverId)
        store.edit {
            putString(tokenKey(serverId), token)
            putServer(endpoint, serverId, computers)
        }
    }

    override fun rememberServer(endpoint: DesktopEndpoint, serverId: String) {
        val computers = remembering(endpoint, serverId)
        store.edit { putServer(endpoint, serverId, computers) }
    }

    override fun forget(endpoint: DesktopEndpoint) {
        val serverId = serverIdFor(endpoint) ?: return
        val computers = readComputers().filterNot { it.serverId == serverId }
        store.edit {
            remove(tokenKey(serverId))
            putString(KEY_COMPUTERS, encode(computers))
        }
    }

    override fun rememberedComputers(): List<DesktopEndpoint> = readComputers().map { it.toEndpoint() }

    private fun serverIdFor(endpoint: DesktopEndpoint): String? =
        endpoint.serverId ?: store.getString(addressKey(endpoint))

    /** The list with this computer moved (or added) to the front. */
    private fun remembering(endpoint: DesktopEndpoint, serverId: String): List<RememberedComputer> {
        val entry = RememberedComputer(serverId, endpoint.host, endpoint.port, endpoint.name)
        return (listOf(entry) + readComputers().filterNot { it.serverId == serverId }).take(MAX_REMEMBERED)
    }

    private fun KeyValueEditor.putServer(endpoint: DesktopEndpoint, serverId: String, computers: List<RememberedComputer>) {
        putString(addressKey(endpoint), serverId)
        putString(KEY_COMPUTERS, encode(computers))
    }

    private fun readComputers(): List<RememberedComputer> {
        if (!migrationChecked) {
            migrateLastComputer()
            migrationChecked = true
        }
        return decode(store.getString(KEY_COMPUTERS))
    }

    /** Moves the pre-v1.6 single `last.*` computer into the list, then drops the old keys. Idempotent. */
    private fun migrateLastComputer() {
        if (!store.contains(KEY_LAST_HOST) && !store.contains(KEY_LAST_SERVER_ID)) return
        val host = store.getString(KEY_LAST_HOST)
        val port = store.getInt(KEY_LAST_PORT) ?: 0
        val serverId = store.getString(KEY_LAST_SERVER_ID)
        val existing = decode(store.getString(KEY_COMPUTERS))
        val legacy = if (host != null && port > 0 && serverId != null) {
            RememberedComputer(serverId, host, port, store.getString(KEY_LAST_NAME) ?: "$host:$port")
        } else {
            null
        }
        val computers = if (legacy == null || existing.any { it.serverId == legacy.serverId }) existing else listOf(legacy) + existing
        store.edit {
            putString(KEY_COMPUTERS, encode(computers))
            remove(KEY_LAST_HOST)
            remove(KEY_LAST_PORT)
            remove(KEY_LAST_NAME)
            remove(KEY_LAST_SERVER_ID)
        }
    }

    private fun tokenKey(serverId: String) = "token.$serverId"
    private fun addressKey(endpoint: DesktopEndpoint) = "server.${endpoint.address}"

    private companion object {
        const val KEY_DEVICE_ID = "deviceId"
        const val KEY_COMPUTERS = "computers"
        /** Enough history for "every computer I use"; only the first three reconnect. */
        const val MAX_REMEMBERED = 10

        // Pre-v1.6 (single computer). Read once by the migration, then removed.
        const val KEY_LAST_HOST = "last.host"
        const val KEY_LAST_PORT = "last.port"
        const val KEY_LAST_NAME = "last.name"
        const val KEY_LAST_SERVER_ID = "last.serverId"
    }
}

@Serializable
internal data class RememberedComputer(val serverId: String, val host: String, val port: Int, val name: String) {
    fun toEndpoint() = DesktopEndpoint(host = host, port = port, name = name, serverId = serverId)
}

private val rememberedJson = Json { ignoreUnknownKeys = true }
private val rememberedListSerializer = ListSerializer(RememberedComputer.serializer())

private fun encode(computers: List<RememberedComputer>): String = rememberedJson.encodeToString(rememberedListSerializer, computers)

/** A damaged value reads as "nothing remembered" rather than crashing the launch. */
private fun decode(text: String?): List<RememberedComputer> {
    if (text.isNullOrEmpty()) return emptyList()
    return try {
        rememberedJson.decodeFromString(rememberedListSerializer, text)
    } catch (_: SerializationException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
}
