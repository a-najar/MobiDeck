package dev.youdroid.mobideck.desktop.server.session

/** A phone with an authenticated connection. Never carries secrets. */
data class ConnectedDevice(val deviceId: String, val deviceName: String)

/** A key whose action failed (for the desktop window). */
data class KeyFailure(val keyId: String, val message: String, val accessibilityBlocked: Boolean)

/** Observers of the session layer (the companion / UI). Never called with secrets. */
interface SessionEvents {
    fun devicePaired(device: ConnectedDevice) {}

    fun keyFailed(failure: KeyFailure) {}

    companion object {
        val NONE = object : SessionEvents {}
    }
}

/** Where the server's own log lines go (stdout for the CLI, the window's log for the app). */
interface ServerLogger {
    fun info(message: String)

    fun warn(message: String)

    fun error(message: String)

    companion object {
        val SILENT = object : ServerLogger {
            override fun info(message: String) = Unit

            override fun warn(message: String) = Unit

            override fun error(message: String) = Unit
        }

        val STDOUT = object : ServerLogger {
            override fun info(message: String) = println(message)

            override fun warn(message: String) = System.err.println("warning: $message")

            override fun error(message: String) = System.err.println("error: $message")
        }
    }
}

/**
 * Images of the current profile (v1.1): key id → hash for the layout, hash → PNG bytes for
 * `getImage`. Resolving image sources comes with the deck editor (phase 2); until then none.
 */
class ProfileImages(val byKey: Map<String, String>, val byHash: Map<String, ByteArray>) {
    companion object {
        val NONE = ProfileImages(emptyMap(), emptyMap())
    }
}
