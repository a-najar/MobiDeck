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

    /** Pairing is paused after repeated wrong codes ([PairingBackoff]); the code was not compared. */
    data class Paused(val retryAfterMillis: Long) : PairOutcome
}

/**
 * Global backoff across connections (follow-up D1). Five guesses per code alone would let anyone on
 * the network rotate the code forever: 10^6 codes fall in hours. Rotations forced by wrong codes are
 * counted across every connection. The first is free (a person mistyping); after each later one every
 * `pair` is refused, right code or not, for a window that doubles from [PAUSE_BASE_MS] up to
 * [PAUSE_MAX_MS]. A successful pairing clears the count, and so does [STRIKE_MEMORY_MS] without a
 * wrong code. Same numbers as `pairPauseMs` in desktop-companion/src/pairing.ts.
 */
object PairingBackoff {
    const val FREE_FORCED_ROTATIONS = 1
    const val PAUSE_BASE_MS = 30_000L
    const val PAUSE_MAX_MS = 15 * 60_000L
    const val STRIKE_MEMORY_MS = 60 * 60_000L

    /** How long pairing pauses after [forcedRotations] forced rotations (0 = no pause). */
    fun pauseMs(forcedRotations: Int): Long {
        val paid = forcedRotations - FREE_FORCED_ROTATIONS
        if (paid <= 0) return 0
        return minOf(PAUSE_BASE_MS shl minOf(paid - 1, 30), PAUSE_MAX_MS)
    }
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
    private var forcedRotations = 0
    private var lastFailureAt = Long.MIN_VALUE / 2
    /** As the reference's `#pausedUntil = 0` (not Long.MIN_VALUE: `pausedUntil - now` would overflow). */
    private var pausedUntil = 0L
    private val mutableCode = MutableStateFlow(generateCode())
    private val mutablePausedUntil = MutableStateFlow<Long?>(null)

    /** The current code; every newly issued code (including the first) is emitted. */
    val codes: StateFlow<String> = mutableCode.asStateFlow()

    val code: String get() = mutableCode.value

    /** Milliseconds until `pair` is accepted again; 0 when pairing is not paused. */
    val pausedForMillis: Long get() = synchronized(lock) { (pausedUntil - clock.nowMillis()).coerceAtLeast(0) }

    /**
     * When the pause after repeated wrong codes ends ([Clock] millis), or null when none was started
     * since the last pairing / [startOver]. It is not reset when the time passes: compare with the clock.
     */
    val pausedUntilMillis: StateFlow<Long?> = mutablePausedUntil.asStateFlow()

    /** A new code; wrong guesses so far against the old one no longer count towards its rotation. */
    fun rotate() = synchronized(lock) {
        failures = 0
        mutableCode.value = generateCode()
    }

    /**
     * "New code" pressed by the person at the computer: a new code, and the brute-force pause and its
     * strike count are lifted (only someone who can see the screen can do this, so it is safe, and it
     * is the way out when guesses from the network keep pairing paused). The reference has no such
     * button; its [rotate] keeps the pause, and so does ours.
     */
    fun startOver() = synchronized(lock) {
        forcedRotations = 0
        pausedUntil = 0L
        mutablePausedUntil.value = null
        rotate()
    }

    /** Checks the code; on success persists the device (replacing any earlier pairing) and rotates. */
    fun pair(deviceId: String, deviceName: String, code: String): PairOutcome = synchronized(lock) {
        val nowMs = clock.nowMillis()
        if (nowMs < pausedUntil) return PairOutcome.Paused(pausedUntil - nowMs)
        if (!safeEqual(code, mutableCode.value)) {
            if (nowMs - lastFailureAt >= PairingBackoff.STRIKE_MEMORY_MS) forcedRotations = 0
            lastFailureAt = nowMs
            failures += 1
            if (failures >= MAX_FAILED_ATTEMPTS) {
                rotate()
                forcedRotations += 1
                val pause = PairingBackoff.pauseMs(forcedRotations)
                pausedUntil = nowMs + pause
                if (pause > 0) mutablePausedUntil.value = pausedUntil
                return PairOutcome.TooManyAttempts
            }
            return PairOutcome.BadCode(MAX_FAILED_ATTEMPTS - failures)
        }
        val token = newToken()
        val now = isoNow()
        val device = DeviceRecord(deviceId, deviceName, hashToken(token), pairedAt = now, lastSeenAt = now)
        store.upsert(device)
        forcedRotations = 0
        mutablePausedUntil.value = null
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
