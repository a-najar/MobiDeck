package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [ImagesApi] for the window: the same conversion and cache as the pictures phones get
 * ([ImageResolver]: files via `sips`, app icons via NSWorkspace + `sips`, cached by mtime), plus the
 * picture files in the data folder's `images/` (where imported decks put theirs) for the picker.
 */
class DiskImagesApi(
    private val resolver: ImageResolver,
    private val context: SourceContext,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ImagesApi {
    override fun sourceFor(key: ConfigKey): ImageSource? = imageSourceFor(key, context)

    override suspend fun load(source: ImageSource): KeyImage? = when (val outcome = resolver.load(source)) {
        is ImageOutcome.Failed -> null
        is ImageOutcome.Ok -> readPngSize(outcome.image.bytes)?.let { size ->
            KeyImage(source.id, outcome.image.bytes, size.width.toInt(), size.height.toInt())
        }
    }

    override suspend fun listImageFiles(): List<Path> = withContext(io) {
        val dir = context.profileDir.resolve(IMAGES_DIR)
        try {
            Files.list(dir).use { stream ->
                stream.filter { it.isRegularFile() && it.extension.lowercase() in PICTURE_EXTENSIONS }
                    .map { it to Files.getLastModifiedTime(it).toMillis() }
                    .toList()
            }.sortedWith(compareByDescending<Pair<Path, Long>> { it.second }.thenBy { it.first.fileName.toString() })
                .take(MAX_LISTED)
                .map { it.first }
        } catch (_: IOException) {
            emptyList()
        }
    }

    companion object {
        /** `<home>/images/`: imported decks' pictures (import.ts `IMPORTED_IMAGES_DIR`). */
        const val IMAGES_DIR = "images"
        const val MAX_LISTED = 200
        val PICTURE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "heic", "tif", "tiff", "bmp", "webp")
    }
}
