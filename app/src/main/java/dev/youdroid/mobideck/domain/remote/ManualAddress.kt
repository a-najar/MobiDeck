package dev.youdroid.mobideck.domain.remote

const val DEFAULT_COMPANION_PORT = 7710
private const val MAX_PORT = 65_535
private val HOST_PATTERN = Regex("""^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$""")

/**
 * Parses what a user types into "Connect by address": `192.168.1.20`, `192.168.1.20:7710`,
 * or `my-mac.local`. Returns null when it isn't a plausible host[:port].
 */
fun parseManualAddress(input: String): DesktopEndpoint? {
    val trimmed = input.trim()
    if (trimmed.isEmpty() || trimmed.contains("://")) return null
    val host = trimmed.substringBefore(':')
    if (!HOST_PATTERN.matches(host)) return null
    val port = if (':' in trimmed) trimmed.substringAfter(':').toIntOrNull() ?: return null else DEFAULT_COMPANION_PORT
    if (port !in 1..MAX_PORT) return null
    return DesktopEndpoint(host = host, port = port, name = "$host:$port")
}
