package dev.youdroid.mobideck.data.remote

import io.ktor.client.engine.okhttp.OkHttp

/** Desktop JVM transport: the common Ktor client on its OkHttp engine. One per app. */
fun desktopDeckSocketFactory(): DeckSocketFactory = KtorDeckSocketFactory(deckHttpClient(OkHttp))
