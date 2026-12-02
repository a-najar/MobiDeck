package dev.youdroid.mobideck.desktop.server.api

import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The in-process API the desktop UI (:desktopApp) uses — the replacement for the Electron app's IPC.
 * Implemented by the SERVER-CORE agent (`DesktopCompanion`, wiring sessions, pairing, stores and
 * discovery); the UI's view models are tested against `FakeCompanionApi` (testFixtures).
 *
 * All state is exposed as [StateFlow]s that are safe to collect from the UI thread. Commands never
 * block the caller's thread: the suspending ones move their file and network work off it.
 */
interface CompanionApi {
    val status: StateFlow<ServerStatus>

    /** The current 6-digit pairing code while running, else null. Single use: it rotates after a pairing. */
    val pairingCode: StateFlow<String?>

    /** Paired phones (devices.json), newest pairing first, with live connection state. */
    val pairedDevices: StateFlow<List<PairedDevice>>

    val discovery: StateFlow<DiscoveryStatus>

    /**
     * An edit to profile.json (or a settings.json) that could not be used while the server keeps
     * running on the last good profile / the defaults. Cleared by the next valid profile reload.
     */
    val configWarning: StateFlow<String?> get() = NO_WARNING

    /** Keys whose action failed, newest first, at most [MAX_RECENT_FAILURES] (the Electron window's list). */
    val recentFailures: StateFlow<List<KeyFailureNotice>> get() = NO_FAILURES

    /** macOS refused a key or remote input because MobiDeck is not allowed under Accessibility. */
    val accessibilityBlocked: StateFlow<Boolean> get() = NOT_BLOCKED

    /** Binds the port, loads identity/profile, starts discovery. Failures end in [status], not exceptions. */
    suspend fun start()

    /** Closes every session and the port, stops discovery. Idempotent. */
    suspend fun stop()

    /** Issues a new pairing code (and resets the failed-attempt counter). */
    fun rotatePairingCode()

    /** Forgets the phone and closes its session if connected. False when it wasn't paired. */
    suspend fun revoke(deviceId: String): Boolean

    companion object {
        /** desktop-companion/app/model.ts `MAX_FAILURES`. */
        const val MAX_RECENT_FAILURES = 8

        private val NO_WARNING = MutableStateFlow<String?>(null).asStateFlow()
        private val NO_FAILURES = MutableStateFlow<List<KeyFailureNotice>>(emptyList()).asStateFlow()
        private val NOT_BLOCKED = MutableStateFlow(false).asStateFlow()
    }
}

/** A key press whose action failed; [atMillis] is when (epoch millis). */
data class KeyFailureNotice(val keyId: String, val message: String, val atMillis: Long, val accessibilityBlocked: Boolean)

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
