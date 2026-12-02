package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom
import java.util.UUID

/**
 * Stand-in [CompanionApi] for the phase-1 UI while `DesktopCompanion` (SERVER-CORE) is not merged:
 * it opens **no** port and touches no files, it only lets the window and tray be exercised.
 * Replace its use in [createCompanionApi] with the real companion when it lands.
 */
internal class PreviewCompanionApi(private val port: Int = ServerConfig.DEV_PORT) : CompanionApi {
    private val random = SecureRandom()
    private val serverId = UUID.randomUUID().toString()
    private val _status = MutableStateFlow<ServerStatus>(ServerStatus.Stopped)
    private val _pairingCode = MutableStateFlow<String?>(null)
    private val _pairedDevices = MutableStateFlow<List<PairedDevice>>(emptyList())
    private val _discovery = MutableStateFlow<DiscoveryStatus>(DiscoveryStatus.Stopped)

    override val status: StateFlow<ServerStatus> = _status.asStateFlow()
    override val pairingCode: StateFlow<String?> = _pairingCode.asStateFlow()
    override val pairedDevices: StateFlow<List<PairedDevice>> = _pairedDevices.asStateFlow()
    override val discovery: StateFlow<DiscoveryStatus> = _discovery.asStateFlow()

    override suspend fun start() {
        _status.value = ServerStatus.Running(port, serverId, "Preview — not listening")
        _pairingCode.value = newCode()
        _discovery.value = DiscoveryStatus.Failed("this preview build has no server yet.")
    }

    override suspend fun stop() {
        _status.value = ServerStatus.Stopped
        _pairingCode.value = null
        _discovery.value = DiscoveryStatus.Stopped
    }

    override fun rotatePairingCode() {
        if (_status.value is ServerStatus.Running) _pairingCode.value = newCode()
    }

    override fun revoke(deviceId: String): Boolean {
        val before = _pairedDevices.value
        _pairedDevices.value = before.filterNot { it.deviceId == deviceId }
        return _pairedDevices.value.size != before.size
    }

    private fun newCode(): String = random.nextInt(CODE_BOUND).toString().padStart(CODE_LENGTH, '0')

    private companion object {
        const val CODE_BOUND = 1_000_000
        const val CODE_LENGTH = 6
    }
}

/** The API the app runs on. Phase 1: the preview stand-in; SERVER-CORE swaps in `DesktopCompanion`. */
internal fun createCompanionApi(): CompanionApi = PreviewCompanionApi()
