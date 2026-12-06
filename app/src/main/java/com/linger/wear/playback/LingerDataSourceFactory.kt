package com.linger.wear.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.linger.wear.core.model.QualityCodec
import com.linger.wear.data.db.LocalAudioEntity
import com.linger.wear.data.network.ActiveSession
import com.linger.wear.data.network.MusicApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal object PlaybackPhysicalSource {
    sealed interface Route {
        data class Cached(val record: LocalAudioEntity, val uri: Uri) : Route
        data object Network : Route
        data object MissingCache : Route
    }

    private val routes = LinkedHashMap<String, Route>()
    val changed = MutableStateFlow(0L)

    fun routeFor(token: String, choose: () -> Route): Route {
        val existing = synchronized(this) { routes[token] }
        if (existing is Route.Cached && !PlaybackLocalIndex.isRejected(existing.record) &&
            PlaybackLocalIndex.isPresent(existing.record.filePath, existing.record.size)
        ) return existing
        val route = choose()
        synchronized(this) {
            if (routes[token] != route) {
                routes[token] = route
                if (routes.size > 32) routes.remove(routes.keys.first())
                changed.update { version -> version + 1L }
            }
        }
        return route
    }

    @Synchronized fun route(item: MediaItem?): Route? = PlaybackMediaItems.token(item)?.let(routes::get)

    @Synchronized fun forget(item: MediaItem?) {
        if (routes.remove(PlaybackMediaItems.token(item)) != null) changed.update { it + 1L }
    }

    @Synchronized fun clear() {
        routes.clear()
        changed.update { it + 1L }
    }

    fun localUri(item: MediaItem?): String? {
        if (item == null) return null
        val entry = PlaybackMediaItems.toEntry(item)
        return if (entry.origin == PlaybackOrigin.SAVED) {
            entry.localUri?.let(PlaybackLocalIndex::localUri)?.toString()
        } else {
            (route(item) as? Route.Cached)?.uri?.toString()
        }
    }
}

@UnstableApi
internal class LingerDataSourceFactory(
    private val context: Context,
    private val api: MusicApi,
    private val captureStore: StreamCaptureStore,
    private val canCapture: (Uri) -> Boolean,
    private val loggingOut: () -> Boolean,
    private val awaitCacheIndex: () -> Unit,
    private val awaitServer: () -> Boolean,
    httpClient: () -> OkHttpClient,
) : DataSource.Factory {
    private val networkFactory by lazy {
        OkHttpDataSource.Factory(httpClient()).setUserAgent("Linger/1.0 (Wear OS)")
    }
    private val localFactory = DefaultDataSource.Factory(context)

    override fun createDataSource(): DataSource = OriginDataSource()

    private inner class OriginDataSource : DataSource {
        private val listeners = ArrayList<TransferListener>(1)
        private var local: DataSource? = null
        private var network: DataSource? = null
        private var active: DataSource? = null
        private var networkSession: ActiveSession? = null
        private var capture: StreamCaptureStore.Capture? = null

        override fun addTransferListener(transferListener: TransferListener) {
            if (transferListener in listeners) return
            listeners.add(transferListener)
            local?.addTransferListener(transferListener)
            network?.addTransferListener(transferListener)
        }

        private fun localSource(): DataSource = local ?: localFactory.createDataSource().also { source ->
            listeners.forEach(source::addTransferListener)
            local = source
        }

        private fun networkSource(): DataSource = network ?: networkFactory.createDataSource().also { source ->
            listeners.forEach(source::addTransferListener)
            network = source
        }

        override fun open(dataSpec: DataSpec): Long {
            if (loggingOut()) throw FileNotFoundException("Playback session ended")
            val uri = dataSpec.uri
            if (uri.scheme != "linger") {
                if (uri.scheme != "file" && uri.scheme != "content") throw FileNotFoundException("Not a local audio URI")
                val source = localSource()
                active = source
                return source.open(dataSpec)
            }
            if (uri.authority != "play") throw FileNotFoundException("Missing saved audio URI")
            val token = uri.getQueryParameter("token") ?: throw FileNotFoundException("Missing queue token")
            return when (val route = PlaybackPhysicalSource.routeFor(token) { chooseRoute(uri) }) {
                is PlaybackPhysicalSource.Route.Cached -> {
                    if (!isReadableCache(context, route.record)) {
                        throw FileNotFoundException("Unreadable audio cache")
                    }
                    val source = localSource()
                    active = source
                    source.open(dataSpec.withUri(route.uri))
                }
                PlaybackPhysicalSource.Route.MissingCache -> throw FileNotFoundException("No offline cache")
                PlaybackPhysicalSource.Route.Network -> {
                    val session = api.session?.takeUnless { loggingOut() }
                        ?: throw IOException("No playback session")
                    val id = uri.getQueryParameter("sid") ?: throw IOException("Missing song id")
                    val quality = QualityCodec.decode(uri.getQueryParameter("q"))
                    val resolved = try {
                        Uri.parse(session.subsonic.streamUrl(id, quality))
                    } catch (error: Exception) {
                        throw IOException("Unable to resolve playback URL", error)
                    }
                    val source = networkSource()
                    active = source
                    networkSession = session
                    val openedLength = try {
                        source.open(dataSpec.withUri(resolved))
                    } catch (error: IOException) {
                        reportNetworkFailure(session, error)
                        throw error
                    }
                    if (dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong() &&
                        captureStore.canStart(openedLength) && canCapture(uri)
                    ) {
                        reliableTotal(source.responseHeaders, openedLength)?.let { length ->
                            capture = captureStore.start(uri, length)
                        }
                    }
                    openedLength
                }
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val source = active ?: throw IOException("DataSource not opened")
            val read = try {
                source.read(buffer, offset, length)
            } catch (error: IOException) {
                networkSession?.let { reportNetworkFailure(it, error) }
                throw error
            }
            if (read > 0) capture?.append(buffer, offset, read)
            return read
        }

        override fun getUri(): Uri? = active?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()
        override fun close() {
            try {
                active?.close()
            } finally {
                capture?.close()
                capture = null
                active = null
                networkSession = null
            }
        }
    }

    private fun reportNetworkFailure(session: ActiveSession, error: IOException) {
        if (error is InvalidResponseCodeException) api.reportHttpFailure(session, error.responseCode)
        else api.reportTransportFailure(session, error)
    }

    private fun chooseRoute(uri: Uri): PlaybackPhysicalSource.Route {
        if (uri.getQueryParameter("direct") != "1") {
            awaitCacheIndex()
            if (loggingOut()) throw FileNotFoundException("Playback session ended")
            val cached = PlaybackLocalIndex.resolve(uri.getQueryParameter("fp"), uri.getQueryParameter("sid"))
            if (cached != null) {
                val quality = QualityCodec.decode(uri.getQueryParameter("q"))
                val target = quality.effectiveBitrate(uri.getQueryParameter("ob")?.toIntOrNull(), uri.getQueryParameter("ol") == "1")
                val explicit = uri.getQueryParameter("origin") == PlaybackOrigin.CACHED.name
                if (explicit || cached.lossless || cached.effectiveBitrate >= target || !api.isOnline) {
                    PlaybackLocalIndex.localUri(cached.filePath)?.let { return PlaybackPhysicalSource.Route.Cached(cached, it) }
                }
            }
        }
        return if (api.isOnline || awaitServer()) PlaybackPhysicalSource.Route.Network
        else PlaybackPhysicalSource.Route.MissingCache
    }

    private fun reliableTotal(headers: Map<String, List<String>>, opened: Long): Long? {
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value?.singleOrNull()?.trim()
        val encoding = header("Content-Encoding")
        if (!encoding.isNullOrEmpty() && !encoding.equals("identity", ignoreCase = true)) return null
        if (header("Transfer-Encoding") != null) return null
        val mime = header("Content-Type")?.substringBefore(';')?.lowercase()
        if (mime?.let { it.startsWith("text/") || "json" in it || "xml" in it } == true) return null
        val total = header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 && it == opened } ?: return null
        val range = header("Content-Range")
        if (range != null && !range.equals("bytes 0-${total - 1}/$total", ignoreCase = true)) return null
        return total
    }
}

internal fun isReadableCache(context: Context, record: LocalAudioEntity): Boolean {
    val uri = PlaybackLocalIndex.localUri(record.filePath) ?: return false
    if (record.completedAt <= 0 || record.size <= 0) return false
    return runCatching {
        if (uri.scheme == "content") {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize == record.size } == true
        } else {
            val file = File(uri.path ?: return false)
            file.isFile && file.canRead() && file.length() == record.size
        }
    }.getOrDefault(false)
}

internal const val NO_INDEX = C.INDEX_UNSET
