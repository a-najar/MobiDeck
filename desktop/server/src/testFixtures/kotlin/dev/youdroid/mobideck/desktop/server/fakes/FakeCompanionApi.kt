package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import dev.youdroid.mobideck.desktop.server.api.KeyFailureNotice
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Scriptable [CompanionApi] for UI view-model tests: tests set the flows directly and read the
 * recorded commands. Behaves like the real one for the basics (start → Running, revoke removes).
 */
class FakeCompanionApi(
    private val port: Int = 7711,
    private val serverId: String = "0b6e3c1d-2f4a-4e5b-8c7d-9e0f1a2b3c4d",
    private val serverName: String = "Test Mac",
    private val codes: Iterator<String> = generateSequence(100_000) { it + 1 }.map { it.toString() }.iterator(),
) : CompanionApi {
    override val status = MutableStateFlow<ServerStatus>(ServerStatus.Stopped)
    override val pairingCode = MutableStateFlow<String?>(null)
    override val pairedDevices = MutableStateFlow<List<PairedDevice>>(emptyList())
    override val discovery = MutableStateFlow<DiscoveryStatus>(DiscoveryStatus.Stopped)
    override val configWarning = MutableStateFlow<String?>(null)
    override val recentFailures = MutableStateFlow<List<KeyFailureNotice>>(emptyList())
    override val accessibilityBlocked = MutableStateFlow(false)
    override val pairingPausedUntil = MutableStateFlow<Long?>(null)

    var starts = 0
        private set
    var stops = 0
        private set
    val revoked = mutableListOf<String>()

    /** When set, [start] ends in this status instead of Running (e.g. PortInUse). */
    var startFailure: ServerStatus? = null

    override suspend fun start() {
        starts++
        status.value = startFailure ?: ServerStatus.Running(port, serverId, serverName).also { pairingCode.value = codes.next() }
    }

    override suspend fun stop() {
        stops++
        status.value = ServerStatus.Stopped
        pairingCode.value = null
    }

    override fun rotatePairingCode() {
        if (status.value is ServerStatus.Running) pairingCode.value = codes.next()
        pairingPausedUntil.value = null
    }

    override suspend fun revoke(deviceId: String): Boolean {
        revoked += deviceId
        var removed = false
        pairedDevices.update { list -> list.filterNot { it.deviceId == deviceId }.also { removed = it.size != list.size } }
        return removed
    }
}
