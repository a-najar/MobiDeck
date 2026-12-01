package dev.youdroid.mobideck.ui.remote

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Decodes verified PNG bytes off the main thread; re-decodes only when the hash changes. */
@Composable
internal fun rememberDecodedImage(hash: String?, bytes: ByteArray?): State<ImageBitmap?> =
    produceState<ImageBitmap?>(initialValue = null, hash, bytes) {
        value = bytes?.let { data ->
            withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap() }
        }
    }
