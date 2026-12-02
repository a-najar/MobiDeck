package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.storage.DeviceRecord
import dev.youdroid.mobideck.desktop.server.storage.DeviceStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.JsonDocumentStore
import dev.youdroid.mobideck.desktop.server.storage.ProfileStore
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentityStore
import dev.youdroid.mobideck.desktop.server.storage.SettingsStore
import kotlinx.serialization.json.JsonObject

/** A clock tests move by hand. */
class FakeClock(var now: Long = 1_700_000_000_000L) : Clock {
    override fun nowMillis(): Long = now

    fun advance(millis: Long) {
        now += millis
    }
}

class InMemoryServerIdentityStore(
    var identity: ServerIdentity = ServerIdentity("0b6e3c1d-2f4a-4e5b-8c7d-9e0f1a2b3c4d", "Test Mac"),
) : ServerIdentityStore {
    override fun load(): ServerIdentity = identity
}

/** Same semantics as the file store (upsert replaces by id, order = insertion), over a list. */
class InMemoryDeviceStore(initial: List<DeviceRecord> = emptyList()) : DeviceStore {
    private val devices = initial.toMutableList()

    @Synchronized override fun list(): List<DeviceRecord> = devices.toList()

    @Synchronized override fun get(deviceId: String): DeviceRecord? = devices.firstOrNull { it.deviceId == deviceId }

    @Synchronized override fun upsert(record: DeviceRecord) {
        devices.removeAll { it.deviceId == record.deviceId }
        devices += record
    }

    @Synchronized override fun remove(deviceId: String): Boolean = devices.removeAll { it.deviceId == deviceId }
}

/** A JSON file in memory; [writes] counts rewrites so tests can assert "never overwritten". */
open class InMemoryJsonDocumentStore(var document: JsonDocument = JsonDocument.Missing) : JsonDocumentStore {
    var writes: Int = 0
        private set

    @Synchronized override fun read(): JsonDocument = document

    @Synchronized override fun write(json: JsonObject) {
        document = JsonDocument.Present(json)
        writes++
    }
}

class InMemorySettingsStore(document: JsonDocument = JsonDocument.Missing) : InMemoryJsonDocumentStore(document), SettingsStore

class InMemoryProfileStore(document: JsonDocument = JsonDocument.Missing) : InMemoryJsonDocumentStore(document), ProfileStore
