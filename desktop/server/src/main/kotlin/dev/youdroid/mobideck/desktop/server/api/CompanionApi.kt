package dev.youdroid.mobideck.desktop.server.api

import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import kotlinx.coroutines.flow.StateFlow

/**
 * The in-process API the desktop UI (:desktopApp) uses — the replacement for the Electron app's IPC.
 * Implemented by the SERVER-CORE agent (`DesktopCompanion`, wiring sessions, pairing, stores and
 * discovery); the UI's view models are tested against `FakeCompanionApi` (testFixtures).
 *
 * All state is exposed as [StateFlow]s that are safe to collect from the UI thread; commands are
 * cheap and never block on the network.
 */
interface CompanionApi {
    val status: StateFlow<ServerStatus>

    /** The current 6-digit pairing code while running, else null. Single use: it rotates after a pairing. */
    val pairingCode: StateFlow<String?>

    /** Paired phones (devices.json), newest pairing first, with live connection state. */
    val pairedDevices: StateFlow<List<PairedDevice>>

    val discovery: StateFlow<DiscoveryStatus>

    /** Binds the port, loads identity/profile, starts discovery. Failures end in [status], not exceptions. */
    suspend fun start()

    /** Closes every session and the port, stops discovery. Idempotent. */
    suspend fun stop()

    /** Issues a new pairing code (and resets the failed-attempt counter). */
    fun rotatePairingCode()

    /** Forgets the phone and closes its session if connected. False when it wasn't paired. */
    fun revoke(deviceId: String): Boolean
}

sealed interface ServerStatus {
    data object Stopped : ServerStatus

    data object Starting : ServerStatus

    data class Running(val port: Int, val serverId: String, val serverName: String) : ServerStatus

    /** Another app (often the Electron companion) owns the port. */
    data class PortInUse(val port: Int) : ServerStatus

    /** profile.json / settings.json could not be used; [message] is user-facing. */
    data class ConfigError(val message: String) : ServerStatus

    data class Failed(val message: String) : ServerStatus
}

data class PairedDevice(
    val deviceId: String,
    val deviceName: String,
    /** ISO-8601, as stored. */
    val pairedAt: String,
    val lastSeenAt: String,
    val connected: Boolean,
)
