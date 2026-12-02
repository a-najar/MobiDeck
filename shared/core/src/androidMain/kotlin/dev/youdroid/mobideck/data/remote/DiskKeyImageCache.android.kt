package dev.youdroid.mobideck.data.remote

import java.io.File
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/** The key-picture cache in an Android directory, normally `File(context.cacheDir, "key-images")`. */
fun DiskKeyImageCache(directory: File): DiskKeyImageCache = DiskKeyImageCache(directory.toOkioPath(), FileSystem.SYSTEM)
