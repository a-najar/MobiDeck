package dev.youdroid.mobideck.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Phone → desktop messages (PROTOCOL.md). v1.6 relay messages (`peers`, `clipRequest`, `xfer*`) are
 * typed separately in `relay/` (`RelayMessage`, `RelayCodec`, `RelayWire`, `Mdx1`).
 */
@Serializable
sealed interface ClientMessage {
    /**
     * [features] (v1.4): what this app can render; informational for the desktop. Absent on the
     * wire means none (as the reference companion reads it), so the phone always sends its list.
     */
    @Serializable
    @SerialName("hello")
    data class Hello(
        val v: Int,
        val deviceId: String,
        val deviceName: String,
        val token: String,
        val features: List<String> = emptyList(),
    ) : ClientMessage {
        // The token is a long-lived secret: keep it out of logs.
        override fun toString(): String = "Hello(v=$v, deviceId=$deviceId, deviceName=$deviceName, token=******, features=$features)"
    }

    @Serializable
    @SerialName("pair")
    data class Pair(
        val v: Int,
        val deviceId: String,
        val deviceName: String,
        val code: String,
        val features: List<String> = emptyList(),
    ) : ClientMessage {
        override fun toString(): String = "Pair(v=$v, deviceId=$deviceId, deviceName=$deviceName, code=******, features=$features)"
    }

    /** [gesture] (v1.4): `tap` / `hold` / `double`; null (left out) means tap. */
    @Serializable
    @SerialName("press")
    data class Press(val keyId: String, val requestId: String, val gesture: String? = null) : ClientMessage

    /** v1.4 (feature `profiles`). */
    @Serializable
    @SerialName("selectProfile")
    data class SelectProfile(val id: String) : ClientMessage

    /** v1.4 (feature `pointer`): relative move in logical px. */
    @Serializable
    @SerialName("pointer")
    data class Pointer(val dx: Float, val dy: Float) : ClientMessage

    /** v1.4 (feature `pointer`). */
    @Serializable
    @SerialName("scroll")
    data class Scroll(val dx: Float, val dy: Float) : ClientMessage

    /** v1.4 (feature `pointer`): button left|right|middle; state click|down|up. */
    @Serializable
    @SerialName("click")
    data class Click(val button: String, val state: String = "click") : ClientMessage

    /** v1.4 (feature `keyboard`). */
    @Serializable
    @SerialName("typeText")
    data class TypeText(val text: String) : ClientMessage

    /** v1.4 (feature `keyboard`). */
    @Serializable
    @SerialName("typeKey")
    data class TypeKey(val key: String, val modifiers: List<String> = emptyList()) : ClientMessage

    /** v1.2: a strip slider moved. Throttled by the caller (≤ 20/s, final value always sent). */
    @Serializable
    @SerialName("slide")
    data class Slide(val id: String, val value: Float) : ClientMessage

    /** v1.5 (feature `camera`): this phone started / stopped streaming; facing is front|back. */
    @Serializable
    @SerialName("cameraStatus")
    data class CameraStatus(val streaming: Boolean, val facing: String) : ClientMessage

    /** v1.1: ask for the PNG behind a key's `image` hash. */
    @Serializable
    @SerialName("getImage")
    data class GetImage(val hash: String) : ClientMessage
}
