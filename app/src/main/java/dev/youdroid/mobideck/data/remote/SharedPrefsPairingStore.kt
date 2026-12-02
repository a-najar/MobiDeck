package dev.youdroid.mobideck.data.remote

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PairingStore
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Pairing data in private app storage. The file is excluded from backup and device transfer
 * (see backup_rules.xml and data_extraction_rules.xml), so a token never follows the user to another phone.
 *
 * Tokens are keyed by the desktop's `serverId` (stable), with an address → serverId index so a
 * manually typed address still finds its token. IP addresses can change; serverIds don't.
 *
 * v1.6: every computer the phone was connected to is remembered (most recent first) so all of them
 * reconnect on launch. Older builds kept only one, under `last.*`; that entry is migrated on first use.
 */
class SharedPrefsPairingStore internal constructor(private val prefs: SharedPreferences) : PairingStore {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE))

    override val deviceId: String by lazy {
        prefs.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also { id ->
            prefs.edit { putString(KEY_DEVICE_ID, id) }
        }
    }

    private var migrationChecked = false

    override fun tokenFor(endpoint: DesktopEndpoint): String? =
        serverIdFor(endpoint)?.let { prefs.getString(tokenKey(it), null) }

    override fun saveToken(endpoint: DesktopEndpoint, serverId: String, token: String) {
        val computers = remembering(endpoint, serverId)
        prefs.edit {
            putString(tokenKey(serverId), token)
            putServer(endpoint, serverId, computers)
        }
    }

    override fun rememberServer(endpoint: DesktopEndpoint, serverId: String) {
        val computers = remembering(endpoint, serverId)
        prefs.edit { putServer(endpoint, serverId, computers) }
    }

    override fun forget(endpoint: DesktopEndpoint) {
        val serverId = serverIdFor(endpoint) ?: return
        val computers = readComputers().filterNot { it.serverId == serverId }
        prefs.edit {
            remove(tokenKey(serverId))
            putString(KEY_COMPUTERS, encode(computers))
        }
    }

    override fun rememberedComputers(): List<DesktopEndpoint> = readComputers().map { it.toEndpoint() }

    private fun serverIdFor(endpoint: DesktopEndpoint): String? =
        endpoint.serverId ?: prefs.getString(addressKey(endpoint), null)

    /** The list with this computer moved (or added) to the front. */
    private fun remembering(endpoint: DesktopEndpoint, serverId: String): List<RememberedComputer> {
        val entry = RememberedComputer(serverId, endpoint.host, endpoint.port, endpoint.name)
        return (listOf(entry) + readComputers().filterNot { it.serverId == serverId }).take(MAX_REMEMBERED)
    }

    private fun SharedPreferences.Editor.putServer(endpoint: DesktopEndpoint, serverId: String, computers: List<RememberedComputer>) {
        putString(addressKey(endpoint), serverId)
        putString(KEY_COMPUTERS, encode(computers))
    }

    private fun readComputers(): List<RememberedComputer> {
        if (!migrationChecked) {
            migrateLastComputer()
            migrationChecked = true
        }
        return decode(prefs.getString(KEY_COMPUTERS, null))
    }

    /** Moves the pre-v1.6 single `last.*` computer into the list, then drops the old keys. Idempotent. */
    private fun migrateLastComputer() {
        if (!prefs.contains(KEY_LAST_HOST) && !prefs.contains(KEY_LAST_SERVER_ID)) return
        val host = prefs.getString(KEY_LAST_HOST, null)
        val port = prefs.getInt(KEY_LAST_PORT, 0)
        val serverId = prefs.getString(KEY_LAST_SERVER_ID, null)
        val existing = decode(prefs.getString(KEY_COMPUTERS, null))
        val legacy = if (host != null && port > 0 && serverId != null) {
            RememberedComputer(serverId, host, port, prefs.getString(KEY_LAST_NAME, null) ?: "$host:$port")
        } else {
            null
        }
        val computers = if (legacy == null || existing.any { it.serverId == legacy.serverId }) existing else listOf(legacy) + existing
        prefs.edit {
            putString(KEY_COMPUTERS, encode(computers))
            remove(KEY_LAST_HOST)
            remove(KEY_LAST_PORT)
            remove(KEY_LAST_NAME)
            remove(KEY_LAST_SERVER_ID)
        }
    }

    private fun tokenKey(serverId: String) = "token.$serverId"
    private fun addressKey(endpoint: DesktopEndpoint) = "server.${endpoint.address}"

    companion object {
        /** Must match the exclusions in res/xml/backup_rules.xml and data_extraction_rules.xml. */
        const val FILE_NAME = "mobideck_pairing"
        private const val KEY_DEVICE_ID = "deviceId"
        private const val KEY_COMPUTERS = "computers"
        /** Enough history for "every computer I use"; only the first three reconnect. */
        private const val MAX_REMEMBERED = 10

        // Pre-v1.6 (single computer). Read once by the migration, then removed.
        private const val KEY_LAST_HOST = "last.host"
        private const val KEY_LAST_PORT = "last.port"
        private const val KEY_LAST_NAME = "last.name"
        private const val KEY_LAST_SERVER_ID = "last.serverId"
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
