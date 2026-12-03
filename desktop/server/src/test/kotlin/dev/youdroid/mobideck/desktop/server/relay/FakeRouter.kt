package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.protocol.relay.Mdx1
import dev.youdroid.mobideck.protocol.relay.Mdx1Decode
import dev.youdroid.mobideck.protocol.relay.RelayWire
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A fake phone that routes v1.6 relay traffic between computers (desktop-companion/src/testing/
 * fake-router.ts), as the plan describes the phone's role: it connects to every computer as a client
 * (with `relay` in its features), sends each one `peers`, forwards offers (replacing `to` with
 * `from`), routes the other xfer messages by transfer id, forwards MDX1 frames unchanged, and after
 * a reconnect re-sends the offer of each unfinished transfer to its receiver. Test-only.
 */
class FakeRouter {
    class Computer(val port: Int) {
        var serverId = ""
        var serverName = ""
        var token = ""
        @Volatile var session: DefaultClientWebSocketSession? = null

        /** Everything non-relay the computer sent (welcome, layout, pressResult, ...). */
        val inbox: MutableList<JsonObject> = Collections.synchronizedList(mutableListOf())
    }

    private class Route(val sender: String, val receiver: String, val offer: JsonObject)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    val computers = LinkedHashMap<String, Computer>()
    private val routes = LinkedHashMap<String, Route>()

    /** Every relay message the router saw, in order: from serverId to message. */
    val log: MutableList<Pair<String, JsonObject>> = Collections.synchronizedList(mutableListOf())

    @Volatile var forwardedBytes = 0L

    /** Called after each forwarded MDX1 frame (e.g. to kill the router mid-transfer). */
    @Volatile var onChunk: (suspend (Long) -> Unit)? = null

    fun types(): List<String> = synchronized(log) { log.map { it.second["type"]!!.jsonPrimitive.content } }

    /** Pairs with a computer (code) and keeps its token for reconnects. */
    suspend fun pair(port: Int, code: String): Computer {
        val computer = Computer(port)
        open(computer, """{"type":"pair","v":1,"deviceId":"$PHONE_ID","deviceName":"Router phone","code":"$code","features":["relay","keyState"]}""")
        val welcome = next(computer, "welcome")
        check(welcome["features"]!!.jsonArray.any { it.jsonPrimitive.content == RelayWire.FEATURE }) { "the computer does not advertise relay" }
        computer.serverId = welcome["serverId"]!!.jsonPrimitive.content
        computer.serverName = welcome["serverName"]!!.jsonPrimitive.content
        computer.token = welcome["token"]!!.jsonPrimitive.content
        lock.withLock { computers[computer.serverId] = computer }
        return computer
    }

    private suspend fun open(computer: Computer, first: String) {
        val session = RelayWsClient.http.webSocketSession(host = "127.0.0.1", port = computer.port, path = "/")
        computer.session = session
        scope.launch {
            try {
                for (frame in session.incoming) {
                    if (computer.session !== session) break
                    when (frame) {
                        is Frame.Text -> onText(computer, Json.parseToJsonElement(frame.readText()).jsonObject)
                        is Frame.Binary -> onBinary(computer, frame.data)
                        else -> Unit
                    }
                }
            } catch (_: Exception) {
                // the connection went away
            }
        }
        session.send(Frame.Text(first))
    }

    /** Sends every computer the list of the others. */
    suspend fun sendPeers() {
        val all = lock.withLock { computers.values.toList() }
        for (c in all) {
            val peers = all.filter { it !== c && it.session != null }.map {
                buildJsonObject {
                    put("id", it.serverId)
                    put("name", it.serverName)
                }
            }
            sendTo(c.serverId, JsonObject(mapOf("type" to JsonPrimitive("peers"), "peers" to JsonArray(peers))))
        }
    }

    suspend fun sendTo(serverId: String, message: JsonObject) {
        val session = computers[serverId]?.session ?: return
        runCatching { session.send(Frame.Text(message.toString())) }
    }

    /** The phone drops every connection at once (the app was killed, Wi-Fi went away...). */
    suspend fun kill() {
        for (c in computers.values) {
            val session = c.session ?: continue
            c.session = null
            runCatching { session.close(CloseReason(CloseReason.Codes.GOING_AWAY, "gone")) }
        }
    }

    /** Reconnects with the stored tokens, re-sends peers, then re-offers unfinished transfers. */
    suspend fun reconnect() {
        for (c in computers.values) {
            c.inbox.clear()
            open(c, """{"type":"hello","v":1,"deviceId":"$PHONE_ID","deviceName":"Router phone","token":"${c.token}","features":["relay","keyState"]}""")
            next(c, "welcome")
        }
        sendPeers()
        val pending = lock.withLock { routes.values.toList() }
        for (route in pending) sendTo(route.receiver, route.offer)
    }

    /** The next non-relay message from a computer matching [type] (e.g. pressResult). */
    suspend fun next(computer: Computer, type: String, timeoutMs: Long = 5_000): JsonObject {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            synchronized(computer.inbox) {
                val index = computer.inbox.indexOfFirst { it["type"]?.jsonPrimitive?.content == type }
                if (index >= 0) return computer.inbox.removeAt(index)
            }
            if (System.currentTimeMillis() > deadline) throw AssertionError("timed out waiting for $type")
            delay(5)
        }
    }

    suspend fun next(serverId: String, type: String): JsonObject = next(computers.getValue(serverId), type)

    fun close() = runBlocking {
        kill()
        scope.cancel()
    }

    private suspend fun onText(from: Computer, message: JsonObject) {
        val type = message["type"]!!.jsonPrimitive.content
        if (!type.startsWith("xfer")) {
            from.inbox += message
            return
        }
        log += from.serverId to message
        val id = message["id"]!!.jsonPrimitive.content
        if (type == "xferOffer") {
            val to = message["to"]!!.jsonPrimitive.content
            if (computers[to]?.session == null) {
                return sendTo(from.serverId, Json.parseToJsonElement("""{"type":"xferCancel","id":"$id","reason":"PEER_GONE"}""").jsonObject)
            }
            val sender = buildJsonObject {
                put("id", from.serverId)
                put("name", from.serverName)
            }
            val offer = JsonObject(message.filterKeys { it != "to" } + ("from" to sender))
            lock.withLock { routes[id] = Route(from.serverId, to, offer) }
            return sendTo(to, offer)
        }
        val route = lock.withLock { routes[id] } ?: return
        sendTo(if (from.serverId == route.sender) route.receiver else route.sender, message)
        if (type == "xferDone" || type == "xferCancel") lock.withLock { routes.remove(id) }
    }

    private suspend fun onBinary(from: Computer, frame: ByteArray) {
        val header = (Mdx1.decode(frame) as? Mdx1Decode.Ok)?.header ?: return
        val route = lock.withLock { routes[header.transferId] } ?: return
        if (route.sender != from.serverId) return
        val session = computers[route.receiver]?.session ?: return
        runCatching { session.send(Frame.Binary(true, frame)) }.onFailure { return }
        forwardedBytes += frame.size - RelayWire.HEADER_BYTES
        onChunk?.invoke(forwardedBytes)
    }

    companion object {
        const val PHONE_ID = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    }
}
