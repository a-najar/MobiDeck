package dev.youdroid.mobideck.desktop.server.files

import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Received files without a user Downloads folder: `relay.downloadDir` when set, else
 * `<data folder>/downloads` — what the reference CLI does when it has no home (companion.ts
 * `relaySettings`). Used headless and in dry runs, so development never writes into ~/Downloads.
 */
class DataFolderDownloads(private val dataFolder: Path) : DownloadsFolder {
    override fun folder(settings: RelaySettings): Path = settings.downloadDir?.let { Paths.get(it) } ?: dataFolder.resolve("downloads")

    override fun freeBytes(path: Path): Long {
        var existing: Path? = path.toAbsolutePath()
        while (existing != null && !Files.exists(existing)) existing = existing.parent
        return existing?.let { Files.getFileStore(it).usableSpace } ?: 0L
    }
}
