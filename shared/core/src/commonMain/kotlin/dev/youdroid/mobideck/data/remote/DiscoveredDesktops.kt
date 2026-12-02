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
 * Not thread-safe: callers confine it to one thread or lock around it.
 */
internal class DiscoveredDesktops {
    private val found = LinkedHashMap<String, DesktopEndpoint>()

    fun put(serviceName: String, endpoint: DesktopEndpoint) {
        found[serviceName] = endpoint
    }

    fun remove(serviceName: String) {
        found.remove(serviceName)
    }

    fun snapshot(): List<DesktopEndpoint> = found.values.sortedBy { it.name.lowercase() }
}
