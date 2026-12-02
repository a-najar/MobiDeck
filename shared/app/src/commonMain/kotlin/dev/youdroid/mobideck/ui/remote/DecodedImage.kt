package dev.youdroid.mobideck.ui.remote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap

/** Decodes verified PNG bytes off the main thread; re-decodes only when the hash changes. */
@Composable
internal fun rememberDecodedImage(hash: String?, bytes: ByteArray?): State<ImageBitmap?> =
    produceState<ImageBitmap?>(initialValue = null, hash, bytes) {
        value = bytes?.let { data -> withContext(Dispatchers.Default) { decodeOrNull(data) } }
    }

/** A corrupt picture shows the key's text face instead (the platform decoders throw on bad data). */
private fun decodeOrNull(data: ByteArray): ImageBitmap? =
    try {
        data.decodeToImageBitmap()
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        null
    }
