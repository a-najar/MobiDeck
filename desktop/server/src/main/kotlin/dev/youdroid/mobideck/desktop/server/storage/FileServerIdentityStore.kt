package dev.youdroid.mobideck.desktop.server.storage

import java.net.InetAddress
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * `<home>/server.json`. Reference: desktop-companion/src/server-identity.ts.
 *
 * The file holds `serverId` and an optional `serverName` override; a missing or id-less file is
 * (re)written with a fresh UUID, keeping any other keys it had.
 */
class FileServerIdentityStore(
    private val home: Path,
    /** The computer's user-facing name, or null (default: macOS `ComputerName`, else the host name). */
    private val computerName: () -> String? = ::systemComputerName,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : ServerIdentityStore {
    private val path: Path = home.resolve(FILE_NAME)

    /** D6: `scutil` runs once per store (the first start), not on every start. */
    private val cachedComputerName by lazy(computerName)

    override fun load(): ServerIdentity = synchronized(this) {
        val data = readJsonFile(path) as? JsonObject
        val serverId = data?.string("serverId")
        if (serverId != null) {
            val override = data.string("serverName")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SERVER_NAME)
            return ServerIdentity(serverId, override ?: defaultServerName(cachedComputerName))
        }
        val identity = ServerIdentity(newId(), defaultServerName(cachedComputerName))
        ensureDataDir(home)
        val rewritten = JsonObject(mapOf("serverId" to JsonPrimitive(identity.serverId)))
        writePrivateFile(path, encodeStorageJson(preservingUnknownKeys(data ?: JsonObject(emptyMap()), rewritten, setOf("serverId"))))
        identity
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        const val FILE_NAME = "server.json"

        /** A DNS-SD instance label is at most 63 bytes. */
        const val MAX_SERVER_NAME = 63
        const val FALLBACK_NAME = "MobiDeck computer"

        /** Pure: [computerName] trimmed and capped, or the fallback when blank. */
        fun defaultServerName(computerName: String?): String =
            (computerName?.trim()?.takeIf { it.isNotEmpty() } ?: FALLBACK_NAME).take(MAX_SERVER_NAME)
    }
}

/**
 * On macOS the host name is often generated; the user-facing name ("Ahmad's MacBook") is
 * `scutil --get ComputerName`. Elsewhere: the host name without `.local`.
 */
fun systemComputerName(osName: String = System.getProperty("os.name").orEmpty()): String? {
    if (osName.startsWith("Mac", ignoreCase = true)) macComputerName()?.let { return it }
    return try {
        InetAddress.getLocalHost().hostName.replace(Regex("""\.local\.?$""", RegexOption.IGNORE_CASE), "")
    } catch (_: Exception) {
        null
    }
}

private fun macComputerName(): String? = try {
    val process = ProcessBuilder("/usr/sbin/scutil", "--get", "ComputerName").redirectErrorStream(false).start()
    if (!process.waitFor(2, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        null
    } else {
        process.inputStream.bufferedReader().readText().trim().takeIf { it.isNotEmpty() && process.exitValue() == 0 }
    }
} catch (_: Exception) {
    null
}
