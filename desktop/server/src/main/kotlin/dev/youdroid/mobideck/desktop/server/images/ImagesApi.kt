package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.editor.singleOpenApp
import java.nio.file.Path
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

// Key images. Reference: desktop-companion/src/images/ (source.ts, resolver.ts, publisher.ts, png.ts)
// and src/apps/app-icons.ts. The PROFILES-IMAGES agent implements [ImagesApi] (PNG files from disk,
// app icons via `sips`, the cache, and `getImage` served to phones).

const val APP_IMAGE_PREFIX = "app:"

/** Where a key's picture comes from. Reference: images/source.ts `ImageSource`. */
sealed interface ImageSource {
    /** Stable identity: the cache key and the protocol image id's source (source.ts `sourceId`). */
    val id: String

    /** A picture file chosen by the user; [path] is absolute. */
    data class File(val path: String) : ImageSource {
        override val id: String get() = "file:$path"
    }

    /** The icon of an installed application (name, bundle path or exe path). */
    data class App(val app: String) : ImageSource {
        override val id: String get() = "$APP_IMAGE_PREFIX$app"
    }
}

/** Directory context of [imageSourceFor]: relative paths resolve against [profileDir], `~` against [homeDir]. */
data class SourceContext(val platform: Platform, val profileDir: Path, val homeDir: Path)

/**
 * Pure port of `imageSourceFor`: `"app:Spotify"` → that app's icon; a path → that file; `null` → no
 * picture at all; absent → the icon of the app a single `openApp` action opens on this platform.
 */
fun imageSourceFor(key: ConfigKey, context: SourceContext): ImageSource? {
    val image = key.image
    if (image is JsonNull) return null
    if (image == null) return singleOpenApp(key.action, context.platform)?.let(ImageSource::App)
    val text = (image as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    if (text.startsWith(APP_IMAGE_PREFIX)) return ImageSource.App(text.removePrefix(APP_IMAGE_PREFIX).trim())
    return ImageSource.File(resolveUserPath(text, context.profileDir, context.homeDir).toString())
}

/** source.ts `resolveUserPath`. */
fun resolveUserPath(raw: String, baseDir: Path, homeDir: Path): Path = when {
    raw == "~" -> homeDir
    raw.startsWith("~/") || raw.startsWith("~\\") -> homeDir.resolve(raw.substring(2)).normalize()
    else -> baseDir.resolve(raw).toAbsolutePath().normalize()
}

/** A decoded key picture, PNG-encoded and size-capped as the phone receives it. */
class KeyImage(val sourceId: String, val png: ByteArray, val width: Int, val height: Int) {
    override fun equals(other: Any?): Boolean =
        other is KeyImage && sourceId == other.sourceId && width == other.width && height == other.height && png.contentEquals(other.png)

    override fun hashCode(): Int = 31 * sourceId.hashCode() + png.contentHashCode()

    override fun toString(): String = "KeyImage($sourceId, ${width}x$height, ${png.size} bytes)"
}

/**
 * Key pictures for the editor (and, through the server, for `getImage`). Loading reads files and
 * runs `sips`, so it is suspending and never runs on the caller's thread; results are cached by
 * [ImageSource.id].
 */
interface ImagesApi {
    /** The source [key] shows, or null for none (pure; see [imageSourceFor]). */
    fun sourceFor(key: ConfigKey): ImageSource?

    /** The picture, or null when it cannot be read (missing file, not an image, unknown app). */
    suspend fun load(source: ImageSource): KeyImage?

    /** Picture files the image picker offers (e.g. in the data folder's `images/`), newest first. */
    suspend fun listImageFiles(): List<Path> = emptyList()
}

/** Stand-in until the images port lands: sources resolve, nothing loads. */
class NoImages(private val context: SourceContext) : ImagesApi {
    override fun sourceFor(key: ConfigKey): ImageSource? = imageSourceFor(key, context)

    override suspend fun load(source: ImageSource): KeyImage? = null
}
