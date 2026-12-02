package dev.youdroid.mobideck.desktop.server.discovery

import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.StandardSocketOptions

/**
 * Which `_mobideck._tcp` instance names are already announced on the LAN. JmDNS ignores every
 * packet from its own address, so on its own it never notices a second companion on the same
 * computer (the Electron build during the beta, or a quick restart's cached announcement); this
 * asks the network first, so the reference's "try `Name (2)`, `Name (3)`…" rule applies to those
 * too. JmDNS still renames on conflicts with other hosts while probing.
 */
fun interface InstanceNameProbe {
    /** Instance names (first DNS label) currently announced for our service type. Empty on any failure. */
    fun takenNames(address: InetAddress): Set<String>
}

/**
 * Asks from the mDNS port (shared with the OS responder, as JmDNS does) and collects the answers
 * for [listenMs]. The question goes out [QUERIES] times — the first one asking for unicast
 * replies (QU) — because responders answer a record at most once per second on multicast, so a
 * single query right after another host's announcement can go unanswered.
 */
class MulticastInstanceNameProbe(private val listenMs: Int = DEFAULT_LISTEN_MS) : InstanceNameProbe {
    override fun takenNames(address: InetAddress): Set<String> = try {
        MulticastSocket(null).use { socket ->
            socket.reuseAddress = true
            // macOS's mDNSResponder holds 5353 with SO_REUSEPORT; without it the bind fails.
            if (StandardSocketOptions.SO_REUSEPORT in socket.supportedOptions()) socket.setOption(StandardSocketOptions.SO_REUSEPORT, true)
            socket.bind(InetSocketAddress(MDNS_PORT))
            val networkInterface = NetworkInterface.getByInetAddress(address)
            socket.joinGroup(InetSocketAddress(MDNS_GROUP, MDNS_PORT), networkInterface)
            networkInterface?.let { socket.networkInterface = it }
            collect(socket)
        }
    } catch (_: IOException) {
        emptySet()
    }

    private fun collect(socket: MulticastSocket): Set<String> {
        val names = mutableSetOf<String>()
        val startedAt = System.nanoTime()
        val buffer = ByteArray(MAX_PACKET)
        val spacingMs = listenMs.toLong() / (QUERIES + 1)
        var sent = 0
        while (true) {
            val elapsedMs = (System.nanoTime() - startedAt) / NANOS_PER_MS
            if (elapsedMs >= listenMs) break
            if (sent < QUERIES && elapsedMs >= sent * spacingMs) {
                val query = MdnsQuery.ptrQuery(DiscoveryRules.SERVICE_TYPE, unicastResponse = sent == 0)
                socket.send(DatagramPacket(query, query.size, InetSocketAddress(MDNS_GROUP, MDNS_PORT)))
                sent++
            }
            val wakeAtMs = if (sent < QUERIES) sent * spacingMs else listenMs.toLong()
            socket.soTimeout = (wakeAtMs - elapsedMs).toInt().coerceAtLeast(1)
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            }
            names += MdnsAnswers.instanceNames(buffer.copyOf(packet.length), DiscoveryRules.SERVICE_TYPE)
        }
        return names
    }

    private companion object {
        val MDNS_GROUP: InetAddress = InetAddress.getByName("224.0.0.251")
        const val MDNS_PORT = 5353
        const val MAX_PACKET = 9000
        const val NANOS_PER_MS = 1_000_000L
        const val DEFAULT_LISTEN_MS = 2_000
        const val QUERIES = 3
    }
}

/** DNS response parsing for [InstanceNameProbe]. PURE; malformed packets yield nothing. */
object MdnsAnswers {
    private const val HEADER = 12
    private const val TYPE_PTR = 12
    private const val POINTER = 0xc0
    private const val MAX_JUMPS = 32
    private const val RR_FIXED = 10 // type, class, ttl, rdlength

    /** First labels of the live PTR answers for [serviceType] in [packet] (goodbyes, TTL 0, excluded). */
    fun instanceNames(packet: ByteArray, serviceType: String): Set<String> = try {
        parse(packet, serviceType.trimEnd('.').lowercase())
    } catch (_: IndexOutOfBoundsException) {
        emptySet()
    } catch (_: IllegalArgumentException) {
        emptySet()
    }

    private fun parse(packet: ByteArray, serviceType: String): Set<String> {
        if (packet.size < HEADER || (packet.u8(2) and 0x80) == 0) return emptySet() // not a response
        val questions = packet.u16(4)
        val records = packet.u16(6) + packet.u16(8) + packet.u16(10)
        var offset = HEADER
        repeat(questions) { offset = readName(packet, offset).second + 4 }
        val names = mutableSetOf<String>()
        repeat(records) {
            val (owner, afterName) = readName(packet, offset)
            val type = packet.u16(afterName)
            val ttl = packet.u32(afterName + 4)
            val rdLength = packet.u16(afterName + 8)
            val rdata = afterName + RR_FIXED
            if (type == TYPE_PTR && ttl > 0 && owner.joinToString(".").lowercase() == serviceType) {
                readName(packet, rdata).first.firstOrNull()?.let(names::add)
            }
            offset = rdata + rdLength
        }
        return names
    }

    /** The labels of the name at [start] (following compression pointers) and the offset after it. */
    private fun readName(packet: ByteArray, start: Int): Pair<List<String>, Int> {
        val labels = mutableListOf<String>()
        var offset = start
        var end = -1
        var jumps = 0
        while (true) {
            val length = packet.u8(offset)
            when {
                length == 0 -> return labels to (if (end >= 0) end else offset + 1)
                length and POINTER == POINTER -> {
                    require(++jumps <= MAX_JUMPS) { "compression loop" }
                    if (end < 0) end = offset + 2
                    offset = ((length and 0x3f) shl 8) or packet.u8(offset + 1)
                }
                else -> {
                    labels += packet.decodeToString(offset + 1, offset + 1 + length)
                    offset += 1 + length
                }
            }
        }
    }

    private fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xff

    private fun ByteArray.u16(at: Int): Int = (u8(at) shl 8) or u8(at + 1)

    private fun ByteArray.u32(at: Int): Long = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
}
