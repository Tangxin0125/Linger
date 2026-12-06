package com.linger.wear.data.image

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.webkit.MimeTypeMap
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.linger.wear.core.model.Album
import com.linger.wear.core.model.Artist
import com.linger.wear.core.model.Song
import com.linger.wear.data.network.ActiveSession
import com.linger.wear.data.network.MusicApi
import com.linger.wear.data.network.readResponse
import com.linger.wear.data.storage.AudioMetadataReader
import com.linger.wear.data.storage.LingerPaths
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.playback.PlaybackOrigin
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import okio.Path.Companion.toOkioPath

sealed interface ArtworkSource {
    data class Remote internal constructor(
        val serverId: String,
        val coverArtId: String,
        val identity: String,
    ) : ArtworkSource

    data class Embedded(val uri: Uri) : ArtworkSource
    data class Fallback(val preferred: ArtworkSource, val alternative: ArtworkSource) : ArtworkSource
}

class ArtworkRepository(
    private val context: Context,
    private val api: MusicApi,
    private val paths: LingerPaths,
    httpClient: () -> OkHttpClient,
    private val configuredServerId: () -> String? = { null },
) {
    private val artworkDispatcher = okhttp3.Dispatcher().apply {
        maxRequests = 3
        maxRequestsPerHost = 3
    }
    private val baseClient by lazy(httpClient)
    private val artworkClient by lazy { sizedArtworkClient(baseClient) }
    private val exportClient by lazy {
        baseClient.newBuilder()
            .dispatcher(artworkDispatcher)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun sizedArtworkClient(client: OkHttpClient): OkHttpClient = client.newBuilder()
        .dispatcher(artworkDispatcher)
        .connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (!response.isSuccessful) return@addInterceptor response
            val body = response.body
            if (body.contentLength() > MAX_SIZED_ARTWORK_BYTES) {
                response.close()
                throw IOException("Sized artwork exceeds the response limit")
            }
            response.newBuilder().body(object : okhttp3.ResponseBody() {
                private val source = object : ForwardingSource(body.source()) {
                    private var remaining = MAX_SIZED_ARTWORK_BYTES
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        val read = super.read(sink, minOf(byteCount, remaining + 1))
                        if (read > remaining) throw IOException("Sized artwork exceeds the response limit")
                        if (read > 0) remaining -= read
                        return read
                    }
                }.buffer()
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source(): BufferedSource = source
            }).build()
        }
        .build()

    private var limitMb = 1024
    private var thumbnailLoader: ImageLoader? = null
    private var largeLoader: ImageLoader? = null
    private val thumbnailWork = Mutex()
    private val thumbnailFetch = Mutex()
    private val largeWork = Mutex()
    private val largeFetch = Mutex()
    private val jpegWork = Mutex()
    private val exportWork = Mutex()
    private val playerArtworkDemand = MutableStateFlow(false)
    internal val playerArtworkVisible = playerArtworkDemand.asStateFlow()

    internal fun setPlayerArtworkVisible(visible: Boolean) {
        playerArtworkDemand.value = visible
    }

    private suspend fun withArtworkLoaders(block: suspend () -> Unit) {
        jpegWork.withLock {
            thumbnailFetch.withLock {
                largeFetch.withLock { thumbnailWork.withLock { largeWork.withLock { block() } } }
            }
        }
    }
    private data class RecentArtwork(val source: ArtworkSource, val bitmap: Bitmap)
    private val jpegCache = object : LruCache<String, ByteArray>(1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size + 128
    }
    private val recentBitmaps = object : LruCache<String, RecentArtwork>(2 * 1024) {
        override fun sizeOf(key: String, value: RecentArtwork): Int =
            (value.bitmap.allocationByteCount.coerceAtLeast(value.bitmap.byteCount) / 1024).coerceAtLeast(1)
    }
    private data class ArtworkMiss(val session: ActiveSession, val untilMs: Long)
    private val recentMisses = LruCache<String, ArtworkMiss>(64)

    private val serverId: String?
        get() = configuredServerId() ?: api.artworkServerId

    private fun scoped(coverArtId: String?, identity: String): ArtworkSource.Remote? {
        val cover = coverArtId?.takeIf(String::isNotBlank) ?: return null
        val server = serverId ?: return null
        return ArtworkSource.Remote(server, cover, identity)
    }

    fun remote(coverArtId: String?): ArtworkSource? = scoped(coverArtId, "cover:$coverArtId")

    fun album(album: Album): ArtworkSource? = album.id.takeIf(String::isNotBlank)?.let { id ->
        scoped(album.coverArt?.takeIf(String::isNotBlank) ?: id, "album:$id")
    } ?: remote(album.coverArt)

    fun artist(artist: Artist, albums: List<Album> = emptyList()): ArtworkSource? {
        val own = scoped(artist.coverArt, "artist:${artist.id}:${artist.coverArt}")
        val fallback = albums.firstNotNullOfOrNull(::album)
        return if (own != null && fallback != null) ArtworkSource.Fallback(own, fallback)
        else own ?: fallback
    }

    fun song(song: Song, album: Album? = null): ArtworkSource? {
        val id = song.albumId?.takeIf(String::isNotBlank)
            ?: album?.id?.takeIf(String::isNotBlank)
        val knownAlbum = album?.takeIf { it.id == id }
        val own = song.coverArt?.takeIf(String::isNotBlank)
        val albumCover = knownAlbum?.coverArt?.takeIf(String::isNotBlank)
        if (id == null) return scoped(own, "song:${song.id}:$own")
        val distinct = own != null && own != albumCover && own != id &&
            own != "al-$id" && !own.startsWith("al-${id}_")
        return if (distinct) {
            scoped(own, "song:${song.id}:$own")
        } else {
            scoped(albumCover ?: own ?: id, "album:$id")
        }
    }

    internal fun playbackCover(entry: PlaybackEntry): ArtworkSource? {
        val localUri = entry.localUri?.takeIf { entry.origin == PlaybackOrigin.SAVED }
        return if (localUri != null) ArtworkSource.Embedded(Uri.parse(localUri)) else song(entry.song)
    }

    private fun ArtworkSource.Remote.key(size: Int): String =
        "art2:$serverId:$identity:$size"

    suspend fun updateCacheLimit(newLimitMb: Int) = withContext(Dispatchers.IO) {
        withArtworkLoaders {
            if (newLimitMb == limitMb) return@withArtworkLoaders
            closeLoaders(clear = false)
            limitMb = newLimitMb
            trimExisting(paths.thumbnailCacheDir, imageBudgetBytes(limitMb, 5))
            trimExisting(paths.artworkCacheDir, imageBudgetBytes(limitMb, 10))
        }
    }

    private fun trimExisting(directory: File, bytes: Long) {
        if (!directory.isDirectory) return
        val disk = buildDiskCache(directory, bytes)
        try {
            disk.size  
        } finally {
            disk.shutdown()
        }
    }

    val activeSession get() = api.activeSession

    suspend fun decode(source: ArtworkSource, large: Boolean): Bitmap? = resolve(source, large)?.second

    fun recent(source: ArtworkSource, large: Boolean): ImageBitmap? =
        recentArtwork(source, if (large) 500 else 100)?.bitmap?.asImageBitmap()

    internal fun recentResolved(source: ArtworkSource, large: Boolean): Pair<ArtworkSource, ImageBitmap>? =
        recentArtwork(source, if (large) 500 else 100)?.let { it.source to it.bitmap.asImageBitmap() }

    private fun recentArtwork(source: ArtworkSource, size: Int): RecentArtwork? = when (source) {
        is ArtworkSource.Fallback -> recentArtwork(source.preferred, size) ?: recentArtwork(source.alternative, size)
        is ArtworkSource.Embedded -> recentBitmaps.get("e:${source.uri}:$size")
        is ArtworkSource.Remote -> recentBitmaps.get(source.key(size)).takeIf { source.serverId == serverId }
    }

    suspend fun resolve(
        source: ArtworkSource,
        large: Boolean,
        cachedThumbnailFallback: Boolean = false,
    ): Pair<ArtworkSource, Bitmap>? {
        currentCoroutineContext().ensureActive()
        val size = if (large) 500 else 100
        if (source is ArtworkSource.Remote) {
            recentArtwork(source, size)?.let { return it.source to it.bitmap }
        }
        return withContext(Dispatchers.IO) {
            val picture = resolveArtwork(source, size)
                ?: if (large && cachedThumbnailFallback && source is ArtworkSource.Remote && source.serverId == serverId) {
                    recentArtwork(source, 100) ?: thumbnailWork.withLock {
                        val key = source.key(100)
                        val cached = try {
                            existingLoader(large = false)?.let { decodeStored(it, key, 100) }
                        } catch (_: IOException) { null }
                        cached?.let { rememberRemote(source, key, it) }
                    }
                } else null
            picture?.let { it.source to it.bitmap }
        }
    }

    private suspend fun resolveArtwork(source: ArtworkSource, size: Int): RecentArtwork? = when (source) {
        is ArtworkSource.Remote -> resolveRemote(source, size)
        is ArtworkSource.Embedded -> {
            val large = size > 100
            val work = if (large) largeWork else thumbnailWork
            work.withLock {
                val cover = AudioMetadataReader.artwork(context, source.uri.toString()) ?: return@withLock null
                val request = imageRequest(size, cover.bytes, "embedded:${cover.digest}:$size").build()
                execute(loader(large), request)?.let { RecentArtwork(source, it) }
                    ?.also { recentBitmaps.put("e:${source.uri}:$size", it) }
            }
        }
        is ArtworkSource.Fallback ->
            resolveArtwork(source.preferred, size) ?: resolveArtwork(source.alternative, size)
    }

    private suspend fun resolveRemote(
        source: ArtworkSource.Remote,
        size: Int,
        client: OkHttpClient? = null,
    ): RecentArtwork? {
        if (source.serverId != serverId) return null
        recentArtwork(source, size)?.let { return it }
        val large = size > 100
        val work = if (large) largeWork else thumbnailWork
        val fetch = if (large) largeFetch else thumbnailFetch
        val key = source.key(size)
        val stored = work.withLock {
            if (source.serverId != serverId) return@withLock null
            recentArtwork(source, size)?.let { return@withLock it }
            val loader = existingLoader(large) ?: return@withLock null
            val bitmap = try { decodeStored(loader, key, size) } catch (_: IOException) { null }
            bitmap?.let { rememberRemote(source, key, it) }
        }
        if (stored != null) return stored
        if (api.session?.artworkServerId != source.serverId) return null
        return fetch.withLock {
            if (source.serverId != serverId || api.session?.artworkServerId != source.serverId) return@withLock null
            recentArtwork(source, size)?.let { return@withLock it }
            val loader = work.withLock { loader(large) }
            fetchRemote(source, size, loader, client)?.let { rememberRemote(source, key, it) }
        }
    }

    private suspend fun rememberRemote(source: ArtworkSource.Remote, key: String, bitmap: Bitmap): RecentArtwork? {
        currentCoroutineContext().ensureActive()
        if (source.serverId != serverId) return null
        return RecentArtwork(source, bitmap).also { recentBitmaps.put(key, it) }
    }

    private suspend fun decodeStored(loader: ImageLoader, key: String, size: Int): Bitmap? {
        val snapshot = loader.diskCache?.openSnapshot(key) ?: return null
        return snapshot.use {
            execute(loader, imageRequest(size, it.data.toFile(), key).build())
        }
    }

    private suspend fun fetchRemote(
        source: ArtworkSource.Remote,
        size: Int,
        loader: ImageLoader,
        client: OkHttpClient?,
    ): Bitmap? {
        val session = api.session?.takeIf { it.artworkServerId == source.serverId } ?: return null
        val key = source.key(size)
        if (client == null) {
            val miss = recentMisses.get(key)
            if (miss?.session === session && android.os.SystemClock.elapsedRealtime() < miss.untilMs) return null
        }
        val url = session.subsonic.coverArtUrl(source.coverArtId, size)
        val bitmap = if (client == null) {
            execute(loader, imageRequest(size, url, key).diskCacheKey(key).diskCachePolicy(CachePolicy.ENABLED).build(), session)
        } else {
            selectedArtworkLoader(loader, client).let { selected ->
                try {
                    execute(selected, imageRequest(size, url, key).diskCacheKey(key).diskCachePolicy(CachePolicy.ENABLED).build())
                } finally {
                    selected.shutdown()
                }
            }
        }
        if (bitmap == null && client == null) {
            recentMisses.put(key, ArtworkMiss(session, android.os.SystemClock.elapsedRealtime() + ARTWORK_MISS_MS))
        } else if (bitmap != null) {
            recentMisses.remove(key)
        }
        return bitmap.takeIf { api.session?.artworkServerId == source.serverId }
    }

    private fun selectedArtworkLoader(loader: ImageLoader, client: OkHttpClient): ImageLoader {
        val selected = sizedArtworkClient(client)
        return ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { selected })) }
            .memoryCache(null)
            .diskCache(loader.diskCache)
            .build()
    }

    private fun imageRequest(size: Int, data: Any, key: String): ImageRequest.Builder = ImageRequest.Builder(context)
        .data(data)
        .size(size)
        .precision(Precision.EXACT)
        .allowHardware(size <= 100)
        .memoryCacheKey(key)
        .diskCachePolicy(CachePolicy.DISABLED)

    private suspend fun execute(loader: ImageLoader, request: ImageRequest, session: ActiveSession? = null): Bitmap? =
        when (val result = loader.execute(request)) {
            is SuccessResult -> result.image.toBitmap()
            is ErrorResult -> {
                val error = result.throwable
                if (error is CancellationException) throw error
                if (session != null && error is Exception) api.reportTransportFailure(session, error)
                null
            }
            else -> null
        }

    suspend fun prefetch(source: ArtworkSource) {
        if (recent(source, large = true) == null) decode(source, large = true)
    }

    suspend fun jpeg500(song: Song): ByteArray? = fetchLargeJpeg(song)

    suspend fun fetchLargeJpeg(song: Song, client: OkHttpClient? = null): ByteArray? =
        withContext(Dispatchers.IO) {
            val source = song(song) as? ArtworkSource.Remote ?: return@withContext null
            val key = source.key(500)
            jpegWork.withLock {
                if (source.serverId != serverId) return@withLock null
                jpegCache.get(key)?.let { return@withLock it }
                val selected = client?.takeUnless { it === baseClient }
                val bitmap = resolveRemote(source, 500, selected)?.bitmap ?: return@withLock null
                val side = minOf(bitmap.width, bitmap.height)
                val square = Bitmap.createBitmap(
                    bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side,
                )
                try {
                    val scaled = Bitmap.createScaledBitmap(square, 500, 500, true)
                    try {
                        val output = ByteArrayOutputStream()
                        if (!scaled.compress(Bitmap.CompressFormat.JPEG, 92, output)) return@withLock null
                        currentCoroutineContext().ensureActive()
                        if (source.serverId != serverId) return@withLock null
                        output.toByteArray().also { jpegCache.put(key, it) }
                    } finally {
                        if (scaled !== square) scaled.recycle()
                    }
                } finally {
                    if (square !== bitmap) square.recycle()
                }
            }
        }

    suspend fun saveOriginal(source: ArtworkSource): Boolean = withContext(Dispatchers.IO) {
        exportWork.withLock { saveOriginalLocked(source) }
    }

    private suspend fun saveOriginalLocked(source: ArtworkSource): Boolean {
        return try {
            when (source) {
                is ArtworkSource.Embedded -> {
                    val cover = AudioMetadataReader.artwork(context, source.uri.toString()) ?: return false
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(cover.bytes, 0, cover.bytes.size, options)
                    val mime = options.outMimeType ?: return false
                    currentCoroutineContext().ensureActive()
                    cover.bytes.inputStream().use {
                        publishCover(it, mime, cover.digest.take(16), allowPrivateFallback = false)
                    }
                }
                is ArtworkSource.Remote -> {
                    val session = api.session?.takeIf { it.artworkServerId == source.serverId } ?: return false
                    val request = Request.Builder().url(session.subsonic.coverArtUrl(source.coverArtId, null)).build()
                    val safeId = source.coverArtId.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    exportRemoteCover(request, session, source.serverId, safeId)
                }
                is ArtworkSource.Fallback -> false  
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun exportRemoteCover(
        request: Request,
        session: ActiveSession,
        account: String,
        safeId: String,
    ): Boolean {
        val job = currentCoroutineContext()[kotlinx.coroutines.Job]
        return try {
            exportClient.readResponse(request) { response ->
                if (!response.isSuccessful) {
                    api.reportHttpFailure(session, response.code)
                    return@readResponse false
                }
                val mime = response.header("Content-Type")?.substringBefore(';')?.trim() ?: "image/jpeg"
                if (!mime.startsWith("image/")) return@readResponse false
                response.body.byteStream().use { input ->
                    publishCover(input, mime, safeId, allowPrivateFallback = true) {
                        job?.isActive != false && api.session?.credentialId == session.credentialId && account == serverId
                    }
                }
            }
        } catch (error: IOException) {
            api.reportTransportFailure(session, error)
            false
        }
    }

    private fun publishCover(
        input: InputStream,
        mime: String,
        safeId: String,
        allowPrivateFallback: Boolean,
        stillCurrent: () -> Boolean = { true },
    ): Boolean {
        if (!stillCurrent()) return false
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            ?: mime.substringAfter('/').takeIf { it.matches(Regex("[a-zA-Z0-9]+")) }
            ?: "jpg"
        val fileName = "linger-$safeId.$extension"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Linger")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull()
        if (uri == null) {
            if (!allowPrivateFallback) return false
            val directory = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            val pending = android.util.AtomicFile(File(directory, fileName))
            val output = runCatching { pending.startWrite() }.getOrNull() ?: return false
            try {
                if (input.copyTo(output) <= 0L || !stillCurrent()) {
                    pending.failWrite(output)
                    return false
                }
                pending.finishWrite(output)
                return true
            } catch (error: Exception) {
                pending.failWrite(output)
                throw error
            }
        }
        var published = false
        try {
            val stream = resolver.openOutputStream(uri) ?: return false
            val bytes = stream.use { input.copyTo(it) }
            if (bytes <= 0L || !stillCurrent()) return false
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            published = resolver.update(uri, values, null, null) > 0
            return published
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }

    suspend fun clearAll(onLoaderCleared: (Int) -> Unit = {}) = withContext(Dispatchers.IO) {
        withArtworkLoaders {
            recentBitmaps.evictAll()
            recentMisses.evictAll()
            jpegCache.evictAll()
            closeLoaders(clear = true, onLoaderCleared)
        }
    }

    private fun closeLoaders(clear: Boolean, onLoaderCleared: (Int) -> Unit = {}) {
        var failure: Exception? = null
        val opened = listOf(thumbnailLoader, largeLoader)
        thumbnailLoader = null
        largeLoader = null
        opened.forEachIndexed { index, loader ->
            try {
                val disk = if (loader != null) loader.diskCache else if (clear) {
                    val directory = if (index == 0) paths.thumbnailCacheDir else paths.artworkCacheDir
                    if (directory.isDirectory) {
                        buildDiskCache(directory, imageBudgetBytes(limitMb, if (index == 0) 5 else 10))
                    } else null
                } else null
                try {
                    loader?.shutdown()
                    if (clear) disk?.clear()
                } finally {
                    disk?.shutdown()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
            onLoaderCleared(index + 1)
        }
        if (clear) failure?.let { throw it }
    }

    private companion object {
        const val THUMB_MEMORY_BYTES = 3L * 1024 * 1024
        const val LARGE_MEMORY_BYTES = 4L * 1024 * 1024
        const val MAX_SIZED_ARTWORK_BYTES = 8L * 1024 * 1024
        const val ARTWORK_MISS_MS = 15_000L
    }

    private fun existingLoader(large: Boolean): ImageLoader? {
        val open = if (large) largeLoader else thumbnailLoader
        if (open != null) return open
        val directory = if (large) paths.artworkCacheDir else paths.thumbnailCacheDir
        return if (directory.isDirectory) loader(large) else null
    }

    private fun loader(large: Boolean): ImageLoader = if (large) {
        largeLoader ?: buildLoader(paths.artworkCacheDir, imageBudgetBytes(limitMb, 10), LARGE_MEMORY_BYTES)
            .also { largeLoader = it }
    } else {
        thumbnailLoader ?: buildLoader(paths.thumbnailCacheDir, imageBudgetBytes(limitMb, 5), THUMB_MEMORY_BYTES)
            .also { thumbnailLoader = it }
    }

    private fun imageBudgetBytes(limitMb: Int, percent: Int): Long =
        (limitMb.coerceAtLeast(0) * 1024L * 1024L * percent / 100).coerceAtLeast(1L)

    private fun buildDiskCache(directory: File, bytes: Long): DiskCache =
        DiskCache.Builder().directory(directory.toOkioPath()).maxSizeBytes(bytes).build()

    private fun buildLoader(directory: File, bytes: Long, memoryBytes: Long): ImageLoader {
        return ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { artworkClient })) }
            .memoryCache {
                MemoryCache.Builder().maxSizeBytes(memoryBytes).build()
            }
            .diskCache { buildDiskCache(directory, bytes) }
            .build()
    }
}
