package dev.youdroid.mobideck.data.remote.relay

import dev.youdroid.mobideck.domain.remote.RelayFrame
import dev.youdroid.mobideck.protocol.relay.Mdx1
import dev.youdroid.mobideck.protocol.relay.Mdx1Decode
import dev.youdroid.mobideck.protocol.relay.Mdx1Header
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okio.ByteString

// The v1.6 wire format itself (message names, limits, MDX1 framing) lives in :shared:protocol
// (`dev.youdroid.mobideck.protocol.relay`); this file adapts it to the phone's zero-copy frames.

/** True when the frame starts with `MDX1` (it may still be malformed). */
internal fun RelayFrame.isMdx1(): Boolean = Mdx1.startsWithMagic(size) { this[it] }

/** The header of a well-formed MDX1 data frame, or null. The payload is never read by the phone. */
internal fun RelayFrame.mdx1Header(): Mdx1Header? = (Mdx1.decodeHeader(size) { this[it] } as? Mdx1Decode.Ok)?.header

/** A received WebSocket binary message; forwarding sends this same [ByteString], no copy. */
internal class SocketRelayFrame(val bytes: ByteString) : RelayFrame {
    override val size: Int get() = bytes.size
    override fun get(index: Int): Byte = bytes[index]
}

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
