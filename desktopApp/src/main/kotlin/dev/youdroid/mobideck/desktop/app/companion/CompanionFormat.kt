package dev.youdroid.mobideck.desktop.app.companion

import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Locale

/*
 * Pure presentation rules of the companion window and tray. Ported from the Electron companion's
 * `desktop-companion/app/model.ts` (statusLine, formatPairingCode, portInUseMessage) and
 * `app/renderer/renderer.ts` (statusPill, timeAgo, device rows). When the two disagree, the
 * TypeScript wording wins; [ServerStatus.Stopped] is the only Kotlin-only state (the Electron app
 * cannot stop its server without quitting).
 */

/** Shown instead of a code while there is none (the Electron app's placeholder, en dashes). */
const val NO_PAIRING_CODE = "––– –––"

private const val PAIRING_CODE_LENGTH = 6
private const val PAIRING_CODE_SPLIT = 3
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
private const val SECONDS_PER_DAY = 86_400L
private const val MILLIS_PER_SECOND = 1_000.0

/** "123456" → "123 456"; anything that is not exactly six characters → [NO_PAIRING_CODE]. */
fun formatPairingCode(code: String?): String =
    if (code != null && code.length == PAIRING_CODE_LENGTH) {
        "${code.take(PAIRING_CODE_SPLIT)} ${code.drop(PAIRING_CODE_SPLIT)}"
    } else {
        NO_PAIRING_CODE
    }

fun connectedCount(devices: List<PairedDevice>): Int = devices.count { it.connected }

/** First line of the tray menu. */
fun statusLine(status: ServerStatus, devices: List<PairedDevice>): String = when (status) {
    ServerStatus.Starting -> "Starting…"
    ServerStatus.Stopped -> "Not running · stopped"
    is ServerStatus.PortInUse -> "Not running · port ${status.port} is in use"
    is ServerStatus.ConfigError -> "Not running · profile.json has errors"
    is ServerStatus.Failed -> "Not running · error"
    is ServerStatus.Running -> "Running · ${phonesConnected(connectedCount(devices))} connected"
}

private fun phonesConnected(n: Int): String = when (n) {
    0 -> "no phones"
    1 -> "1 phone"
    else -> "$n phones"
}

/** The Electron window's Accessibility help (app/renderer/renderer.ts), shown once macOS blocked a key or input. */
fun accessibilityWarning(blocked: Boolean, app: String = "MobiDeck"): String? =
    if (blocked) {
        "macOS blocked a key or remote input. Turn on “$app” in System Settings › Privacy & Security › Accessibility, then quit and reopen $app."
    } else {
        null
    }

/**
 * The Status banner while pairing is paused after repeated wrong codes (D1), [leftMillis] until it
 * ends; null when it is not paused. Phones hear only "too many wrong codes", so the computer says why.
 */
fun pairingPauseNotice(leftMillis: Long?): String? {
    if (leftMillis == null || leftMillis <= 0) return null
    val seconds = (leftMillis + 999) / 1000
    val time = if (seconds < 60) "$seconds s" else "${(seconds + 59) / 60} min"
    return "Pairing is paused for $time after repeated wrong codes. If that wasn't you, someone on " +
        "this network may be guessing. New code lets your phone pair now."
}

fun portInUseMessage(port: Int): String =
    "Port $port is already in use — another MobiDeck companion is probably running " +
        "(for example the command-line one started with \"npm start\"). Quit it, then press Retry."

/** Why the server is not running, user-facing; null while it is running, starting or stopped on purpose. */
fun problemMessage(status: ServerStatus): String? = when (status) {
    is ServerStatus.PortInUse -> portInUseMessage(status.port)
    is ServerStatus.ConfigError -> status.message
    is ServerStatus.Failed -> status.message
    ServerStatus.Starting, ServerStatus.Stopped, is ServerStatus.Running -> null
}

enum class StatusTone { Neutral, Ok, Bad }

data class StatusPill(val text: String, val tone: StatusTone)

/** The pill next to the server name in the window header. */
fun statusPill(status: ServerStatus, devices: List<PairedDevice>): StatusPill = when (status) {
    ServerStatus.Starting -> StatusPill("Starting…", StatusTone.Neutral)
    ServerStatus.Stopped -> StatusPill("Stopped", StatusTone.Neutral)
    is ServerStatus.Running -> connectedCount(devices).let { n ->
        StatusPill(if (n == 0) "Running" else "$n connected", StatusTone.Ok)
    }
    is ServerStatus.PortInUse, is ServerStatus.ConfigError, is ServerStatus.Failed -> StatusPill("Not running", StatusTone.Bad)
}

/**
 * "just now" / "5 min ago" / "3 h ago", or the localized date after a day. Empty when [iso] is not
 * a timestamp (the Electron renderer does the same). Future times count as "just now".
 */
fun timeAgo(iso: String, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val then = parseInstant(iso) ?: return ""
    val seconds = Math.round((nowMillis - then.toEpochMilli()) / MILLIS_PER_SECOND).coerceAtLeast(0L)
    return when {
        seconds < SECONDS_PER_MINUTE -> "just now"
        seconds < SECONDS_PER_HOUR -> "${seconds / SECONDS_PER_MINUTE} min ago"
        seconds < SECONDS_PER_DAY -> "${seconds / SECONDS_PER_HOUR} h ago"
        else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(then.atZone(zone))
    }
}

/** Second line of a paired-phone row. */
fun deviceSubtitle(connected: Boolean, lastSeenAt: String, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
    if (connected) "Connected" else "Last seen ${timeAgo(lastSeenAt, nowMillis, zone, locale)}".trimEnd()

fun displayName(deviceName: String): String = deviceName.ifBlank { UNNAMED_PHONE }

const val UNNAMED_PHONE = "Unnamed phone"

/**
 * Newest pairing first (the [dev.youdroid.mobideck.desktop.server.api.CompanionApi] contract),
 * re-applied here so the list never depends on store order. Unparseable dates go last; ties keep
 * their input order, so rows don't jump when a phone connects.
 */
fun orderDevices(devices: List<PairedDevice>): List<PairedDevice> =
    devices.sortedWith(compareByDescending<PairedDevice, Long?>(nullsFirst()) { parseInstant(it.pairedAt)?.toEpochMilli() })

/** "192.168.1.20:7711" entries for typing the address on the phone; empty unless advertising. */
fun reachableAddresses(status: ServerStatus, discovery: DiscoveryStatus): List<String> {
    val port = (status as? ServerStatus.Running)?.port ?: return emptyList()
    return (discovery as? DiscoveryStatus.Advertising)?.addresses?.map { "$it:$port" }.orEmpty()
}

/** A discovery problem worth a warning banner while the server runs (phones can still use QR / IP). */
fun discoveryWarning(status: ServerStatus, discovery: DiscoveryStatus): String? {
    if (status !is ServerStatus.Running) return null
    return when (discovery) {
        is DiscoveryStatus.Failed -> "Phones can't find this computer automatically: ${discovery.reason} Pair by QR code or address instead."
        is DiscoveryStatus.Advertising -> if (discovery.addresses.isEmpty()) NO_LAN_ADDRESS else null
        DiscoveryStatus.Starting, DiscoveryStatus.Stopped -> null
    }
}

const val NO_LAN_ADDRESS = "No LAN address — is Wi-Fi connected?"

enum class ServerCommand { Start, Stop }

/** The tray menu, rendered by `Tray { … }` in Main.kt. */
data class TrayMenuState(
    val statusLine: String,
    val showWindowLabel: String,
    val serverToggleLabel: String,
    val serverToggle: ServerCommand,
)

fun trayMenu(status: ServerStatus, pairingCode: String?, devices: List<PairedDevice>): TrayMenuState {
    val running = status is ServerStatus.Running
    val stoppable = running || status == ServerStatus.Starting
    return TrayMenuState(
        statusLine = statusLine(status, devices),
        showWindowLabel = if (running) "Show pairing code (${formatPairingCode(pairingCode)})…" else "Show MobiDeck…",
        serverToggleLabel = if (stoppable) "Stop server" else "Start server",
        serverToggle = if (stoppable) ServerCommand.Stop else ServerCommand.Start,
    )
}

private fun parseInstant(iso: String): Instant? = try {
    Instant.parse(iso)
} catch (_: DateTimeParseException) {
    null
}
