package dev.youdroid.mobideck.desktop.server.pairing

// The pairing QR code. Reference: desktop-companion/src/profiles/qr.ts (a pure byte-mode QR encoder,
// ECC level M, versions 1–40, quiet zone 4) and app/renderer/pairing-qr.ts. The SETTINGS agent ports
// the encoder (pure Kotlin, no AWT) with qr.test.ts; the UI draws [QrMatrix] on a Canvas.

/** A square QR symbol: `dark(x, y)` for 0 ≤ x, y < [size] (quiet zone NOT included). */
class QrMatrix(val size: Int, private val modules: BooleanArray) {
    init {
        require(modules.size == size * size) { "expected ${size * size} modules, got ${modules.size}" }
    }

    fun dark(x: Int, y: Int): Boolean = modules[y * size + x]

    override fun equals(other: Any?): Boolean = other is QrMatrix && size == other.size && modules.contentEquals(other.modules)

    override fun hashCode(): Int = 31 * size + modules.contentHashCode()

    companion object {
        /** qr.ts `QR_QUIET_ZONE`: light modules to leave around the symbol. */
        const val QUIET_ZONE = 4
    }
}

/** Pure: encodes [text] (the `mobideck://pair?…` URI, `PairingUri` in :shared:protocol). */
fun interface QrEncoder {
    /** Null when [text] is too long for version 40. */
    fun encode(text: String): QrMatrix?
}

/** Stand-in until the qr.ts port lands: no QR (the Status screen then shows the code and addresses only). */
object NoQrEncoder : QrEncoder {
    override fun encode(text: String): QrMatrix? = null
}
