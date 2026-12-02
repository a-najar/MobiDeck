package dev.youdroid.mobideck.data.remote

import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.callContext
import io.ktor.client.plugins.websocket.WebSocketCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.InternalAPI
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketExtension
import io.ktor.websocket.WebSocketSession
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString

/**
 * [deckHttpClient]'s bounded Ktor channels, over an engine shaped like Darwin's ([WireSession]):
 * one frame at a time is written to the "wire", which the test reads. While the wire is stalled, [DeckSocket.queueSize] must see every frame but
 * [DECK_HIDDEN_FRAMES] — the webcam frame dropper and the relay's receiver-queue limit rely on it.
 */
class KtorDeckSocketBackpressureTest {

    private val wire = Channel<Frame>(Channel.RENDEZVOUS)
    private val client = deckHttpClient(WireEngineFactory(wire))
    private val socket = KtorDeckSocketFactory(client).open("ws://wire.test/deck")

    @AfterTest
    fun tearDown() {
        socket.close(1000, null)
        client.close()
    }

    @Test
    fun `a stalled wire leaves at most DECK_HIDDEN_FRAMES frames out of queueSize`() = realTime {
        awaitOpen()
        repeat(FRAMES) { assertTrue(socket.send(ByteArray(FRAME_BYTES).toByteString())) }

        // Ktor takes frames until every layer is full; then the count settles.
        val visibleFloor = (FRAMES - DECK_HIDDEN_FRAMES).toLong() * FRAME_BYTES
        awaitStable { socket.queueSize() }
        assertTrue(socket.queueSize() >= visibleFloor, "queueSize ${socket.queueSize()} hides more than $DECK_HIDDEN_FRAMES frames")

        // The wire drains: every frame arrives, in order, and nothing is left counted.
        repeat(FRAMES) { assertEquals(FRAME_BYTES, (withTimeout(TIMEOUT_MS) { wire.receiveBinary() }).data.size) }
        awaitStable { socket.queueSize() }
        assertEquals(0L, socket.queueSize())
    }

    private suspend fun awaitOpen() = withTimeout(TIMEOUT_MS) {
        assertEquals(DeckSocketEvent.Open, socket.events.receive())
    }

    /** Polls [value] until it hasn't changed for a while (Ktor's coroutines run on real threads). */
    private suspend fun awaitStable(value: () -> Long) {
        var last = value()
        var stableFor = 0
        while (stableFor < STABLE_POLLS) {
            delay(POLL_MS)
            val now = value()
            stableFor = if (now == last) stableFor + 1 else 0
            last = now
        }
    }

    private fun realTime(block: suspend () -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private companion object {
        const val FRAMES = 8
        const val FRAME_BYTES = 1_000
        const val TIMEOUT_MS = 5_000L
        const val POLL_MS = 20L
        const val STABLE_POLLS = 10
    }
}

/** Skips pings: only the frames the test sent. */
private suspend fun ReceiveChannel<Frame>.receiveBinary(): Frame.Binary {
    while (true) {
        val frame = receive()
        if (frame is Frame.Binary) return frame
    }
}

private class WireEngineFactory(private val wire: Channel<Frame>) : HttpClientEngineFactory<HttpClientEngineConfig> {
    override fun create(block: HttpClientEngineConfig.() -> Unit) = WireEngine(wire, HttpClientEngineConfig().apply(block))
}

/** Answers every request with a [WireSession]: the 101 a WebSocket server would send. */
private class WireEngine(private val wire: Channel<Frame>, override val config: HttpClientEngineConfig) : HttpClientEngineBase("wire") {
    override val supportedCapabilities: Set<HttpClientEngineCapability<*>> = setOf(WebSocketCapability)

    @InternalAPI
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val context = callContext()
        return HttpResponseData(
            HttpStatusCode.SwitchingProtocols,
            GMTDate(),
            Headers.Empty,
            HttpProtocolVersion.HTTP_1_1,
            WireSession(context, wire),
            context,
        )
    }
}

/**
 * The engine's raw session, shaped like `DarwinWebsocketSession`: an outgoing channel sized by the
 * plugin's config ([DECK_OUTGOING_FRAMES]) and one writer that takes a frame and holds it until the
 * write completes — here, until the test reads it from the [wire].
 */
private class WireSession(override val coroutineContext: CoroutineContext, wire: Channel<Frame>) : WebSocketSession {
    override var masking: Boolean = false
    override var maxFrameSize: Long = Long.MAX_VALUE
    override val incoming: ReceiveChannel<Frame> = Channel()
    private val pending = Channel<Frame>(DECK_OUTGOING_FRAMES)
    override val outgoing: SendChannel<Frame> = pending
    override val extensions: List<WebSocketExtension<*>> = emptyList()

    init {
        launch { for (frame in pending) wire.send(frame) }
    }

    override suspend fun flush() = Unit

    @Deprecated("Use cancel() instead.", level = DeprecationLevel.ERROR)
    override fun terminate() = Unit
}
