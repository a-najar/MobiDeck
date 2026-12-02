package dev.youdroid.mobideck.data.remote

import io.ktor.client.engine.darwin.Darwin

/**
 * iOS transport: the common Ktor client on the Darwin (NSURLSession) engine. Build one per app
 * and share it between computers; `ws://` to a LAN address needs the app's local-network ATS
 * exception and `NSLocalNetworkUsageDescription`.
 */
fun darwinDeckSocketFactory(): DeckSocketFactory = KtorDeckSocketFactory(deckHttpClient(Darwin))
