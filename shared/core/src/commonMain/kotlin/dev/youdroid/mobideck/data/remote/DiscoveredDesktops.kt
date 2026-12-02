package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.DesktopEndpoint

/** The mDNS / Bonjour service type every companion advertises (protocol/PROTOCOL.md). */
internal const val MOBIDECK_SERVICE_TYPE = "_mobideck._tcp"

/**
 * A resolved `_mobideck._tcp` service as an endpoint. The companion's TXT record may carry a
 * display `name` and its stable server `id`; blank values count as absent.
 */
internal fun discoveredEndpoint(serviceName: String, host: String, port: Int, txt: Map<String, String>): DesktopEndpoint {
    fun value(key: String): String? = txt[key]?.takeIf { it.isNotBlank() }
    return DesktopEndpoint(host = host, port = port, name = value("name") ?: serviceName, serverId = value("id"))
}

/**
 * The services seen so far, keyed by service name, listed alphabetically for the picker.
 *
 * One computer is listed once even when several instance names point at it: a companion that was
 * killed without its goodbye packets comes back as "Name (2)" while "Name" is still cached on the
 * network (PTR records live for hours), and both resolve to the same computer. Entries are merged
 * by TXT `id` (or by address when there is none); the most recently resolved one wins.
 *
 * Not thread-safe: callers confine it to one thread or lock around it.
 */
internal class DiscoveredDesktops {
    /** Insertion order = resolution order, so the last entry of a computer is its newest. */
    private val found = LinkedHashMap<String, DesktopEndpoint>()

    fun put(serviceName: String, endpoint: DesktopEndpoint) {
        found.remove(serviceName)
        found[serviceName] = endpoint
    }

    fun remove(serviceName: String) {
        found.remove(serviceName)
    }

    fun snapshot(): List<DesktopEndpoint> = found.values
        .reversed()
        .distinctBy { it.serverId ?: it.address }
        .sortedBy { it.name.lowercase() }
}
