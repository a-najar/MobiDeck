package dev.youdroid.mobideck.desktop.server.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

// v1.4 machine settings: <home>/settings.json. Reference: desktop-companion/src/settings.ts.
// Privacy switches of THIS computer: missing file → defaults (everything privacy-sensitive OFF); an
// invalid file is reported and the defaults are used, so a typo never silently enables clipboard
// history or remote input.

data class ValidationError(val path: String, val message: String)

fun formatErrors(errors: List<ValidationError>): String = errors.joinToString("\n") { "  - ${it.path}: ${it.message}" }

object SettingsLimits {
    const val MIN_CLIPBOARD_ITEMS = 1
    const val MAX_CLIPBOARD_ITEMS = 20
    const val MIN_POINTER_SPEED = 0.25
    const val MAX_POINTER_SPEED = 4.0
    const val MAX_DOWNLOAD_DIR_LENGTH = 1024
}

data class ClipboardHistorySettings(val enabled: Boolean = false, val maxItems: Int = 8)

data class RemoteInputSettings(val enabled: Boolean = false, val pointerSpeed: Double = 1.0)

/** v1.6 relay: what this computer accepts from the others. [downloadDir] null → <home>/Downloads/MobiDeck. */
data class RelaySettings(val receiveFiles: Boolean = true, val receiveClipboard: Boolean = true, val downloadDir: String? = null)

data class MachineSettings(
    val clipboardHistory: ClipboardHistorySettings = ClipboardHistorySettings(),
    val remoteInput: RemoteInputSettings = RemoteInputSettings(),
    /** Absent in the file → null (defaults apply). */
    val relay: RelaySettings? = null,
    /** v1.4 profiles: id of the active deck; null → the default profile.json. */
    val activeProfile: String? = null,
) {
    /** The JSON the reference writes for these settings (`saveSettings`). */
    fun toJson(): JsonObject = buildJsonObject {
        put("clipboardHistory", buildJsonObject { put("enabled", clipboardHistory.enabled); put("maxItems", clipboardHistory.maxItems) })
        put("remoteInput", buildJsonObject { put("enabled", remoteInput.enabled); put("pointerSpeed", remoteInput.pointerSpeed.asJsonNumber()) })
        relay?.let { r ->
            put("relay", buildJsonObject { put("receiveFiles", r.receiveFiles); put("receiveClipboard", r.receiveClipboard); r.downloadDir?.let { put("downloadDir", it) } })
        }
        activeProfile?.let { put("activeProfile", it) }
    }

    companion object {
        val DEFAULT = MachineSettings()

        /** Top-level keys this build reads and writes; anything else in the file is kept as is. */
        val KNOWN_KEYS = setOf("clipboardHistory", "remoteInput", "relay", "activeProfile")
    }
}

/** `1.0` is written as `1`, as `JSON.stringify` does. */
private fun Double.asJsonNumber(): JsonPrimitive = if (this % 1.0 == 0.0 && kotlin.math.abs(this) < 1e15) JsonPrimitive(toLong()) else JsonPrimitive(this)

sealed interface SettingsResult {
    data class Ok(val settings: MachineSettings) : SettingsResult

    data class Invalid(val errors: List<ValidationError>) : SettingsResult
}

private val PROFILE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
private val PATH_CONTROL = Regex("[\\u0000-\\u001f\\u007f]")
private val WINDOWS_ABSOLUTE = Regex("^[A-Za-z]:[\\\\/]")

/** A download folder the settings may hold: an absolute path without control characters. */
fun isValidDownloadDir(value: String): Boolean =
    value.isNotEmpty() && value.length <= SettingsLimits.MAX_DOWNLOAD_DIR_LENGTH && !PATH_CONTROL.containsMatchIn(value) &&
        (value.startsWith("/") || value.startsWith("\\") || WINDOWS_ABSOLUTE.containsMatchIn(value))

/** Pure port of `validateSettings`. */
fun validateSettings(input: JsonElement): SettingsResult {
    if (input !is JsonObject) return SettingsResult.Invalid(listOf(ValidationError("$", "settings must be a JSON object")))
    val errors = mutableListOf<ValidationError>()

    var clipboard = ClipboardHistorySettings()
    input["clipboardHistory"]?.let { raw ->
        if (raw !is JsonObject) {
            errors += ValidationError("clipboardHistory", "must be an object")
            return@let
        }
        raw["enabled"]?.let { value ->
            value.booleanValue()?.let { clipboard = clipboard.copy(enabled = it) } ?: run { errors += ValidationError("clipboardHistory.enabled", "must be true or false") }
        }
        raw["maxItems"]?.let { value ->
            val max = value.integerValue()
            if (max == null || max < SettingsLimits.MIN_CLIPBOARD_ITEMS || max > SettingsLimits.MAX_CLIPBOARD_ITEMS) {
                errors += ValidationError("clipboardHistory.maxItems", "must be an integer ${SettingsLimits.MIN_CLIPBOARD_ITEMS}..${SettingsLimits.MAX_CLIPBOARD_ITEMS}")
            } else {
                clipboard = clipboard.copy(maxItems = max.toInt())
            }
        }
    }

    var remote = RemoteInputSettings()
    input["remoteInput"]?.let { raw ->
        if (raw !is JsonObject) {
            errors += ValidationError("remoteInput", "must be an object")
            return@let
        }
        raw["enabled"]?.let { value ->
            value.booleanValue()?.let { remote = remote.copy(enabled = it) } ?: run { errors += ValidationError("remoteInput.enabled", "must be true or false") }
        }
        raw["pointerSpeed"]?.let { value ->
            val speed = value.numberValue()
            if (speed == null || !speed.isFinite() || speed < SettingsLimits.MIN_POINTER_SPEED || speed > SettingsLimits.MAX_POINTER_SPEED) {
                errors += ValidationError("remoteInput.pointerSpeed", "must be a number ${SettingsLimits.MIN_POINTER_SPEED.formatLimit()}..${SettingsLimits.MAX_POINTER_SPEED.formatLimit()}")
            } else {
                remote = remote.copy(pointerSpeed = speed)
            }
        }
    }

    var relay: RelaySettings? = null
    input["relay"]?.let { raw ->
        if (raw !is JsonObject) {
            errors += ValidationError("relay", "must be an object")
            return@let
        }
        var parsed = RelaySettings()
        raw["receiveFiles"]?.let { value ->
            value.booleanValue()?.let { parsed = parsed.copy(receiveFiles = it) } ?: run { errors += ValidationError("relay.receiveFiles", "must be true or false") }
        }
        raw["receiveClipboard"]?.let { value ->
            value.booleanValue()?.let { parsed = parsed.copy(receiveClipboard = it) } ?: run { errors += ValidationError("relay.receiveClipboard", "must be true or false") }
        }
        raw["downloadDir"]?.let { value ->
            val dir = value.stringValue()
            if (dir == null || !isValidDownloadDir(dir)) {
                errors += ValidationError("relay.downloadDir", "must be an absolute folder path of at most ${SettingsLimits.MAX_DOWNLOAD_DIR_LENGTH} chars")
            } else {
                parsed = parsed.copy(downloadDir = dir)
            }
        }
        relay = parsed
    }

    val active = input["activeProfile"]?.let { value ->
        val id = value.stringValue()
        if (id == null || !PROFILE_ID.matches(id)) {
            errors += ValidationError("activeProfile", "must match [A-Za-z0-9_-]{1,64}")
            null
        } else {
            id
        }
    }

    if (errors.isNotEmpty()) return SettingsResult.Invalid(errors)
    return SettingsResult.Ok(MachineSettings(clipboard, remote, relay, active))
}

/** Missing → defaults; unreadable or invalid → defaults plus the errors (never silently enables anything). */
data class LoadedSettings(val settings: MachineSettings, val errors: List<ValidationError>)

fun loadSettings(store: SettingsStore): LoadedSettings = when (val document = store.read()) {
    JsonDocument.Missing -> LoadedSettings(MachineSettings.DEFAULT, emptyList())
    is JsonDocument.Invalid -> LoadedSettings(MachineSettings.DEFAULT, listOf(ValidationError("$", document.reason)))
    is JsonDocument.Present -> when (val result = validateSettings(document.json)) {
        is SettingsResult.Ok -> LoadedSettings(result.settings, emptyList())
        is SettingsResult.Invalid -> LoadedSettings(MachineSettings.DEFAULT, result.errors)
    }
}

/**
 * Writes [settings], keeping every key of the current file that this build does not know: at the
 * top level and inside the sections it rewrites (a newer Electron build may add e.g. `relay.autoOpen`).
 */
fun saveSettings(store: SettingsStore, settings: MachineSettings) {
    val original = (store.read() as? JsonDocument.Present)?.json ?: JsonObject(emptyMap())
    val rewritten = settings.toJson().let { json ->
        JsonObject(
            json.mapValues { (key, value) ->
                val sectionKeys = SECTION_KEYS[key]
                val originalSection = original[key] as? JsonObject
                if (sectionKeys != null && originalSection != null && value is JsonObject) preservingUnknownKeys(originalSection, value, sectionKeys) else value
            },
        )
    }
    store.write(preservingUnknownKeys(original, rewritten, MachineSettings.KNOWN_KEYS))
}

/** Keys this build reads and writes inside each section of settings.json. */
private val SECTION_KEYS = mapOf(
    "clipboardHistory" to setOf("enabled", "maxItems"),
    "remoteInput" to setOf("enabled", "pointerSpeed"),
    "relay" to setOf("receiveFiles", "receiveClipboard", "downloadDir"),
)

// ---- strict JSON type readers (JSON types as JavaScript sees them) ----

internal fun JsonElement.booleanValue(): Boolean? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

internal fun JsonElement.stringValue(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** A JSON number (not a string, boolean or null). */
internal fun JsonElement.numberValue(): Double? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive.isString || primitive.content == "null" || primitive.booleanOrNull != null) return null
    return primitive.doubleOrNull
}

/** A JSON number with an integral value (`Number.isInteger`), e.g. `3` or `3.0`. */
internal fun JsonElement.integerValue(): Long? {
    val number = numberValue() ?: return null
    if (!number.isFinite() || number % 1.0 != 0.0 || kotlin.math.abs(number) > MAX_SAFE_INTEGER) return null
    return number.toLong()
}

private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991.0

private fun Double.formatLimit(): String = if (this % 1.0 == 0.0) toLong().toString() else toString()
