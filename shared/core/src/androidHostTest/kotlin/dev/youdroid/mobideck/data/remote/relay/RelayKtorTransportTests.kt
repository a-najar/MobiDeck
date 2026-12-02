package dev.youdroid.mobideck.data.remote.relay

import dev.youdroid.mobideck.data.remote.TestTransport

// The relay suites again on the common Ktor client (KtorDeckSocketFactory), as on iOS.

class RelayGatingKtorTest : RelayGatingTest() {
    override val transportKind get() = TestTransport.Ktor
}

class RelayTwoDesktopsKtorTest : RelayTwoDesktopsTest() {
    override val transportKind get() = TestTransport.Ktor
}
