package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.session.ProfileImages
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Publishes a profile together with its images without letting slow icon extraction hold the layout
 * back: waits up to [timeoutMs] for the images; if they are late, applies the profile without images
 * now and again with them when they arrive. A newer publish supersedes an older one, so a stale
 * resolution never overwrites a fresher profile. Reference: desktop-companion/src/images/publisher.ts.
 */
class LayoutPublisher(
    private val resolve: suspend (ProfileConfig) -> ProfileImages,
    private val apply: (ProfileConfig, ProfileImages) -> Unit,
    private val scope: CoroutineScope,
    private val logger: ServerLogger = ServerLogger.SILENT,
    private val timeoutMs: Long = IMAGE_WAIT_MS,
) {
    private val lock = Any()
    private var generation = 0L
    @Volatile private var latest: Job? = null

    /** Returns once the profile has been applied (with images, or without them after the timeout). */
    suspend fun publish(config: ProfileConfig) {
        val mine = synchronized(lock) { ++generation }
        val resolved: Deferred<ProfileImages> = scope.async {
            try {
                resolve(config)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Could not load key images (${e.message}); showing keys without images.")
                ProfileImages.NONE
            }
        }
        latest = resolved
        val images = withTimeoutOrNull(timeoutMs) { resolved.await() }
        if (images != null) return applyIfLatest(mine, config, images)
        applyIfLatest(mine, config, ProfileImages.NONE)
        latest = scope.launch { applyIfLatest(mine, config, resolved.await()) }
    }

    /** Waits until the latest publish has applied its final state (tests, shutdown). */
    suspend fun idle() {
        latest?.join()
    }

    private fun applyIfLatest(mine: Long, config: ProfileConfig, images: ProfileImages) = synchronized(lock) {
        if (mine == generation) apply(config, images)
    }

    companion object {
        const val IMAGE_WAIT_MS = 3_000L
    }
}
