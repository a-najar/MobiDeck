// The small HTTP/1.1 surface of the loopback MJPEG server (mjpeg-server.ts): request-head parsing,
// plain responses, the DNS-rebinding Host guard and the OBS page. Loopback only, a handful of
// clients (OBS, a browser, curl), so a minimal parser is enough: one request per connection.
package dev.youdroid.mobideck.desktop.server.camera

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64

/** Paths, limits and timings of the OBS stream (mjpeg-server.ts constants). */
object MjpegHttp {
    const val STREAM_PATH = "/webcam.mjpg"
    const val PAGE_PATH = "/webcam"
    const val BOUNDARY = "mobideckframe"
    const val MAX_STREAM_VIEWERS = 4

    /** A frame older than this counts as "no video" and the placeholder is shown instead. */
    const val STALE_FRAME_MS = 1_500L

    /** How often a viewer without fresh video gets the placeholder again. */
    const val PLACEHOLDER_INTERVAL_MS = 1_000L

    /** How often the placeholder check runs (`Math.min(PLACEHOLDER_INTERVAL_MS, 250)`). */
    const val PLACEHOLDER_TICK_MS = 250L

    /** Once a viewer's queue holds more than this, its frames are dropped until it drains. */
    const val MAX_QUEUED_VIEWER_BYTES = 1024L * 1024

    /** The request line + headers may not exceed this (anything larger: the connection is dropped). */
    const val MAX_REQUEST_HEAD_BYTES = 16 * 1024

    /** A client must send its whole request head within this time (a total deadline, like Node's `headersTimeout`). */
    const val REQUEST_HEAD_TIMEOUT_MS = 10_000

    /** At most this many connections may be waiting for their request head; more are closed at once. */
    const val MAX_PENDING_HEADS = 8
}

/** Host header values that can only come from this machine (DNS-rebinding guard). */
fun isLoopbackHost(host: String?, port: Int): Boolean {
    val value = host?.trim()?.lowercase() ?: return false
    return listOf(CameraPorts.LOOPBACK_HOST, "localhost").any { value == it || value == "$it:$port" }
}

/**
 * A request a browser marks as coming from another site: `Sec-Fetch-Site` `cross-site` / `same-site`,
 * or an `Origin` other than this server's. Same-origin (our page), `none` (typed into the address
 * bar or an OBS Browser Source URL) and clients that send neither header (OBS, ffmpeg, curl) pass.
 */
fun isCrossSiteRequest(headers: Map<String, String>, port: Int): Boolean {
    val site = headers["sec-fetch-site"]?.trim()?.lowercase()
    if (site == "cross-site" || site == "same-site") return true
    val origin = headers["origin"]?.trim()?.lowercase() ?: return false
    return origin !in listOf(CameraPorts.LOOPBACK_HOST, "localhost").map { "http://$it:$port" }
}

/** The OBS Browser Source page: black, the stream letterboxed, a strict CSP with the style's hash. */
data class WebcamPage(val html: String, val csp: String)

fun webcamPageHtml(port: Int): WebcamPage {
    val style =
        "html,body{margin:0;height:100%;background:#000;overflow:hidden;-webkit-app-region:drag;cursor:default}" +
            "img{display:block;width:100vw;height:100vh;object-fit:contain;background:#000;-webkit-user-drag:none;user-select:none}"
    val origin = "http://${CameraPorts.LOOPBACK_HOST}:$port"
    val styleHash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(style.encodeToByteArray()))
    val csp = "default-src 'none'; img-src $origin; style-src 'sha256-$styleHash'; base-uri 'none'; form-action 'none'"
    val html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<title>MobiDeck Webcam</title><style>$style</style></head>" +
        "<body><img src=\"$origin${MjpegHttp.STREAM_PATH}\" alt=\"MobiDeck webcam\"></body></html>"
    return WebcamPage(html, csp)
}

/** A parsed request head. Header names are lower-case. */
internal data class HttpRequestHead(val method: String, val target: String, val headers: Map<String, String>) {
    val path: String get() = target.substringBefore('?')
}

internal class MalformedRequestException(message: String) : IOException(message)

/** Reads a request head (up to the blank line) byte by byte, so nothing after it is consumed. */
internal fun readRequestHead(input: InputStream, maxBytes: Int = MjpegHttp.MAX_REQUEST_HEAD_BYTES): HttpRequestHead {
    val bytes = java.io.ByteArrayOutputStream()
    var tail = 0
    while (tail != HEAD_END) {
        val b = input.read()
        if (b < 0) throw MalformedRequestException("connection closed before the request head ended")
        bytes.write(b)
        if (bytes.size() > maxBytes) throw MalformedRequestException("request head too large")
        tail = (tail shl 8 or b) and 0xFFFFFFFF.toInt()
    }
    val lines = bytes.toString(Charsets.ISO_8859_1).removeSuffix("\r\n\r\n").split("\r\n")
    val parts = lines.first().split(' ')
    if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw MalformedRequestException("bad request line")
    val headers = lines.drop(1).associate { line ->
        val colon = line.indexOf(':')
        if (colon <= 0) throw MalformedRequestException("bad header line")
        line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
    }
    return HttpRequestHead(parts[0], parts[1], headers)
}

private const val HEAD_END = 0x0D0A0D0A

private val REASONS = mapOf(200 to "OK", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed", 503 to "Service Unavailable")

/** Writes a status line + headers (+ an optional body) and flushes. */
internal fun OutputStream.writeResponse(status: Int, headers: List<Pair<String, String>>, body: ByteArray? = null) {
    val head = buildString {
        append("HTTP/1.1 $status ${REASONS[status] ?: "Status"}\r\n")
        headers.forEach { (name, value) -> append("$name: $value\r\n") }
        if (body != null) append("Content-Length: ${body.size}\r\n")
        append("\r\n")
    }
    write(head.toByteArray(Charsets.ISO_8859_1))
    if (body != null) write(body)
    flush()
}

/** A short text answer (mjpeg-server.ts `plain`); the connection closes after it. */
internal fun OutputStream.writePlain(status: Int, text: String, head: Boolean, extra: List<Pair<String, String>> = emptyList()) {
    val body = "$text\n".encodeToByteArray()
    val headers = listOf(
        "Content-Type" to "text/plain; charset=utf-8",
        "Cache-Control" to "no-store",
        "X-Content-Type-Options" to "nosniff",
        "Connection" to "close",
    ) + extra
    if (head) writeResponse(status, headers + ("Content-Length" to body.size.toString())) else writeResponse(status, headers, body)
}

/** The headers of one multipart part (the JPEG and a CRLF follow). */
internal fun partHeader(jpegBytes: Int): ByteArray =
    "--${MjpegHttp.BOUNDARY}\r\nContent-Type: image/jpeg\r\nContent-Length: $jpegBytes\r\n\r\n".toByteArray(Charsets.ISO_8859_1)

internal val CRLF: ByteArray = "\r\n".toByteArray(Charsets.ISO_8859_1)
