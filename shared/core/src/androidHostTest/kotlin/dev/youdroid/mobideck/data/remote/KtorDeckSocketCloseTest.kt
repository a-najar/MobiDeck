package dev.youdroid.mobideck.data.remote

import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** The [DeckSocket] contract on the Ktor transport: events end with exactly one Closed or Failed. */
class KtorDeckSocketCloseTest {

    @Test
    fun `close while still dialling ends the events with exactly one Failed`() = runBlocking {
        // Accepts the TCP connection but never answers the upgrade, so the socket stays dialling.
        ServerSocket(0).use { silent ->
            val client = deckHttpClient(io.ktor.client.engine.okhttp.OkHttp)
            try {
                val socket = KtorDeckSocketFactory(client).open("ws://127.0.0.1:${silent.localPort}/")
                socket.close(1000, null)

                val events = withTimeout(5_000) {
                    buildList { for (event in socket.events) add(event) }
                }
                assertEquals(listOf<DeckSocketEvent>(DeckSocketEvent.Failed), events)
            } finally {
                client.close()
            }
        }
    }
}
