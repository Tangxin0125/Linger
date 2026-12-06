package com.linger.wear.data.storage

import android.content.Context
import java.io.File

class LingerPaths(context: Context) {
    private val appContext = context.applicationContext

    private val mediaRoot: File by lazy {
        val external = appContext.externalMediaDirs.firstOrNull { it != null }
        (external ?: appContext.getExternalFilesDir(null) ?: appContext.filesDir)
            .resolve("Cache")
    }

    val cacheRoot: File get() = mediaRoot
    val audioCacheDir: File by lazy { mediaRoot.resolve("Audio") }
    val streamCacheDir: File by lazy { mediaRoot.resolve("Audio/stream") }
    val thumbnailCacheDir: File by lazy { mediaRoot.resolve("Artwork_thumbnail") }
    val artworkCacheDir: File by lazy { mediaRoot.resolve("Artwork") }

    fun ensureDirectories() {
        listOf(audioCacheDir, streamCacheDir, thumbnailCacheDir, artworkCacheDir).forEach {
            runCatching { it.mkdirs() }
        }
    }

    fun cacheSizeBytes(): Long = cacheRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
