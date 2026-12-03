package dev.youdroid.mobideck.desktop.server.relay

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** A raw phone-side client for relay tests: text and binary frames both ways (testing/ws-client.ts). */
class RelayWsClient private constructor(private val session: DefaultClientWebSocketSession) {
    sealed interface In {
        data class Text(val json: JsonObject) : In

        class Binary(val bytes: ByteArray) : In
    }

    suspend fun send(json: String) = session.send(Frame.Text(json))

    suspend fun sendBinary(bytes: ByteArray) = session.send(Frame.Binary(true, bytes))

    /** The next frame of either kind. */
    suspend fun nextAny(timeoutMs: Long = TIMEOUT_MS): In = withTimeout(timeoutMs) {
        while (true) {
            when (val frame = session.incoming.receive()) {
                is Frame.Text -> return@withTimeout In.Text(Json.parseToJsonElement(frame.readText()).jsonObject)
                is Frame.Binary -> return@withTimeout In.Binary(frame.data)
                else -> Unit
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException()
    }

    /** The next text message (binary frames skipped). */
    suspend fun next(timeoutMs: Long = TIMEOUT_MS): JsonObject {
        while (true) {
            val frame = nextAny(timeoutMs)
            if (frame is In.Text) return frame.json
        }
    }

    /** True when nothing arrives for [ms]. */
    suspend fun quiet(ms: Long = 200): Boolean = try {
        nextAny(ms)
        false
    } catch (_: TimeoutCancellationException) {
        true
    }

    suspend fun closedCode(): Int? = withTimeout(TIMEOUT_MS) {
        try {
            for (frame in session.incoming) Unit
        } catch (_: Exception) {
            // OkHttp reports a protocol close (e.g. 1009) as a failure of the channel.
        }
        session.closeReason.await()?.code?.toInt()
    }

    suspend fun close() = runCatching { session.close() }

    companion object {
        const val TIMEOUT_MS = 5_000L
        val http = HttpClient(OkHttp) { install(WebSockets) }

        suspend fun connect(port: Int) = RelayWsClient(http.webSocketSession(host = "127.0.0.1", port = port, path = "/"))
    }
}
