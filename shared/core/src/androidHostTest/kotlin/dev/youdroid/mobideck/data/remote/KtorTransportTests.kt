package dev.youdroid.mobideck.data.remote

// Every MockWebServer suite again on the common Ktor client (KtorDeckSocketFactory) — the
// transport iOS uses. Same cases, same companion scripts: the remote must not care.

class WebSocketDeckRemoteKtorTest : WebSocketDeckRemoteTest() {
    override val transportKind get() = TestTransport.Ktor
}

class WebSocketDeckRemoteV14KtorTest : WebSocketDeckRemoteV14Test() {
    override val transportKind get() = TestTransport.Ktor
}

class WebSocketDeckRemoteMotionKtorTest : WebSocketDeckRemoteMotionTest() {
    override val transportKind get() = TestTransport.Ktor
}

class WebSocketDeckRemoteCameraKtorTest : WebSocketDeckRemoteCameraTest() {
    override val transportKind get() = TestTransport.Ktor
}
