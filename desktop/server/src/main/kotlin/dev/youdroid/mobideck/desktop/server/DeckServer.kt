package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.session.SessionHandler
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket

/**
 * The WebSocket listener (PROTOCOL.md: path `/`, text frames ≤ 64 KiB). Owns only the Ktor engine;
 * every connection goes to [sessions]. Binary limits for the relay (phase 4) and the camera (phase 5)
 * come from [SessionHandler.maxFrameBytes].
 *
 * Two guards sit in front of every session:
 * - **No browsers (D1):** an upgrade carrying an `Origin` header is refused with 403 before it
 *   reaches [sessions] ([isAllowedUpgradeOrigin]); the phone apps never send one.
 * - **Dead links (D5):** a ping every [pingPeriodMs]; a peer that has not answered with a pong
 *   [pingTimeoutMs] later is closed, so a half-open TCP connection (phone off Wi-Fi, app killed
 *   without a FIN) stops counting as connected. Both phone clients answer pings on their own:
 *   OkHttp's `RealWebSocket` on Android, `NSURLSessionWebSocketTask` under Ktor's Darwin engine on iOS.
 *   Unit-tested for the JVM client only; iOS was checked on the simulator (idle past the timeout).
 */
class DeckServer(
    private val config: ServerConfig,
    private val sessions: SessionHandler,
    /** The handler's limit: 64 KiB, or a full MDX1 relay chunk when the relay is on (text frames stay at 64 KiB there). */
    private val maxFrameBytes: Long = sessions.maxFrameBytes,
    private val pingPeriodMs: Long = PING_PERIOD_MS,
    private val pingTimeoutMs: Long = PING_TIMEOUT_MS,
) {
    private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    /** The bound port (useful with port 0 in tests), or null when stopped. */
    @Volatile var boundPort: Int? = null
        private set

    /** Binds and starts serving. Throws [java.net.BindException] when the port is taken. */
    suspend fun start() {
        check(engine == null) { "already started" }
        val server = embeddedServer(CIO, port = config.port, host = config.host) {
            install(RejectBrowserOrigins)
            install(WebSockets) {
                maxFrameSize = maxFrameBytes
                masking = false
                pingPeriodMillis = pingPeriodMs
                timeoutMillis = pingTimeoutMs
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

        /** D5: how often the server pings, and how long a pong may take before the link is dead. */
        const val PING_PERIOD_MS = 20_000L
        const val PING_TIMEOUT_MS = 20_000L
        private const val STOP_GRACE_MS = 200L
        private const val STOP_TIMEOUT_MS = 2_000L
    }
}

/**
 * D1: browsers always send `Origin` on a WebSocket upgrade and native clients (OkHttp, URLSession)
 * never do, so any Origin means a web page is trying to reach the companion, e.g. guessing pairing
 * codes from a tab the user opened. Same rule as `isAllowedUpgradeOrigin` in desktop-companion/src/server.ts.
 */
fun isAllowedUpgradeOrigin(origin: String?): Boolean = origin.isNullOrEmpty()

/** Answers 403 to any request with a browser `Origin` ([isAllowedUpgradeOrigin]) before routing. */
private val RejectBrowserOrigins = createApplicationPlugin("RejectBrowserOrigins") {
    onCall { call ->
        if (!isAllowedUpgradeOrigin(call.request.headers[HttpHeaders.Origin])) call.respond(HttpStatusCode.Forbidden)
    }
}
