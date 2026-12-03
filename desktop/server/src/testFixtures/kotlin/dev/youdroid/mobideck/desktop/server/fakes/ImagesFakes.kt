package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.images.ImageSource
import dev.youdroid.mobideck.desktop.server.images.ImagesApi
import dev.youdroid.mobideck.desktop.server.images.KeyImage
import dev.youdroid.mobideck.desktop.server.images.SourceContext
import dev.youdroid.mobideck.desktop.server.images.imageSourceFor
import dev.youdroid.mobideck.desktop.server.pairing.QrEncoder
import dev.youdroid.mobideck.desktop.server.pairing.QrMatrix
import java.nio.file.Path
import java.nio.file.Paths

/** [ImagesApi] over a map of source id → picture; records what was loaded. */
class FakeImagesApi(
    var images: Map<String, KeyImage> = emptyMap(),
    private val context: SourceContext = SourceContext(Platform.Mac, Paths.get("/home/test/.mobideck"), Paths.get("/home/test")),
    var files: List<Path> = emptyList(),
) : ImagesApi {
    val loaded = mutableListOf<ImageSource>()

    override fun sourceFor(key: ConfigKey): ImageSource? = imageSourceFor(key, context)

    override suspend fun load(source: ImageSource): KeyImage? {
        loaded += source
        return images[source.id]
    }

    override suspend fun listImageFiles(): List<Path> = files
}

class FakeInstalledApps(var apps: List<InstalledApp> = listOf(InstalledApp("Safari", "/Applications/Safari.app"))) : InstalledAppsApi {
    var scans = 0
        private set

    override suspend fun list(refresh: Boolean): List<InstalledApp> {
        scans++
        return apps
    }
}

/** A deterministic stand-in symbol (checkerboard of [size]) for UI tests and screenshots; null for "". */
class FakeQrEncoder(private val size: Int = 25) : QrEncoder {
    val encoded = mutableListOf<String>()

    override fun encode(text: String): QrMatrix? {
        encoded += text
        if (text.isEmpty()) return null
        return QrMatrix(size, BooleanArray(size * size) { i -> (i / size + i % size) % 2 == 0 })
    }
}
