package dev.youdroid.mobideck.desktop.server.storage

import kotlinx.serialization.json.JsonObject

// Ports for the private on-disk state in the data folder (ServerConfig.home, default ~/.mobideck).
// File implementations (SERVER-CORE agent) must match desktop-companion/src/storage.ts: folder 0700,
// files 0600, atomic writes (temp file + rename), and — because the Electron and Kotlin builds
// alternate during the beta — every rewrite PRESERVES JSON KEYS THIS BUILD DOES NOT KNOW.

/** Stable identity of this computer: sent in `welcome`, advertised over mDNS (TXT `id`, `name`). */
data class ServerIdentity(
    /** Lowercase UUID, generated once. */
    val serverId: String,
    /** User-facing name, at most 63 chars (one DNS-SD label). */
    val serverName: String,
)

/**
 * `<home>/server.json`. Reference: desktop-companion/src/server-identity.ts.
 */
interface ServerIdentityStore {
    /**
     * The identity, creating `server.json` with a fresh UUID on first run. `serverName` in the file
     * is an optional user override (trimmed, max 63 chars); otherwise the computer's name (macOS
     * `ComputerName`, else the host name without `.local`, else "MobiDeck computer").
     */
    fun load(): ServerIdentity
}

/**
 * One paired phone as stored in `<home>/devices.json` (`{"version":1,"devices":[…]}`). Only the
 * SHA-256 (lowercase hex) of the token is ever stored. Timestamps are ISO-8601 UTC strings, as the
 * reference writes them (`Date.toISOString()`).
 */
data class DeviceRecord(
    val deviceId: String,
    val deviceName: String,
    val tokenHash: String,
    val pairedAt: String,
    val lastSeenAt: String,
) {
    override fun toString(): String = "DeviceRecord(deviceId=$deviceId, deviceName=$deviceName, tokenHash=******, pairedAt=$pairedAt, lastSeenAt=$lastSeenAt)"
}

/**
 * Paired phones. Reference: desktop-companion/src/device-store.ts.
 *
 * The file implementation re-reads `devices.json` on every call, so a revoke made by another
 * process (CLI, the other companion build) takes effect in a running server. Records that are not
 * well formed are skipped on read; a file without a `devices` array is corrupt and throws.
 */
interface DeviceStore {
    fun list(): List<DeviceRecord>
    fun get(deviceId: String): DeviceRecord?

    /** Inserts, or replaces the record with the same [DeviceRecord.deviceId]. */
    fun upsert(record: DeviceRecord)

    /** False when no such device was paired. */
    fun remove(deviceId: String): Boolean
}

/** Result of reading a JSON document from the data folder. */
sealed interface JsonDocument {
    /** The file does not exist (first run): callers use defaults. */
    data object Missing : JsonDocument

    /** The file exists but is not a JSON object; callers report [reason] and use defaults, never overwrite silently. */
    data class Invalid(val reason: String) : JsonDocument

    data class Present(val json: JsonObject) : JsonDocument
}

/**
 * A whole JSON file, passed through as a [JsonObject] so unknown keys survive. Typed views
 * (settings model, profile config) are parsed from it and written back with [preservingUnknownKeys].
 */
interface JsonDocumentStore {
    fun read(): JsonDocument

    /** Atomic, private (0600) write of the whole document. */
    fun write(json: JsonObject)
}

/** `<home>/settings.json` — this computer's privacy switches. Reference: desktop-companion/src/settings.ts. */
interface SettingsStore : JsonDocumentStore

/**
 * A read-modify-write of this document under the store instance's own lock. Every writer of one file
 * in this process must share the instance (settings.json: the window's settings and the active deck),
 * or a change made between another writer's read and write is lost.
 */
inline fun <T> JsonDocumentStore.exclusively(block: () -> T): T = synchronized(this) { block() }

/** `<home>/profile.json` — the deck (keys, pages, actions). Reference: desktop-companion/src/config.ts. */
interface ProfileStore : JsonDocumentStore

/**
 * The document to write when a build that understands only [knownKeys] rewrites [original] as
 * [rewritten]: every key of [original] outside [knownKeys] is kept as is, known keys come from
 * [rewritten] (a known key missing from [rewritten] is removed). Pure.
 */
fun preservingUnknownKeys(original: JsonObject, rewritten: JsonObject, knownKeys: Set<String>): JsonObject =
    JsonObject(original.filterKeys { it !in knownKeys } + rewritten.filterKeys { it in knownKeys })
