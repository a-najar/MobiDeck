package dev.youdroid.mobideck.desktop.server.session

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** A raw protocol client for server tests (the reference's testing/ws-client.ts). */
class TestWsClient private constructor(private val session: DefaultClientWebSocketSession) {
    suspend fun send(json: String) = session.send(Frame.Text(json))

    /** The next text message, parsed. */
    suspend fun next(): JsonObject = withTimeout(TIMEOUT_MS) {
        var frame = session.incoming.receive()
        while (frame !is Frame.Text) frame = session.incoming.receive()
        Json.parseToJsonElement(frame.readText()).jsonObject
    }

    /** Waits for the server to close; returns the close code. */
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

        suspend fun connect(port: Int) = TestWsClient(http.webSocketSession(host = "127.0.0.1", port = port, path = "/"))
    }
}

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

val JsonObject.type: String? get() = str("type")

val JsonObject.code: String? get() = str("code")
