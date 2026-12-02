package dev.youdroid.mobideck.desktop.server.storage

import java.nio.file.Path
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * `<home>/devices.json`: `{"version":1,"devices":[…]}`. Reference: desktop-companion/src/device-store.ts.
 *
 * Re-reads the file on every call, so a revoke by another process (or the other companion build)
 * takes effect in a running server. Malformed records are skipped; a file without a `devices` array
 * is corrupt and throws. Keys of the file and of each record this build does not know are kept on
 * rewrite.
 */
class FileDeviceStore(private val home: Path) : DeviceStore {
    private val path: Path = home.resolve(FILE_NAME)
    private val lock = Any()

    override fun list(): List<DeviceRecord> = synchronized(lock) { read().records.map { it.record } }

    override fun get(deviceId: String): DeviceRecord? = list().firstOrNull { it.deviceId == deviceId }

    override fun upsert(record: DeviceRecord): Unit = synchronized(lock) {
        val file = read()
        val previous = file.records.firstOrNull { it.record.deviceId == record.deviceId }
        val kept = file.records.filter { it.record.deviceId != record.deviceId }
        write(file.root, kept + StoredRecord(record, previous?.json ?: JsonObject(emptyMap())))
    }

    override fun remove(deviceId: String): Boolean = synchronized(lock) {
        val file = read()
        val remaining = file.records.filter { it.record.deviceId != deviceId }
        if (remaining.size == file.records.size) return false
        write(file.root, remaining)
        true
    }

    private class StoredRecord(val record: DeviceRecord, val json: JsonObject)

    private class DevicesFile(val root: JsonObject, val records: List<StoredRecord>)

    private fun read(): DevicesFile {
        val data = readJsonFile(path) ?: return DevicesFile(JsonObject(emptyMap()), emptyList())
        val devices = (data as? JsonObject)?.get("devices") as? JsonArray
            ?: throw IllegalStateException("$path is corrupt: missing \"devices\" array")
        return DevicesFile(data, devices.mapNotNull { element -> (element as? JsonObject)?.let { obj -> recordOf(obj)?.let { StoredRecord(it, obj) } } })
    }

    private fun write(root: JsonObject, records: List<StoredRecord>) {
        ensureDataDir(home)
        val devices = JsonArray(records.map { stored -> preservingUnknownKeys(stored.json, stored.record.toJson(), RECORD_KEYS) })
        val rewritten = JsonObject(mapOf("version" to JsonPrimitive(1), "devices" to devices))
        writePrivateFile(path, encodeStorageJson(preservingUnknownKeys(root, rewritten, FILE_KEYS)))
    }

    companion object {
        const val FILE_NAME = "devices.json"
        private val FILE_KEYS = setOf("version", "devices")
        private val RECORD_KEYS = setOf("deviceId", "deviceName", "tokenHash", "pairedAt", "lastSeenAt")

        private fun recordOf(obj: JsonObject): DeviceRecord? {
            val fields = RECORD_KEYS.associateWith { key -> (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null }
            return DeviceRecord(fields.getValue("deviceId"), fields.getValue("deviceName"), fields.getValue("tokenHash"), fields.getValue("pairedAt"), fields.getValue("lastSeenAt"))
        }

        private fun DeviceRecord.toJson() = JsonObject(
            mapOf(
                "deviceId" to JsonPrimitive(deviceId),
                "deviceName" to JsonPrimitive(deviceName),
                "tokenHash" to JsonPrimitive(tokenHash),
                "pairedAt" to JsonPrimitive(pairedAt),
                "lastSeenAt" to JsonPrimitive(lastSeenAt),
            ),
        )
    }
}
