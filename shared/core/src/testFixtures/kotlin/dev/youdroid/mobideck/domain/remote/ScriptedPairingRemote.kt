package dev.youdroid.mobideck.domain.remote

import dev.youdroid.mobideck.testing.FakeDeckRemote

/** A [DeckRemote] whose connect / pair move the state as a desktop would (synchronously). */
class ScriptedPairingRemote(
    private val fake: FakeDeckRemote = FakeDeckRemote(),
    private val onConnect: (DesktopEndpoint) -> ConnectionState? = { null },
    private val onPair: (DesktopEndpoint, String) -> ConnectionState? = { _, _ -> null },
) : DeckRemote by fake {
    val connected get() = fake.connected
    val pairedCodes get() = fake.pairedCodes
    val disconnects get() = fake.disconnects
    private var current: DesktopEndpoint? = null

    override fun connect(endpoint: DesktopEndpoint) {
        fake.connect(endpoint)
        current = endpoint
        onConnect(endpoint)?.let { fake.mutableState.value = it }
    }

    override fun pair(code: String) {
        fake.pair(code)
        val endpoint = current ?: return
        onPair(endpoint, code)?.let { fake.mutableState.value = it }
    }

    override fun disconnect() = fake.disconnect()
}
