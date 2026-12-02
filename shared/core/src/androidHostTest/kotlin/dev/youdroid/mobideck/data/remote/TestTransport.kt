package dev.youdroid.mobideck.data.remote

import okhttp3.OkHttpClient

/**
 * The transports the MockWebServer suites run against. Each suite runs on [OkHttp] (what the
 * Android app ships) and has a `…KtorTest` subclass on [Ktor] — the common client iOS uses
 * (Darwin engine there; Ktor's OkHttp engine here, the same code path above the engine).
 */
enum class TestTransport {
    OkHttp {
        override fun open() = OpenTransport(OkHttpDeckSocketFactory(OkHttpClient())) {}
    },
    Ktor {
        override fun open(): OpenTransport {
            val client = deckHttpClient(io.ktor.client.engine.okhttp.OkHttp)
            return OpenTransport(KtorDeckSocketFactory(client), client::close)
        }
    },
    ;

    abstract fun open(): OpenTransport
}

class OpenTransport(val sockets: DeckSocketFactory, private val release: () -> Unit) : AutoCloseable {
    override fun close() = release()
}
