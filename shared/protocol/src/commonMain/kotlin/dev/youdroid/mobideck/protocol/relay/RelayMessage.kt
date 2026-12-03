package dev.youdroid.mobideck.protocol.relay

/*
 * v1.6 relay messages (PROTOCOL.md "v1.6", protocol/v1.6-plan.md), typed. Port of the types in
 * desktop-companion/src/relay/wire.ts. Golden fixtures: protocol/fixtures/relay-to-computer and
 * relay-to-phone. [RelayCodec] decodes and encodes them.
 */

/** A computer as the phone names it: its `serverId` (lowercased on parse) and `serverName`. */
data class WirePeer(val id: String, val name: String)

/** One file of an offer: a relative `/`-separated path and its size in bytes. */
data class XferFile(val path: String, val size: Long)

/** Bytes the receiver already holds of file [index]. */
data class ResumeOffset(val index: Int, val offset: Long)

enum class XferPurpose(val wire: String) {
    Files("files"),
    Clipboard("clipboard"),
    ;

    companion object {
        fun fromWire(value: String?): XferPurpose? = entries.firstOrNull { it.wire == value }
    }
}

enum class ClipKind(val wire: String) {
    Text("text"),
    Image("image"),
    ;

    companion object {
        fun fromWire(value: String?): ClipKind? = entries.firstOrNull { it.wire == value }
    }
}

sealed interface RelayMessage {
    val type: String

    /** The transfer id, for the `xfer*` messages. */
    val transferId: String? get() = null

    /** phone → computer: the other relay-capable computers connected to the phone right now. */
    data class Peers(val peers: List<WirePeer>) : RelayMessage {
        override val type: String get() = RelayWire.PEERS
    }

    /** phone → computer: "send your clipboard to [to]". */
    data class ClipRequest(val requestId: String, val to: String) : RelayMessage {
        override val type: String get() = RelayWire.CLIP_REQUEST
    }

    /** Fields shared by both forms of `xferOffer`. */
    sealed interface XferOffer : RelayMessage {
        val id: String
        val purpose: XferPurpose
        val files: List<XferFile>
        val total: Long
        val clip: ClipKind?
        val requestId: String?
        override val type: String get() = RelayWire.OFFER
        override val transferId: String? get() = id
    }

    /** computer → phone: the offer as the SENDING computer sends it (`to` = the receiver's serverId). */
    data class XferOfferOut(
        override val id: String,
        val to: String,
        override val purpose: XferPurpose,
        override val files: List<XferFile>,
        override val total: Long,
        override val clip: ClipKind? = null,
        override val requestId: String? = null,
    ) : XferOffer {
        /** What the phone forwards to the receiver: `to` replaced by [from] (the sending computer). */
        fun forwardedFrom(from: WirePeer): XferOfferIn = XferOfferIn(id, from, purpose, files, total, clip, requestId)
    }

    /** phone → computer: the offer as the RECEIVING computer gets it (`from` = the sender). */
    data class XferOfferIn(
        override val id: String,
        val from: WirePeer,
        override val purpose: XferPurpose,
        override val files: List<XferFile>,
        override val total: Long,
        override val clip: ClipKind? = null,
        override val requestId: String? = null,
    ) : XferOffer

    /** receiver → sender: the bytes already held per file (0 for new files). */
    data class XferAccept(val id: String, val resume: List<ResumeOffset>) : RelayMessage {
        override val type: String get() = RelayWire.ACCEPT
        override val transferId: String get() = id
    }

    /** receiver → sender: bytes held so far, at least every 1 MiB and at the end. */
    data class XferProgress(val id: String, val received: Long) : RelayMessage {
        override val type: String get() = RelayWire.PROGRESS
        override val transferId: String get() = id
    }

    /** sender → receiver: one lowercase SHA-256 hex per file, in `files` order. */
    data class XferEnd(val id: String, val sha256: List<String>) : RelayMessage {
        override val type: String get() = RelayWire.END
        override val transferId: String get() = id
    }

    /** receiver → sender: the end of a transfer, after `xferEnd`. */
    sealed interface XferDone : RelayMessage {
        val id: String
        override val type: String get() = RelayWire.DONE
        override val transferId: String? get() = id

        /** `ok: true`; [saved] = the folder or file name it was saved as. */
        data class Saved(override val id: String, val saved: String) : XferDone

        /** `ok: false`; [reason] is a reason code (maybe one this version doesn't know). */
        data class Failed(override val id: String, val reason: String) : XferDone
    }

    /** Either side or the phone. [requestId] when the cancel answers a `clipRequest`. */
    data class XferCancel(val id: String, val reason: String, val requestId: String? = null) : RelayMessage {
        override val type: String get() = RelayWire.CANCEL
        override val transferId: String get() = id
    }
}

/** Which end decodes: a computer (messages a phone sends it) or the phone (messages a computer sends). */
enum class RelayRole {
    /** desktop: `peers`, `clipRequest`, `xferOffer` with `from`, and the forwarded `xfer*` (wire.ts `parseRelayMessage`). */
    Computer,

    /** phone: `xferOffer` with `to`, and the other `xfer*` messages a computer sends. */
    Phone,
}

sealed interface RelayParse {
    data class Ok(val message: RelayMessage) : RelayParse

    /** Shape or type error ([reason] as wire.ts words it); [transferId] when the id could be read. */
    data class Invalid(val reason: String, val transferId: String? = null) : RelayParse
}
