package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.session.ProfileImages
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.strip.stripConfigOf
import dev.youdroid.mobideck.desktop.server.strip.stripImageWants
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Last-modified time (ms) of a path, or null when it doesn't exist. */
fun interface ModifiedTime {
    fun of(path: String): Long?

    companion object {
        val FILES = ModifiedTime { path ->
            try {
                Files.getLastModifiedTime(Paths.get(path)).toMillis()
            } catch (_: IOException) {
                null
            } catch (_: java.nio.file.InvalidPathException) {
                null
            }
        }
    }
}

/** One converted picture: the bytes phones get and their SHA-256. */
class LoadedImage(val bytes: ByteArray, val hash: String)

/** The outcome of converting one source. */
sealed interface ImageOutcome {
    class Ok(val image: LoadedImage) : ImageOutcome

    data class Failed(val reason: String) : ImageOutcome
}

/**
 * Every key's picture for a profile: source → normalized PNG → sha256 → [ProfileImages] (what
 * `layout` and `getImage` serve). Reference: desktop-companion/src/images/resolver.ts.
 *
 * - One conversion per distinct source, at most [concurrency] at a time.
 * - Successes are cached by (source, mtime of the file or app bundle), so a reload converts only
 *   what is new or changed; app names (not paths) are cached for the life of the process; failures
 *   are not cached. After [resolve] the cache keeps only what the current profile uses.
 * - A failed picture is left out with one warning per key, never an exception.
 * - Touch-strip buttons are resolved under their strip image keys (`strip/stripImageKey`).
 */
class ImageResolver(
    private val loader: ImageLoader,
    private val context: SourceContext,
    private val logger: ServerLogger = ServerLogger.SILENT,
    private val mtime: ModifiedTime = ModifiedTime.FILES,
    private val concurrency: Int = DEFAULT_CONCURRENCY,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class CacheEntry(val mtime: Long?, val image: LoadedImage)

    private val lock = Mutex()
    private var cache: Map<String, CacheEntry> = emptyMap()

    /** Converts (or takes from the cache) one picture; the editor's previews use this too. */
    suspend fun load(source: ImageSource): ImageOutcome = loadSource(source).first

    suspend fun resolve(config: ProfileConfig): ProfileImages = withContext(io) {
        val wanted = config.pages.flatMap { page ->
            page.keys.mapNotNull { key -> imageSourceFor(key, context)?.let { Wanted(key.id, it, explicit = key.image != null) } }
        } + stripWants(config)
        val unique = wanted.map { it.source }.distinctBy { it.id }
        val permits = Semaphore(concurrency.coerceAtLeast(1))
        val results = coroutineScope {
            unique.map { source -> async { source.id to permits.withPermit { loadSource(source) } } }.awaitAll().toMap()
        }

        val nextCache = mutableMapOf<String, CacheEntry>()
        val byKey = mutableMapOf<String, String>()
        val byHash = mutableMapOf<String, ByteArray>()
        for (want in wanted) {
            val (outcome, entry) = results[want.source.id] ?: continue
            if (entry != null) nextCache[want.source.id] = entry
            when (outcome) {
                is ImageOutcome.Ok -> {
                    byKey[want.keyId] = outcome.image.hash
                    byHash[outcome.image.hash] = outcome.image.bytes
                }
                is ImageOutcome.Failed -> logger.warn("Key \"${want.keyId}\": could not load ${want.describe()} (${outcome.reason}); it is shown without an image.")
            }
        }
        // Keep only what the current profile uses, so the cache can't grow without bound.
        lock.withLock { cache = nextCache }
        ProfileImages(byKey, byHash)
    }

    /** v1.2: Touch strip buttons, under their strip image keys (never valid key ids). Reference: resolver.ts. */
    private fun stripWants(config: ProfileConfig): List<Wanted> = stripImageWants(stripConfigOf(config)).mapNotNull { want ->
        val asKey = ConfigKey(id = want.key, slot = 0, label = "", image = want.image, action = want.action)
        imageSourceFor(asKey, context)?.let { Wanted(want.key, it, explicit = want.image != null) }
    }

    private class Wanted(val keyId: String, val source: ImageSource, val explicit: Boolean) {
        fun describe(): String {
            val what = when (source) {
                is ImageSource.App -> if (explicit) "$APP_IMAGE_PREFIX${source.app}" else source.app
                is ImageSource.File -> source.path
            }
            return if (explicit) "image \"$what\"" else "the icon of \"$what\""
        }
    }

    private suspend fun loadSource(source: ImageSource): Pair<ImageOutcome, CacheEntry?> = withContext(io) {
        val statPath = when (source) {
            is ImageSource.File -> source.path
            is ImageSource.App -> source.app.takeIf(::isPathLike)
        }
        val modified = statPath?.let(mtime::of)
        if (source is ImageSource.File && modified == null) return@withContext ImageOutcome.Failed("file not found: ${source.path}") to null
        val cached = lock.withLock { cache[source.id] }
        if (cached != null && cached.mtime == modified) return@withContext ImageOutcome.Ok(cached.image) to cached
        try {
            val bytes = loader.load(source)
            checkKeyImage(bytes)?.let { return@withContext ImageOutcome.Failed(it) to null }
            val entry = CacheEntry(modified, LoadedImage(bytes, sha256Hex(bytes)))
            lock.withLock { cache = cache + (source.id to entry) }
            ImageOutcome.Ok(entry.image) to entry
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ImageOutcome.Failed(e.message?.takeIf { it.isNotEmpty() } ?: "conversion failed") to null
        }
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 4

        private val WINDOWS_DRIVE = Regex("^[A-Za-z]:[\\\\/]")

        /** A full path (.app bundle, exe) rather than an app name. */
        fun isPathLike(app: String): Boolean = app.startsWith("/") || WINDOWS_DRIVE.containsMatchIn(app) || app.startsWith("\\\\")
    }
}
