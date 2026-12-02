package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.session.SessionHandler
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket

/**
 * The WebSocket listener (PROTOCOL.md: path `/`, text frames ≤ 64 KiB). Owns only the Ktor engine;
 * every connection goes to [sessions]. Binary limits for camera/relay (phase 5) raise
 * [maxFrameBytes] when those features are advertised.
 */
class DeckServer(
    private val config: ServerConfig,
    private val sessions: SessionHandler,
    private val maxFrameBytes: Long = MAX_TEXT_FRAME_BYTES,
) {
    private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    /** The bound port (useful with port 0 in tests), or null when stopped. */
    @Volatile var boundPort: Int? = null
        private set

    /** Binds and starts serving. Throws [java.net.BindException] when the port is taken. */
    suspend fun start() {
        check(engine == null) { "already started" }
        val server = embeddedServer(CIO, port = config.port, host = config.host) {
            install(WebSockets) {
                maxFrameSize = maxFrameBytes
                masking = false
            }
            routing {
                webSocket("/") { sessions.handle(this) }
            }
        }
        server.startSuspend(wait = false)
        engine = server
        boundPort = server.engine.resolvedConnectors().first().port
    }

    suspend fun stop() {
        val server = engine ?: return
        engine = null
        boundPort = null
        server.stopSuspend(gracePeriodMillis = STOP_GRACE_MS, timeoutMillis = STOP_TIMEOUT_MS)
    }

    companion object {
        /** PROTOCOL.md: a text frame is at most 64 KiB. */
        const val MAX_TEXT_FRAME_BYTES = 64L * 1024
        private const val STOP_GRACE_MS = 200L
        private const val STOP_TIMEOUT_MS = 2_000L
    }
}
