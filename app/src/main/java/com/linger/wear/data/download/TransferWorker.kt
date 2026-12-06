package com.linger.wear.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.linger.wear.LingerApp
import com.linger.wear.MainActivity
import com.linger.wear.R
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.core.model.LocalKind
import com.linger.wear.core.model.QualityCodec
import com.linger.wear.core.model.Song
import com.linger.wear.data.network.localizedSongTitle
import com.linger.wear.data.storage.AudioMetadataReader
import com.linger.wear.data.storage.AudioTagException
import com.linger.wear.data.storage.AudioTagWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException

class TransferWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = inputData.getString(KEY_ACCOUNT) ?: return@withContext Result.failure()
        val container = (applicationContext as LingerApp).container
        inputData.getString(KEY_COLLECTION)?.let { key -> return@withContext cacheCollection(container, account, key) }
        val song = inputData.getString(KEY_SONG)?.let { runCatching { json.decodeFromString(Song.serializer(), it) }.getOrNull() }
            ?: return@withContext Result.failure()
        val kind = inputData.getString(KEY_KIND)?.let { runCatching { LocalKind.valueOf(it) }.getOrNull() }
            ?: return@withContext Result.failure()
        if (!TransferRuntime.enter(id, account)) return@withContext Result.failure()
        var deferred = false
        val playbackCache = inputData.getBoolean(KEY_PLAYED_CACHE, false)
        if (!playbackCache) TransferProgress.queued(id, song, kind)
        try {
            if (container.settingsRepository.current().transferAccount() != account) return@withContext Result.failure()
            if (!container.musicApi.isOnline && runAttemptCount < 2) {
                if (!playbackCache) TransferProgress.update(id, TransferStage.CONNECTING, 0, null)
                val session = withTimeoutOrNull(8_000) { container.musicApi.activeSession.filterNotNull().first() }
                if (!playbackCache) TransferProgress.update(id, TransferStage.QUEUED, 0, null)
                if (session == null) {
                    deferred = true
                    return@withContext Result.retry()
                }
            }
            TransferTransactions.recover(container)
            withTransferSlot(userRequested = !playbackCache) {
                val settings = container.settingsRepository.current()
                if (container.isLoggingOut.value || settings.transferAccount() != account) return@withTransferSlot Result.failure()
                val session = container.musicApi.session ?: throw TransferFailure(Failure.OFFLINE)
                val quality = QualityCodec.decode(inputData.getString(KEY_QUALITY))
                val target = quality.effectiveBitrate(song.bitRate, song.isLossless)
                val store = container.audioFileStore
                if (playbackCache && (!settings.streamCacheEnabled || settings.cacheQuality != quality)) {
                    return@withTransferSlot Result.success()
                }
                val existing = container.dao.localAudio(song.fingerprint, kind.name)
                    ?.takeIf { playbackCache || it.source != com.linger.wear.core.model.LocalSource.STREAM.name }
                val oldLevel = existing?.let { if (it.lossless) Int.MAX_VALUE else it.effectiveBitrate }
                val alreadyCached = if (playbackCache) {
                    existing?.qualityEncoded == QualityCodec.encode(quality) ||
                        (existing?.source == com.linger.wear.core.model.LocalSource.MANUAL.name && (oldLevel ?: -1) >= target)
                } else (oldLevel ?: -1) >= target
                if (existing != null && alreadyCached && store.exists(existing.filePath)) {
                    if (kind == LocalKind.DOWNLOAD) TransferProgress.saved(song)
                    return@withTransferSlot Result.success()
                }
                val progressLabel = if (kind == LocalKind.DOWNLOAD) R.string.backend_downloading else R.string.backend_caching
                if (!playbackCache) TransferProgress.update(id, TransferStage.CONNECTING, 0, null)
                val progress = TransferNotification(song, progressLabel, trackInApp = !playbackCache)
                setForeground(foreground(song, progressLabel))
                val stage = store.stageDirectory(kind)
                if (!stage.isDirectory && !stage.mkdirs()) throw IOException("Unable to create transfer staging directory")
                val raw = File(stage, "$id.audio.part")
                val tagged = File(stage, "$id.tagged.part")
                var unjournaledUri: String? = null
                try {
                    val originalUrl = session.subsonic.downloadUrl(song.id, quality)
                    val client = if (kind == LocalKind.DOWNLOAD) container.networkModule.baseClient
                        else container.networkModule.clientFor(availableBroadband())
                    val request = Request.Builder().url(originalUrl).header("Accept-Encoding", "identity").build()
                    coroutineScope {
                        val audio = async(start = CoroutineStart.UNDISPATCHED) {
                            receive(client.newCall(request), raw, kind, progress, progressLabel)
                        }
                        val full = if (kind == LocalKind.DOWNLOAD) async {
                            withTimeoutOrNull(10_000) { optional { session.subsonic.getSong(song.id) } }
                                ?.takeIf { it.id == song.id }?.let { song.merge(it) } ?: song
                        } else null
                        val expected = quality.format.value ?: song.suffix?.lowercase()
                        val cover = if (full != null && AudioTagWriter.supports(expected.orEmpty())) async {
                            val actualSong = full.await()
                            withTimeoutOrNull(15_000) {
                                optional { CoverLookup(container.artworkRepository.fetchLargeJpeg(actualSong, client)) }
                            }
                        } else null
                        val wireBytes = audio.await()
                        if (!playbackCache) TransferProgress.update(id, TransferStage.FINALIZING, wireBytes, null)
                        progress.update(0, R.string.backend_transfer_finalizing, indeterminate = true)
                        currentCoroutineContext().ensureActive()
                        val track = AudioMetadataReader.audioTrack(applicationContext, raw.absolutePath)
                            ?: throw TransferFailure(Failure.NO_AUDIO_TRACK)
                        val codec = track.getString(android.media.MediaFormat.KEY_MIME)
                        val format = AudioMetadataReader.formatFor(codec, null, "file.${expected.orEmpty()}")
                            ?: expected?.takeIf { SAFE_EXTENSION.matches(it) } ?: "audio"
                        quality.format.value?.let { requested ->
                            if (format != requested) throw TransferFailure(Failure.WRONG_FORMAT, requested)
                        }
                        val actualSong = full?.await() ?: song
                        val active = currentCoroutineContext()
                        val path: String
                        val size: Long
                        val stagedCache: File?
                        if (kind == LocalKind.DOWNLOAD) {
                            val embeddable = AudioTagWriter.supports(format)
                            var source = raw
                            if (embeddable) {
                                val early = cover?.await()
                                val jpeg = if (early != null) early.jpeg else withTimeoutOrNull(12_000) {
                                    optional { container.artworkRepository.fetchLargeJpeg(actualSong, client) }
                                }
                                if (jpeg != null) {
                                    val title = applicationContext.localizedSongTitle(actualSong)
                                    val exportSong = if (title == actualSong.title) actualSong else actualSong.copy(title = title)
                                    AudioTagWriter.write(raw, tagged, format, jpeg, exportSong) { active.ensureActive() }
                                    if (AudioMetadataReader.audioTrack(applicationContext, tagged.absolutePath) == null) {
                                        throw TransferFailure(Failure.ARTWORK)
                                    }
                                    source = tagged
                                }
                            } else {
                                cover?.cancel()
                            }
                            active.ensureActive()
                            store.removeStalePending(id)
                            val uri = store.createPendingDownload(id, format)
                            path = uri.toString().also { unjournaledUri = it }
                            val descriptor = store.openPendingDownload(uri)
                            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                                source.inputStream().use { input ->
                                    val buffer = ByteArray(128 * 1024)
                                    while (true) {
                                        active.ensureActive()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        output.write(buffer, 0, count)
                                    }
                                }
                                output.fd.sync()
                            }
                            size = source.length()
                            stagedCache = null
                        } else {
                            path = store.cacheDestination(id, format).absolutePath
                            size = raw.length()
                            stagedCache = raw
                        }
                        active.ensureActive()
                        if (container.isLoggingOut.value || container.musicApi.session == null ||
                            !container.settingsRepository.current().sameCredentials(settings)
                        ) throw CancellationException("Session ended")
                        val entry = TransferTransactions.Commit(
                            taskId = id.toString(), account = account, fingerprint = song.fingerprint,
                            kind = kind, song = actualSong, path = path, previousPath = existing?.filePath,
                            format = format, size = size, quality = QualityCodec.encode(quality), effectiveBitrate = target,
                            lossless = quality.isFullyOriginal && (actualSong.isLossless || codec in setOf("audio/flac", "audio/raw", "audio/alac")),
                            completedAt = System.currentTimeMillis(),
                        )
                        TransferTransactions.commit(container, entry, stagedCache) { unjournaledUri = null }
                        if (kind == LocalKind.DOWNLOAD) TransferProgress.saved(song)
                    }
                } finally {
                    runCatching { raw.delete() }
                    runCatching { tagged.delete() }
                    unjournaledUri?.let { runCatching { store.remove(it) } }
                }
                if (playbackCache) return@withTransferSlot Result.success()
                val context = applicationContext
                val message = if (oldLevel != null && oldLevel > 0 && oldLevel < target) {
                    context.lingerString(
                        R.string.backend_transfer_higher_replaced,
                        context.qualityLevelLabel(oldLevel),
                        context.qualityLevelLabel(target),
                    )
                } else {
                    val completed = if (kind == LocalKind.DOWNLOAD) R.string.backend_download_saved else R.string.backend_cache_saved
                    context.lingerString(completed, context.localizedSongTitle(song))
                }
                LingerToastBus.post(message)
                Result.success()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            android.util.Log.w("LingerTransfer", "Transfer failed: ${song.title}", error)
            if (playbackCache) return@withContext Result.failure()
            val context = applicationContext
            val message = when (error) {
                is TransferFailure -> context.lingerString(error.failure.resource, *error.arguments)
                is AudioTagException -> context.lingerString(R.string.backend_transfer_artwork_failed)
                else -> context.lingerString(R.string.backend_transfer_failed)
            }
            LingerToastBus.post(message)
            Result.failure()
        } finally {
            if (!deferred) TransferProgress.finish(id)
            TransferRuntime.leave(id)
        }
    }

    private suspend fun cacheCollection(container: com.linger.wear.data.AppContainer, account: String, key: String): Result {
        if (!TransferRuntime.enter(id, account)) return Result.failure()
        try {
            val settings = container.settingsRepository.current()
            if (!settings.isConfigured || settings.transferAccount() != account) return Result.failure()
            val list = container.collectionCache.read(account, key) ?: return Result.failure()
            TransferTransactions.recover(container)
            val quality = settings.cacheQuality
            val qualityEncoded = QualityCodec.encode(quality)
            val active = currentCoroutineContext()
            val store = container.audioFileStore
            val folder = container.collectionCache.partialFolder(account, key)
            val resume = CollectionResume(folder)
            val unique = list.songs.distinctBy { it.fingerprint }
            val partialKey = resume.pendingKey()
            val pending = partialKey?.let { key -> unique.firstOrNull { trackKey(it, qualityEncoded) == key } }
            val order = if (pending == null) unique else listOf(pending) + unique.filter { it !== pending }
            var rejected = false
            for (song in order) {
                active.ensureActive()
                withTransferSlot(userRequested = false) {
                    val existing = container.dao.localAudio(song.fingerprint, LocalKind.CACHE.name)
                    val available = existing?.takeIf { com.linger.wear.playback.PlaybackLocalIndex.isPresent(it.filePath, it.size) }
                        ?: container.dao.cachedAudioForSong(song.id).firstOrNull {
                            com.linger.wear.playback.PlaybackLocalIndex.isPresent(it.filePath, it.size)
                        }
                    if (available != null) return@withTransferSlot
                    val session = container.musicApi.session ?: throw IOException("Server disconnected")
                    val current = container.settingsRepository.current()
                    if (container.isLoggingOut.value || !current.sameCredentials(settings)) throw CancellationException("Session ended")
                    val budget = com.linger.wear.data.cache.audioBudgetBytes(current.cacheLimitMb)
                    container.collectionCache.trimPartials(folder, budget)
                    setForeground(foreground(song, R.string.backend_caching))
                    try {
                        val url = session.subsonic.downloadUrl(song.id, quality)
                        val size = resume.receive(container.networkModule.clientFor(availableBroadband()), url, trackKey(song, qualityEncoded), budget)
                        active.ensureActive()
                        val expected = quality.format.value ?: song.suffix?.lowercase()
                        val media = AudioMetadataReader.audioTrack(applicationContext, resume.raw.absolutePath)
                            ?: throw CollectionTransferRejected("Downloaded file has no audio track")
                        val codec = media.getString(android.media.MediaFormat.KEY_MIME)
                        val format = AudioMetadataReader.formatFor(codec, null, "file.${expected.orEmpty()}")
                            ?: expected?.takeIf { SAFE_EXTENSION.matches(it) } ?: "audio"
                        if (quality.format.value?.let { it != format } == true) throw CollectionTransferRejected("Unexpected audio format")
                        if (container.isLoggingOut.value || !container.settingsRepository.current().sameCredentials(settings)) {
                            throw CancellationException("Session ended")
                        }
                        val taskId = java.util.UUID.randomUUID()
                        TransferTransactions.commit(
                            container,
                            TransferTransactions.Commit(
                                taskId = taskId.toString(), account = account, fingerprint = song.fingerprint,
                                kind = LocalKind.CACHE, song = song, path = store.cacheDestination(taskId, format).absolutePath,
                                previousPath = existing?.takeUnless { it.source == com.linger.wear.core.model.LocalSource.STREAM.name }?.filePath,
                                format = format, size = size, quality = qualityEncoded,
                                effectiveBitrate = quality.effectiveBitrate(song.bitRate, song.isLossless),
                                lossless = quality.isFullyOriginal && (song.isLossless || codec in setOf("audio/flac", "audio/raw", "audio/alac")),
                                completedAt = System.currentTimeMillis(),
                            ),
                            resume.raw, runtimeId = id,
                        )
                        resume.discard()
                    } catch (error: CollectionTransferRejected) {
                        resume.discard()
                        rejected = true
                        android.util.Log.w("LingerCollection", "Skipped an uncacheable track", error)
                    }
                }
            }
            withTransferSlot(userRequested = false) { resume.discard() }
            val local = container.dao.collectionCacheFiles()
            val fingerprints = local.mapTo(HashSet()) { it.fingerprint }
            val ids = local.mapTo(HashSet()) { it.songId }
            val complete = !rejected && unique.all { it.fingerprint in fingerprints || it.id in ids }
            if (!complete) {
                LingerToastBus.post(applicationContext.lingerString(R.string.library_collection_cache_incomplete))
                return Result.failure()
            }
            return Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            android.util.Log.w("LingerCollection", "Collection transfer interrupted", error)
            if (error is IOException && runAttemptCount < 3) return Result.retry()
            LingerToastBus.post(applicationContext.lingerString(R.string.library_collection_cache_incomplete))
            return Result.failure()
        } finally {
            container.collectionCache.partialChanged()
            TransferRuntime.leave(id)
        }
    }

    private suspend fun <T> withTransferSlot(userRequested: Boolean, block: suspend () -> T): T {
        if (userRequested) waitingUserTransfers.update { it + 1 }
        try {
            while (true) {
                if (!userRequested) waitingUserTransfers.first { it == 0 }
                transferSlot.lock()
                try {
                    if (userRequested || waitingUserTransfers.value == 0) return block()
                } finally {
                    transferSlot.unlock()
                }
            }
        } finally {
            if (userRequested) waitingUserTransfers.update { it - 1 }
        }
    }

    private fun trackKey(song: Song, quality: String) = cacheToken("${song.id}\u0000${song.fingerprint}\u0000$quality")

    private fun availableBroadband(): android.net.Network? {
        val cm = applicationContext.getSystemService(ConnectivityManager::class.java)
        fun broadband(network: android.net.Network): Boolean = cm.getNetworkCapabilities(network)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } ?: false
        return runCatching {
            cm.activeNetwork?.takeIf { broadband(it) } ?: cm.allNetworks.firstOrNull {
                cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }.getOrNull()
    }

    private suspend fun receive(
        call: Call,
        file: File,
        kind: LocalKind,
        progress: TransferNotification,
        label: Int,
    ): Long = call.consumeTransferBody { response ->
        if (response.code != 200 || response.header("Content-Range") != null) {
            throw TransferFailure(Failure.INCOMPLETE_RESPONSE, response.code.toString())
        }
        val type = response.body.contentType()
        if (type?.type == "text" || type?.type == "image" || type?.subtype == "json" || type?.subtype == "xml") {
            throw TransferFailure(Failure.NOT_AUDIO)
        }
        val total = response.body.contentLength().takeIf { it > 0 }
        val active = currentCoroutineContext()
        var bytes = 0L
        var last = 0L
        val buffer = ByteArray(128 * 1024)
        FileOutputStream(file).use { output ->
            response.body.byteStream().use { input ->
                while (true) {
                    TransferPause.awaitResume(id)
                    active.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    bytes += count.toLong()
                    val now = SystemClock.elapsedRealtime()
                    if (now - last >= 500) {
                        progress.transferred(bytes, total, label)
                        last = now
                    }
                }
            }
            if (bytes == 0L || (total != null && bytes != total)) throw TransferFailure(Failure.INCOMPLETE_FILE)
            if (kind == LocalKind.CACHE) output.fd.sync()
        }
        bytes
    }

    private inner class TransferNotification(private val song: Song, label: Int, private val trackInApp: Boolean) {
        private val manager = applicationContext.getSystemService(NotificationManager::class.java)
        private var previousLabel = label
        private var previousPercent = 0
        private var previousIndeterminate = true

        fun transferred(bytes: Long, total: Long?, label: Int) {
            if (trackInApp) TransferProgress.update(id, TransferStage.TRANSFERRING, bytes, total)
            val percent = total?.let { (bytes.toDouble() / it * 100).toInt().coerceIn(0, 100) } ?: 0
            update(percent, label, indeterminate = total == null)
        }

        fun update(percent: Int, label: Int, indeterminate: Boolean) {
            if (label == previousLabel && percent == previousPercent && indeterminate == previousIndeterminate) return
            runCatching {
                manager.notify(notificationId, notification(percent, song, label, indeterminate))
            }.onSuccess {
                previousLabel = label
                previousPercent = percent
                previousIndeterminate = indeterminate
            }
        }
    }

    private val notificationId get() = 0x40000000 or (id.hashCode() and 0x3fffffff)
    private fun foreground(song: Song, label: Int): ForegroundInfo {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL_ID, context.lingerString(R.string.backend_transfer_channel), NotificationManager.IMPORTANCE_LOW,
        ))
        return ForegroundInfo(notificationId, notification(0, song, label, true), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun notification(progress: Int, song: Song, label: Int, indeterminate: Boolean): Notification {
        val context = applicationContext
        val intent = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(context, CHANNEL_ID).setSmallIcon(R.drawable.ic_stat_linger)
            .setContentTitle(context.lingerString(R.string.app_name))
            .setContentText(context.lingerString(label, context.localizedSongTitle(song)))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(intent)
            .setProgress(100, progress, indeterminate).build()
    }

    private suspend fun <T> optional(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun Song.merge(full: Song): Song = full.copy(
        title = full.title.ifBlank { title },
        hasGeneratedTitle = if (full.title.isBlank()) hasGeneratedTitle else full.hasGeneratedTitle,
        artist = full.artist.ifBlank { artist }, album = full.album.ifBlank { album },
        albumArtist = full.albumArtist.ifBlank { albumArtist }, albumId = full.albumId ?: albumId, artistId = full.artistId ?: artistId,
        genre = full.genre ?: genre, track = full.track ?: track, discNumber = full.discNumber ?: discNumber, year = full.year ?: year,
        durationMs = full.durationMs.takeIf { it > 0 } ?: durationMs, suffix = full.suffix ?: suffix, size = full.size ?: size,
        bitRate = full.bitRate ?: bitRate, bitDepth = full.bitDepth ?: bitDepth, samplingRate = full.samplingRate ?: samplingRate,
        coverArt = full.coverArt ?: coverArt, starredAt = full.starredAt ?: starredAt, createdAt = full.createdAt ?: createdAt,
    )

    private data class CoverLookup(val jpeg: ByteArray?)

    private enum class Failure(val resource: Int) {
        OFFLINE(R.string.backend_server_unavailable),
        NO_AUDIO_TRACK(R.string.backend_transfer_no_audio_track),
        WRONG_FORMAT(R.string.backend_transfer_wrong_format),
        ARTWORK(R.string.backend_transfer_artwork_failed),
        INCOMPLETE_RESPONSE(R.string.backend_transfer_incomplete_response),
        NOT_AUDIO(R.string.backend_transfer_not_audio),
        INCOMPLETE_FILE(R.string.backend_transfer_incomplete_file),
    }

    private class TransferFailure(val failure: Failure, vararg val arguments: String) :
        IOException((listOf(failure.name) + arguments).joinToString(": "))

    companion object {
        private val transferSlot = Mutex()
        private val waitingUserTransfers = MutableStateFlow(0)
        private val SAFE_EXTENSION = Regex("[a-z0-9]{1,12}")
        private const val CHANNEL_ID = "linger_transfer"
        const val KEY_SONG = "song"
        const val KEY_KIND = "kind"
        const val KEY_QUALITY = "quality"
        const val KEY_ACCOUNT = "account"
        const val KEY_COLLECTION = "collection"
        const val KEY_PLAYED_CACHE = "playedCache"
    }
}

internal suspend fun <T> Call.consumeTransferBody(read: suspend (Response) -> T): T = coroutineScope {
    val call = this@consumeTransferBody
    val response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, dropped, _ -> dropped.close() }
            }
        })
    }
    val reading = AtomicBoolean(true)
    val cancelRead = launch(start = CoroutineStart.UNDISPATCHED) {
        suspendCancellableCoroutine<Nothing> { waiting ->
            waiting.invokeOnCancellation { if (reading.get()) call.cancel() }
        }
    }
    try {
        response.use {
            currentCoroutineContext().ensureActive()
            read(it)
        }
    } finally {
        reading.set(false)
        cancelRead.cancel()
    }
}
