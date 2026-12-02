package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.ClientFeatures
import dev.youdroid.mobideck.domain.remote.ConnectionFailure
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.PairingProblem
import dev.youdroid.mobideck.domain.remote.RelayFrame
import dev.youdroid.mobideck.testing.InMemoryKeyImageCache
import dev.youdroid.mobideck.testing.InMemoryPairingStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString

/**
 * The session state machine (handshake, rejection, reconnect back-off) over a scripted
 * [DeckSocket], on every target — the JVM suites cover the same flows over real sockets.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WebSocketDeckRemoteSessionTest {

    private val store = InMemoryPairingStore()
    private val sockets = ScriptedSockets()
    private val desktop = DesktopEndpoint("10.0.0.5", 7710, "Test Mac")

    private fun TestScope.newRemote(clientFeatures: List<String> = ClientFeatures.ALL) = WebSocketDeckRemote(
        sockets = sockets,
        store = store,
        deviceName = "Test",
        scope = backgroundScope,
        imageCache = InMemoryKeyImageCache(),
        ioDispatcher = StandardTestDispatcher(testScheduler),
        clientFeatures = clientFeatures,
    )

    @Test
    fun `without a token it asks for pairing and never dials`() = runTest {
        val remote = newRemote()
        remote.connect(desktop)
        runCurrent()

        assertEquals(ConnectionState.NeedsPairing(desktop, null), remote.state.value)
        assertTrue(sockets.opened.isEmpty())
    }

    @Test
    fun `pairing sends the code and stores the issued token`() = runTest {
        val remote = newRemote()
        remote.connect(desktop)
        runCurrent()
        remote.pair("123456")
        runCurrent()

        val socket = sockets.opened.single()
        assertEquals("ws://10.0.0.5:7710/", socket.url)
        socket.peerOpens()
        runCurrent()
        val auth = socket.sentJson().single()
        assertEquals("pair", auth.field("type"))
        assertEquals("123456", auth.field("code"))

        socket.peerSends(WELCOME_WITH_TOKEN, LAYOUT)
        runCurrent()

        val connected = assertIs<ConnectionState.Connected>(remote.state.value)
        assertEquals("Fake Companion", connected.serverName)
        assertEquals("srv-1", connected.endpoint.serverId)
        assertEquals("tok-abc", store.tokenFor(desktop))
    }

    @Test
    fun `pair and hello announce the client features the platform supports`() = runTest {
        val limited = ClientFeatures.ALL - ClientFeatures.CAMERA - ClientFeatures.RELAY
        val remote = newRemote(clientFeatures = limited)
        remote.connect(desktop)
        runCurrent()
        remote.pair("123456")
        runCurrent()
        val socket = sockets.opened.single()
        socket.peerOpens()
        runCurrent()

        val announced = socket.sentJson().single()["features"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(limited, announced)
    }

    @Test
    fun `a phone that does not list relay sends no relay traffic even to a relay desktop`() = runTest {
        val socket = connectedTo(clientFeatures = ClientFeatures.ALL - ClientFeatures.RELAY)
        val remote = lastRemote!!
        val sentBefore = socket.sent.size

        assertFalse(remote.relay.sendRelayText("""{"type":"peers","peers":[]}"""))
        assertFalse(remote.relay.sendRelayFrame(BytesFrame(byteArrayOf(0x4D, 0x44, 0x58, 0x31))))
        assertEquals(sentBefore, socket.sent.size)
        assertEquals(0, socket.binarySent)
    }

    @Test
    fun `a phone that lists relay relays to a relay desktop`() = runTest {
        val socket = connectedTo(clientFeatures = ClientFeatures.ALL)
        val remote = lastRemote!!

        assertTrue(remote.relay.sendRelayText("""{"type":"peers","peers":[]}"""))
        assertTrue(remote.relay.sendRelayFrame(BytesFrame(byteArrayOf(0x4D, 0x44, 0x58, 0x31))))
        assertEquals(1, socket.binarySent)
    }

    private var lastRemote: WebSocketDeckRemote? = null

    /** Connects with a stored token to a desktop that advertises `relay`. */
    private fun TestScope.connectedTo(clientFeatures: List<String>): ScriptedSocket {
        store.saveToken(desktop, "srv-1", "tok-abc")
        val remote = newRemote(clientFeatures).also { lastRemote = it }
        remote.connect(desktop)
        runCurrent()
        val socket = sockets.opened.single()
        socket.peerOpens()
        runCurrent()
        socket.peerSends(WELCOME_WITH_RELAY, LAYOUT)
        runCurrent()
        assertIs<ConnectionState.Connected>(remote.state.value)
        return socket
    }

    private class BytesFrame(private val bytes: ByteArray) : RelayFrame {
        override val size: Int get() = bytes.size
        override fun get(index: Int): Byte = bytes[index]
    }

    @Test
    fun `a dropped link reconnects with the token after the back-off delay`() = runTest {
        store.saveToken(desktop, "srv-1", "tok-abc")
        val remote = newRemote()
        remote.connect(desktop)
        runCurrent()
        sockets.opened.single().apply {
            peerOpens()
            peerSends(WELCOME, LAYOUT)
            runCurrent()
            peerCloses(1001)
        }
        runCurrent()

        advanceTimeBy(WebSocketDeckRemote.DEFAULT_RECONNECT_DELAYS_MS.first() - 1)
        assertEquals(1, sockets.opened.size) // still backing off

        advanceTimeBy(2)
        assertEquals(1, assertIs<ConnectionState.Reconnecting>(remote.state.value).attempt)
        val second = sockets.opened[1]
        second.peerOpens()
        runCurrent()
        assertEquals("hello", second.sentJson().single().field("type"))
        assertEquals("tok-abc", second.sentJson().single().field("token"))
        second.peerSends(WELCOME, LAYOUT)
        runCurrent()
        assertIs<ConnectionState.Connected>(remote.state.value)
    }

    @Test
    fun `a revoked token is forgotten and pairing is requested again`() = runTest {
        store.saveToken(desktop, "srv-1", "stale")
        val remote = newRemote()
        remote.connect(desktop)
        runCurrent()
        sockets.opened.single().apply {
            peerOpens()
            runCurrent()
            peerSends("""{"type":"error","code":"PAIRING_REQUIRED","message":"no"}""")
            peerCloses(4003)
        }
        runCurrent()

        assertEquals(ConnectionState.NeedsPairing(desktop, PairingProblem.PairingRevoked), remote.state.value)
        assertNull(store.tokenFor(desktop))
        assertEquals(1000, sockets.opened.single().closedWith)
    }

    @Test
    fun `a desktop that never answered is reported unreachable without retrying`() = runTest {
        store.saveToken(desktop, "srv-1", "tok-abc")
        val remote = newRemote()
        remote.connect(desktop)
        runCurrent()
        sockets.opened.single().peerFails()
        runCurrent()
        advanceTimeBy(60_000)

        assertEquals(ConnectionState.Failed(desktop, ConnectionFailure.Unreachable), remote.state.value)
        assertEquals(1, sockets.opened.size)
    }

    @Test
    fun `an IPv6 literal gets brackets in the URL`() {
        assertEquals("ws://[fe80::1]:7710/", DesktopEndpoint("fe80::1", 7710, "v6").webSocketUrl())
        assertEquals("ws://[fe80::1]:7710/", DesktopEndpoint("[fe80::1]", 7710, "v6").webSocketUrl())
    }

    private fun Map<String, kotlinx.serialization.json.JsonElement>.field(name: String) = this[name]?.jsonPrimitive?.content

    private class ScriptedSockets : DeckSocketFactory {
        val opened = mutableListOf<ScriptedSocket>()
        override fun open(url: String): DeckSocket = ScriptedSocket(url).also { opened += it }
    }

    /** One socket whose desktop end the test drives; records what the phone sends. */
    private class ScriptedSocket(val url: String) : DeckSocket {
        private val channel = Channel<DeckSocketEvent>(Channel.UNLIMITED)
        override val events = channel
        val sent = mutableListOf<String>()
        var closedWith: Int? = null

        fun sentJson() = sent.map { Json.parseToJsonElement(it).jsonObject }

        fun peerOpens() {
            channel.trySend(DeckSocketEvent.Open)
        }

        fun peerSends(vararg texts: String) = texts.forEach { channel.trySend(DeckSocketEvent.Text(it)) }

        fun peerCloses(code: Int) {
            channel.trySend(DeckSocketEvent.Closed(code))
            channel.close()
        }

        fun peerFails() {
            channel.trySend(DeckSocketEvent.Failed)
            channel.close()
        }

        override fun send(text: String): Boolean {
            if (closedWith != null) return false
            sent += text
            return true
        }

        var binarySent = 0

        override fun send(bytes: ByteString): Boolean {
            if (closedWith != null) return false
            binarySent++
            return true
        }

        override fun queueSize(): Long = 0L

        override fun close(code: Int, reason: String?) {
            if (closedWith == null) closedWith = code
            channel.close()
        }
    }

    private companion object {
        const val WELCOME = """{"type":"welcome","v":1,"serverId":"srv-1","serverName":"Fake Companion"}"""
        const val WELCOME_WITH_TOKEN = """{"type":"welcome","v":1,"serverId":"srv-1","serverName":"Fake Companion","token":"tok-abc"}"""
        const val WELCOME_WITH_RELAY = """{"type":"welcome","v":1,"serverId":"srv-1","serverName":"Fake Companion","features":["relay"]}"""
        const val LAYOUT = """{"type":"layout","profile":{"name":"P","columns":2,"rows":1,"pages":[{"id":"main","name":"Main","keys":[{"id":"mute","slot":0,"label":"Mute"}]}]}}"""
    }
}
