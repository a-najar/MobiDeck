package dev.youdroid.mobideck.desktop.app.relay

import dev.youdroid.mobideck.desktop.server.relay.TransferDirection
import dev.youdroid.mobideck.desktop.server.relay.TransferState
import dev.youdroid.mobideck.desktop.server.relay.TransferView
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import java.util.Locale
import kotlin.math.roundToLong

// Pure presentation of the v1.6 relay for the window (port of desktop-companion/app/relay-model.ts).

/** The tone of a transfer row's status line. */
enum class TransferTone { Ok, Idle, Error }

/** One line of the transfers list, ready to show (relay-model.ts `TransferRow`). */
data class TransferRow(
    val id: String,
    val direction: TransferDirection,
    /** "To Gaming PC" / "From MacBook". */
    val peer: String,
    val name: String,
    val size: String,
    /** 0..100 */
    val percent: Int,
    val status: String,
    val active: Boolean,
    val canCancel: Boolean,
    val canReveal: Boolean,
    val tone: TransferTone,
)

const val SEND_BLOCKED =
    "Connect your phone to this computer and another one first: open MobiDeck on the phone and add the other computer with “+”."

/** The transfers list shows the newest ones only (relay.ts). */
const val MAX_SHOWN_TRANSFERS = 20

/** "512 B", "1.5 KB", "300 MB" (relay-model.ts `formatBytes`). */
fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    val number = if (value >= 100) value.roundToLong().toString() else String.format(Locale.ROOT, "%.1f", value)
    return "$number ${units[unit]}"
}

fun transferRow(view: TransferView): TransferRow {
    val active = !view.state.isFinished
    val percent = if (view.total == 0L) {
        if (view.state == TransferState.Done) 100 else 0
    } else {
        minOf(100L, view.done * 100 / view.total).toInt()
    }
    return TransferRow(
        id = view.id,
        direction = view.direction,
        peer = "${if (view.direction == TransferDirection.Send) "To" else "From"} ${view.peer.name}",
        name = view.name,
        size = if (view.files > 1) "${formatBytes(view.total)} · ${view.files} files" else formatBytes(view.total),
        percent = percent,
        status = if (view.state == TransferState.Active) "${view.status} · $percent%" else view.status,
        active = active,
        canCancel = active,
        canReveal = view.canReveal && view.purpose == XferPurpose.Files,
        tone = when (view.state) {
            TransferState.Done -> TransferTone.Ok
            TransferState.Failed -> TransferTone.Error
            else -> TransferTone.Idle
        },
    )
}
