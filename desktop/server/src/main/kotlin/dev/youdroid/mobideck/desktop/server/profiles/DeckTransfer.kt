package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.images.APP_IMAGE_PREFIX
import dev.youdroid.mobideck.desktop.server.images.checkKeyImage
import dev.youdroid.mobideck.desktop.server.images.sha256Hex
import dev.youdroid.mobideck.desktop.server.storage.ensureDataDir
import dev.youdroid.mobideck.desktop.server.storage.formatErrors
import dev.youdroid.mobideck.desktop.server.storage.stringValue
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import dev.youdroid.mobideck.desktop.server.storage.encodeStorageJson

// v1.4 deck export / import (PROTOCOL.md "Deck file"). Reference: desktop-companion/src/profiles/
// export.ts and import.ts.
//
// Export: every image FILE reference becomes "bundle:<sha256>" with the PNG embedded, so the deck
// works on another computer and no local path (which may contain a user name) leaves this one;
// "app:<name>" stays (the importing computer draws its own icon); an image that can't be loaded is
// dropped with a warning. Machine settings are never included: only the profile.
//
// Import: [previewImport] only validates and lists every shell / openApp action; [commitImport]
// writes the images to <home>/images/<sha256>.png and the profile as a NEW, inactive deck, and
// refuses risky actions unless the user confirmed them. Importing never switches decks, never
// touches settings.json and never runs an action.

const val IMPORTED_IMAGES_DIR = "images"

sealed interface DeckExportResult {
    data class Ok(val text: String, val images: Int, val warnings: List<String>) : DeckExportResult

    data class Failed(val message: String) : DeckExportResult
}

/** PNG bytes for an image path as written in profile.json (relative / ~ / absolute); throws with a reason. */
fun interface DeckImageLoader {
    suspend fun load(spec: String): ByteArray
}

suspend fun exportDeck(profileJson: JsonObject, loadImage: DeckImageLoader, now: Instant): DeckExportResult {
    val warnings = mutableListOf<String>()
    val images = linkedMapOf<String, String>() // hash → base64
    val bySpec = mutableMapOf<String, String?>() // spec → hash (null: failed)

    // First pass: which image specs need loading (in file order), so loads can suspend.
    val specs = mutableListOf<Pair<String, String>>() // path, spec
    rewriteImageFields(profileJson) { value, path ->
        val text = value?.stringValue()
        if (text != null && !text.startsWith(APP_IMAGE_PREFIX) && !text.startsWith(BUNDLE_IMAGE_PREFIX)) specs += path to text
        ImageField.Keep
    }
    for ((path, spec) in specs) {
        if (spec in bySpec) continue
        bySpec[spec] = try {
            val bytes = loadImage.load(spec)
            checkKeyImage(bytes)?.let { throw IllegalArgumentException(it) }
            sha256Hex(bytes).also { images[it] = Base64.getEncoder().encodeToString(bytes) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            warnings += "$path: image left out (${e.message})"
            null
        }
    }
    val profile = rewriteImageFields(profileJson) { value, _ ->
        val text = value?.stringValue() ?: return@rewriteImageFields ImageField.Keep
        when {
            text.startsWith(APP_IMAGE_PREFIX) -> ImageField.Keep
            text.startsWith(BUNDLE_IMAGE_PREFIX) -> ImageField.Remove // a stale bundle reference: no bytes here
            else -> bySpec[text]?.let { ImageField.Set(JsonPrimitive("$BUNDLE_IMAGE_PREFIX$it")) } ?: ImageField.Remove
        }
    }

    if (images.size > DeckLimits.MAX_IMAGES) {
        return DeckExportResult.Failed("This deck has ${images.size} different images; a deck file holds at most ${DeckLimits.MAX_IMAGES}.")
    }
    val deck = buildJsonObject {
        put("format", DECK_FORMAT)
        put("version", DECK_VERSION)
        put("exportedAt", ISO_MILLIS.format(now))
        put("profile", profile)
        put("images", JsonObject(images.mapValues { JsonPrimitive(it.value) }))
    }
    val text = encodeStorageJson(deck)
    if (text.toByteArray(Charsets.UTF_8).size > DeckLimits.MAX_FILE_BYTES) {
        return DeckExportResult.Failed("The deck file would be larger than ${DeckLimits.MAX_FILE_BYTES / (1024 * 1024)} MiB; use fewer or smaller key images.")
    }
    return DeckExportResult.Ok(text, images.size, warnings)
}

/** "Streaming Setup" → "Streaming-Setup.mobideck.json" (export.ts `deckFileName`). */
fun deckFileName(name: String): String {
    val base = Normalizer.normalize(name, Normalizer.Form.NFKD)
        .replace(Regex("[\\u0300-\\u036f]"), "")
        .replace(Regex("[^A-Za-z0-9 _-]+"), "")
        .trim()
        .replace(Regex("\\s+"), "-")
        .take(MAX_FILE_BASE)
    return "${base.ifEmpty { "deck" }}.mobideck.json"
}

/** What the user sees before an import (the token is added by the manager). */
data class ImportSummary(val name: String, val pages: Int, val keys: Int, val images: Int, val risky: List<RiskyAction>)

sealed interface PreviewResult {
    class Ok(val bundle: DeckBundle, val summary: ImportSummary) : PreviewResult

    data class Failed(val message: String) : PreviewResult
}

fun previewImport(text: String, validator: dev.youdroid.mobideck.desktop.server.deck.ActionValidator): PreviewResult =
    when (val parsed = parseDeckBundle(text, validator)) {
        is BundleResult.Invalid -> PreviewResult.Failed("This is not a valid MobiDeck deck file:\n${formatErrors(parsed.errors.take(MAX_ERRORS_SHOWN))}")
        is BundleResult.Ok -> {
            val bundle = parsed.bundle
            PreviewResult.Ok(
                bundle,
                ImportSummary(bundle.config.name, bundle.config.pages.size, bundle.config.pages.sumOf { it.keys.size }, bundle.images.size, bundle.risky),
            )
        }
    }

/** Writes [bundle]'s images and a new deck; [acceptRisky] only after the user confirmed every risky action. */
fun commitImport(bundle: DeckBundle, library: DeckLibrary, acceptRisky: Boolean, name: String? = null): StoreResult<String> {
    if (bundle.risky.isNotEmpty() && !acceptRisky) {
        return StoreResult.Failed("This deck runs ${bundle.risky.size} command(s) or app(s). Confirm them before importing.")
    }
    if (bundle.images.size > DeckLimits.MAX_IMAGES) return StoreResult.Failed("Too many images.")
    val imagesDir = library.home.resolve(IMPORTED_IMAGES_DIR)
    if (bundle.images.isNotEmpty()) {
        ensureDataDir(imagesDir)
        bundle.images.forEach { (hash, bytes) -> writePrivateBytes(imagesDir.resolve("$hash.png"), bytes) }
    }
    // Image paths are relative to the data folder, where every deck's images resolve from.
    val profile = rewriteImageFields(bundle.profileJson) { value, _ ->
        val text = value?.stringValue()
        if (text != null && text.startsWith(BUNDLE_IMAGE_PREFIX)) {
            ImageField.Set(JsonPrimitive("$IMPORTED_IMAGES_DIR/${text.removePrefix(BUNDLE_IMAGE_PREFIX)}.png"))
        } else {
            ImageField.Keep
        }
    }
    return library.add(name ?: bundle.config.name, profile)
}

private const val MAX_FILE_BASE = 48
private const val MAX_ERRORS_SHOWN = 20

/** `Date.toISOString()`: always milliseconds and `Z`. */
private val ISO_MILLIS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

private fun writePrivateBytes(path: Path, bytes: ByteArray) {
    val tmp = path.resolveSibling("${path.fileName}.${ProcessHandle.current().pid()}.tmp")
    Files.write(tmp, bytes)
    try {
        Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"))
    } catch (_: UnsupportedOperationException) {
        // Windows: the data folder is private to the user already.
    }
    try {
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
    }
}
