package dev.youdroid.mobideck.desktop.server.pairing

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.storage.DeviceRecord
import dev.youdroid.mobideck.desktop.server.storage.DeviceStore
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface PairOutcome {
    /** [token] is the raw secret: sent once in `welcome`, never stored or logged. */
    class Ok(val token: String, val device: DeviceRecord) : PairOutcome {
        override fun toString(): String = "Ok(token=******, device=$device)"
    }

    data class BadCode(val attemptsLeft: Int) : PairOutcome

    data object TooManyAttempts : PairOutcome
}

/**
 * A 6-digit code proves the user can see this computer's screen; success yields a per-device token
 * of which only the SHA-256 is kept. Codes are single use and rotate after [MAX_FAILED_ATTEMPTS]
 * wrong ones. Reference: `PairingService` in desktop-companion/src/pairing.ts.
 *
 * Thread-safe: sessions call it from their own coroutines and the UI revokes from its own thread.
 * Every read-modify-write of the device store ([pair], [authenticate], [revoke]) runs under one
 * lock. Node runs the reference on one thread, so there a `get` and the following `upsert` could
 * never be split by a revoke; here an unlocked `authenticate` could write a just-revoked device back.
 */
class PairingService(
    private val store: DeviceStore,
    private val clock: Clock = SystemClock,
    private val generateCode: () -> String = ::generatePairingCode,
    private val newToken: () -> String = ::generateToken,
) {
    private val lock = Any()
    private var failures = 0
    private val mutableCode = MutableStateFlow(generateCode())

    /** The current code; every newly issued code (including the first) is emitted. */
    val codes: StateFlow<String> = mutableCode.asStateFlow()

    val code: String get() = mutableCode.value

    fun rotate() = synchronized(lock) {
        failures = 0
        mutableCode.value = generateCode()
    }

    /** Checks the code; on success persists the device (replacing any earlier pairing) and rotates. */
    fun pair(deviceId: String, deviceName: String, code: String): PairOutcome = synchronized(lock) {
        if (!safeEqual(code, mutableCode.value)) {
            failures += 1
            if (failures >= MAX_FAILED_ATTEMPTS) {
                rotate()
                return PairOutcome.TooManyAttempts
            }
            return PairOutcome.BadCode(MAX_FAILED_ATTEMPTS - failures)
        }
        val token = newToken()
        val now = isoNow()
        val device = DeviceRecord(deviceId, deviceName, hashToken(token), pairedAt = now, lastSeenAt = now)
        store.upsert(device)
        // Single use: anyone who glimpsed the code can't pair a second device with it.
        rotate()
        PairOutcome.Ok(token, device)
    }

    /** The device when the token matches its stored hash; also refreshes `lastSeenAt` and the name. */
    fun authenticate(deviceId: String, deviceName: String, token: String): DeviceRecord? = synchronized(lock) {
        val device = store.get(deviceId) ?: return null
        if (!verifyToken(token, device.tokenHash)) return null
        val updated = device.copy(deviceName = deviceName.ifEmpty { device.deviceName }, lastSeenAt = isoNow())
        store.upsert(updated)
        updated
    }

    /** True while the device is still paired with the same token (not revoked, not re-paired). */
    fun isStillPaired(deviceId: String, tokenHash: String): Boolean {
        val device = store.get(deviceId) ?: return false
        return safeEqual(device.tokenHash, tokenHash)
    }

    fun revoke(deviceId: String): Boolean = synchronized(lock) { store.remove(deviceId) }

    /** `Date.toISOString()` format: UTC with milliseconds, e.g. `2026-01-02T03:04:05.006Z`. */
    private fun isoNow(): String = isoTimestamp(clock.nowMillis())
}

fun isoTimestamp(epochMillis: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
        .withZone(java.time.ZoneOffset.UTC)
        .format(Instant.ofEpochMilli(epochMillis))
