package dev.youdroid.mobideck.desktop.app.firewall

import dev.youdroid.mobideck.desktop.server.storage.FileJsonDocumentStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.preservingUnknownKeys
import java.io.IOException
import java.nio.file.Path
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Phase 7 WIN-PACKAGING: which first-run firewall prompts the user already answered, so the prompt
 * shows once per rule (one per channel and port: "MobiDeck Beta (TCP 7711)"). Settings can always
 * ask again.
 */
interface FirewallPrompts {
    suspend fun answered(ruleName: String): Boolean

    suspend fun remember(ruleName: String)
}

/** In memory (tests; and the default slot, which never prompts across runs). */
class InMemoryFirewallPrompts(initial: Set<String> = emptySet()) : FirewallPrompts {
    val names = initial.toMutableSet()

    override suspend fun answered(ruleName: String): Boolean = ruleName in names

    override suspend fun remember(ruleName: String) {
        names += ruleName
    }
}

/**
 * [FirewallPrompts] in its own file, `<home>/desktop-firewall.json` (the Electron app never reads
 * it): `{"version":1,"answeredPrompts":["MobiDeck Beta (TCP 7711)"]}`. Rewrites keep keys this build
 * does not know; a file that is not a JSON object counts as "nothing answered" and is left alone.
 */
class FileFirewallPrompts(home: Path, private val io: CoroutineDispatcher = Dispatchers.IO) : FirewallPrompts {
    private val store = FileJsonDocumentStore(home.resolve(FILE_NAME))

    override suspend fun answered(ruleName: String): Boolean = withContext(io) { ruleName in names(read()) }

    override suspend fun remember(ruleName: String) = withContext(io) {
        synchronized(store) {
            val document = store.read()
            if (document !is JsonDocument.Present && document != JsonDocument.Missing) return@synchronized
            val original = (document as? JsonDocument.Present)?.json ?: JsonObject(emptyMap())
            val names = names(original)
            if (ruleName in names) return@synchronized
            val rewritten = JsonObject(
                mapOf(
                    "version" to JsonPrimitive(1),
                    ANSWERED to JsonArray((names + ruleName).map(::JsonPrimitive)),
                ),
            )
            try {
                store.write(preservingUnknownKeys(original, rewritten, KNOWN_KEYS))
            } catch (_: IOException) {
                // Best effort: at worst the prompt shows again on the next start.
            }
        }
    }

    private fun read(): JsonObject? = (store.read() as? JsonDocument.Present)?.json

    private fun names(json: JsonObject?): List<String> =
        (json?.get(ANSWERED) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }.orEmpty()

    companion object {
        const val FILE_NAME = "desktop-firewall.json"
        private const val ANSWERED = "answeredPrompts"
        private val KNOWN_KEYS = setOf("version", ANSWERED)
    }
}
