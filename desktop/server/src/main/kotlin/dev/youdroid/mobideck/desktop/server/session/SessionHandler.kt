package dev.youdroid.mobideck.desktop.server.session

import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.close

/**
 * Handles one WebSocket connection on path `/` from accept to close: handshake (`hello` / `pair`
 * within 10 s), authenticated traffic, rate limits, feature gating. Reference:
 * desktop-companion/src/server.ts. Implemented by the SERVER-CORE agent.
 */
fun interface SessionHandler {
    suspend fun handle(socket: DefaultWebSocketServerSession)
}

/** Phase-1 placeholder until the session layer lands: refuses politely (1013 Try Again Later). */
object NotReadySessionHandler : SessionHandler {
    override suspend fun handle(socket: DefaultWebSocketServerSession) {
        socket.close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "MobiDeck server is starting"))
    }
}
