package dev.youdroid.mobideck.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.pingInterval
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.ChannelOverflow
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString
import okio.ByteString.Companion.toByteString
import okio.utf8Size

/**
 * [DeckSocketFactory] over any Ktor engine: Darwin on iOS, OkHttp on the desktop JVM (and in the
 * JVM tests). [client] must have the [WebSockets] plugin — [deckHttpClient] builds one.
 *
 * [DeckSocket.queueSize] counts bytes not yet taken by the Ktor session. [deckHttpClient] makes
 * every Ktor outgoing channel a rendezvous ([DECK_OUTGOING_FRAMES] = 0), so a frame is taken only
 * when the layer below is ready for it. With the Darwin engine at most [DECK_HIDDEN_FRAMES] frames
 * are then out of that count: one held by Ktor's outgoing processor while it waits for the engine,
 * and one being written by `NSURLSessionWebSocketTask.sendMessage` (Darwin waits for each write to
 * complete before taking the next). Ktor's OkHttp engine still hands frames to OkHttp's unbounded
 * queue, which is why Android uses `OkHttpDeckSocketFactory` and its exact queue size.
 */
class KtorDeckSocketFactory(
    private val client: HttpClient,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    private val closeTimeoutMs: Long = DEFAULT_CLOSE_TIMEOUT_MS,
) : DeckSocketFactory {

    override fun open(url: String): DeckSocket = KtorDeckSocket(client, url, dispatcher, connectTimeoutMs, closeTimeoutMs)

    companion object {
        /** Same as the Android app's OkHttp connect timeout: an unreachable desktop fails fast. */
        const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000L

        /** How long a closing socket may wait for the desktop's close frame before it is dropped. */
        const val DEFAULT_CLOSE_TIMEOUT_MS = 5_000L
    }
}

/** Interval between WebSocket pings; liveness of the long-lived socket comes from these. */
const val DECK_PING_INTERVAL_MS = 10_000L

/**
 * Buffer of each Ktor WebSocket outgoing channel: none (rendezvous). Ktor's default is unlimited: a
 * session then takes every frame at once and [DeckSocket.queueSize] reads 0 while megabytes wait
 * below it, so the webcam frame dropper and the relay's receiver-queue limit (`RelayRouter`) never
 * see a slow socket. Every frame of buffer here would add one frame per Ktor layer to the backlog
 * that [DeckSocket.queueSize] can't see.
 */
const val DECK_OUTGOING_FRAMES = 0

/**
 * Frames a Darwin-engine socket can have accepted that [DeckSocket.queueSize] no longer counts
 * (see [KtorDeckSocketFactory]); PROTOCOL.md's webcam backpressure allows "about two".
 */
const val DECK_HIDDEN_FRAMES = 2

/**
 * An [HttpClient] for [KtorDeckSocketFactory] on [engine], pinging every [DECK_PING_INTERVAL_MS],
 * with bounded outgoing frame channels so a slow socket shows up in [DeckSocket.queueSize].
 */
fun <T : io.ktor.client.engine.HttpClientEngineConfig> deckHttpClient(
    engine: HttpClientEngineFactory<T>,
    configure: HttpClientConfig<T>.() -> Unit = {},
): HttpClient = HttpClient(engine) {
    install(WebSockets) {
        pingInterval = DECK_PING_INTERVAL_MS.milliseconds
        channels { outgoing = bounded(DECK_OUTGOING_FRAMES, ChannelOverflow.SUSPEND) }
    }
    configure()
}

internal class KtorDeckSocket(
    private val client: HttpClient,
    private val url: String,
    dispatcher: CoroutineDispatcher,
    private val connectTimeoutMs: Long,
    private val closeTimeoutMs: Long,
) : DeckSocket {

    private val mutableEvents = Channel<DeckSocketEvent>(Channel.UNLIMITED)
    override val events: ReceiveChannel<DeckSocketEvent> = mutableEvents

    /** Everything [send] accepted, in call order; drained by one writer coroutine. */
    private val outgoing = Channel<Outgoing>(Channel.UNLIMITED)
    private val queuedBytes = AtomicLong(0L)
    private val closeRequested = AtomicBoolean(false)

    /** [DeckSocket.events] ends with exactly one Closed or Failed; this guards the "exactly". */
    private val terminalSent = AtomicBoolean(false)

    private val job = Job()
    private val scope = CoroutineScope(job + dispatcher)

    @Volatile private var session: DefaultClientWebSocketSession? = null

    private class Outgoing(val frame: Frame, val size: Long)

    init {
        scope.launch { run() }
    }

    override fun send(text: String): Boolean = enqueue(Frame.Text(text), text.utf8Size())

    override fun send(bytes: ByteString): Boolean = enqueue(Frame.Binary(true, bytes.toByteArray()), bytes.size.toLong())

    override fun queueSize(): Long = queuedBytes.load()

    override fun close(code: Int, reason: String?) {
        if (!closeRequested.compareAndSet(expectedValue = false, newValue = true)) return
        // The close frame goes out after everything already queued, as OkHttp does.
        outgoing.trySend(Outgoing(Frame.Close(CloseReason(code.toShort(), reason.orEmpty())), 0L))
        outgoing.close()
        if (session == null) {
            terminate() // still dialling: nothing to close gracefully; reports Failed, as OkHttp does
        } else {
            scope.launch {
                delay(closeTimeoutMs)
                terminate()
            }
        }
    }

    private fun enqueue(frame: Frame, size: Long): Boolean {
        if (closeRequested.load()) return false
        if (queuedBytes.addAndFetch(size) > DeckSocketLimits.MAX_QUEUE_BYTES) {
            queuedBytes.addAndFetch(-size)
            close(CLOSE_GOING_AWAY, null) // OkHttp's behaviour on overflow
            return false
        }
        if (outgoing.trySend(Outgoing(frame, size)).isSuccess) return true
        queuedBytes.addAndFetch(-size)
        return false
    }

    private suspend fun run() {
        val opened = try {
            withTimeoutOrNull(connectTimeoutMs) { client.webSocketSession(url) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (opened == null) {
            finish(DeckSocketEvent.Failed)
            return
        }
        session = opened
        if (closeRequested.load()) {
            // close() came while dialling and already terminated us; just let the desktop know.
            opened.cancel()
            return
        }
        mutableEvents.trySend(DeckSocketEvent.Open)
        val writer = scope.launch { writeAll(opened) }
        val last = readAll(opened)
        finish(last)
        withTimeoutOrNull(closeTimeoutMs) { writer.join() }
        terminate()
    }

    private suspend fun writeAll(session: DefaultClientWebSocketSession) {
        try {
            for (item in outgoing) {
                session.send(item.frame)
                queuedBytes.addAndFetch(-item.size)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The reader sees the same failure and reports it.
        }
    }

    private suspend fun readAll(session: DefaultClientWebSocketSession): DeckSocketEvent = try {
        for (frame in session.incoming) {
            when (frame) {
                is Frame.Text -> mutableEvents.trySend(DeckSocketEvent.Text(frame.readText()))
                is Frame.Binary -> mutableEvents.trySend(DeckSocketEvent.Binary(frame.data.toByteString()))
                else -> Unit // ping/pong/close are handled by the engine
            }
        }
        // Incoming ended without an error: the desktop closed the socket (with or without a code).
        val reason = withTimeoutOrNull(closeTimeoutMs) { session.closeReason.await() }
        DeckSocketEvent.Closed(reason?.code?.toInt() ?: DeckSocketLimits.NO_STATUS_CODE)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        DeckSocketEvent.Failed
    }

    private fun finish(last: DeckSocketEvent) {
        if (terminalSent.compareAndSet(expectedValue = false, newValue = true)) mutableEvents.trySend(last)
        mutableEvents.close()
    }

    /** Tears everything down; a socket that never reported how it ended reports [DeckSocketEvent.Failed]. */
    private fun terminate() {
        finish(DeckSocketEvent.Failed)
        outgoing.cancel()
        queuedBytes.store(0L)
        session?.cancel()
        job.cancel()
    }

    private companion object {
        const val CLOSE_GOING_AWAY = 1001
    }
}
