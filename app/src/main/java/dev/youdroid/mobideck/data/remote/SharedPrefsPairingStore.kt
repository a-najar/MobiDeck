package dev.youdroid.mobideck.data.remote

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PairingStore
import java.util.UUID

/**
 * Pairing data in private app storage. The file is excluded from backup and device transfer
 * (see backup_rules.xml and data_extraction_rules.xml), so a token never follows the user to another phone.
 *
 * Tokens are keyed by the desktop's `serverId` (stable), with an address → serverId index so a
 * manually typed address still finds its token. IP addresses can change; serverIds don't.
 */
class SharedPrefsPairingStore(context: Context) : PairingStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    override val deviceId: String by lazy {
        prefs.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also { id ->
            prefs.edit { putString(KEY_DEVICE_ID, id) }
        }
    }

    override fun tokenFor(endpoint: DesktopEndpoint): String? =
        serverIdFor(endpoint)?.let { prefs.getString(tokenKey(it), null) }

    override fun saveToken(endpoint: DesktopEndpoint, serverId: String, token: String) {
        prefs.edit {
            putString(tokenKey(serverId), token)
            putServer(endpoint, serverId)
        }
    }

    override fun rememberServer(endpoint: DesktopEndpoint, serverId: String) {
        prefs.edit { putServer(endpoint, serverId) }
    }

    override fun forget(endpoint: DesktopEndpoint) {
        val serverId = serverIdFor(endpoint) ?: return
        prefs.edit {
            remove(tokenKey(serverId))
            if (prefs.getString(KEY_LAST_SERVER_ID, null) == serverId) clearLast()
        }
    }

    override fun lastEndpoint(): DesktopEndpoint? {
        val host = prefs.getString(KEY_LAST_HOST, null) ?: return null
        val port = prefs.getInt(KEY_LAST_PORT, 0).takeIf { it > 0 } ?: return null
        return DesktopEndpoint(
            host = host,
            port = port,
            name = prefs.getString(KEY_LAST_NAME, null) ?: "$host:$port",
            serverId = prefs.getString(KEY_LAST_SERVER_ID, null),
        )
    }

    private fun serverIdFor(endpoint: DesktopEndpoint): String? =
        endpoint.serverId ?: prefs.getString(addressKey(endpoint), null)

    private fun SharedPreferences.Editor.putServer(endpoint: DesktopEndpoint, serverId: String) {
        putString(addressKey(endpoint), serverId)
        putString(KEY_LAST_HOST, endpoint.host)
        putInt(KEY_LAST_PORT, endpoint.port)
        putString(KEY_LAST_NAME, endpoint.name)
        putString(KEY_LAST_SERVER_ID, serverId)
    }

    private fun SharedPreferences.Editor.clearLast() {
        remove(KEY_LAST_HOST)
        remove(KEY_LAST_PORT)
        remove(KEY_LAST_NAME)
        remove(KEY_LAST_SERVER_ID)
    }

    private fun tokenKey(serverId: String) = "token.$serverId"
    private fun addressKey(endpoint: DesktopEndpoint) = "server.${endpoint.address}"

    companion object {
        /** Must match the exclusions in res/xml/backup_rules.xml and data_extraction_rules.xml. */
        const val FILE_NAME = "mobideck_pairing"
        private const val KEY_DEVICE_ID = "deviceId"
        private const val KEY_LAST_HOST = "last.host"
        private const val KEY_LAST_PORT = "last.port"
        private const val KEY_LAST_NAME = "last.name"
        private const val KEY_LAST_SERVER_ID = "last.serverId"
    }
}
