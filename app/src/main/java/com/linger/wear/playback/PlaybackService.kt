package com.linger.wear.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import com.linger.wear.LingerApp
import com.linger.wear.MainActivity
import com.linger.wear.R
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.core.model.LocalSource
import com.linger.wear.core.model.QualityCodec
import com.linger.wear.data.AppContainer
import com.linger.wear.data.cache.StreamCacheRegistry
import com.linger.wear.data.db.EntityMappers
import com.linger.wear.data.db.LocalAudioEntity
import com.linger.wear.data.db.QueueEntity
import com.linger.wear.data.image.ArtworkSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InterruptedIOException

@UnstableApi
class PlaybackService : MediaSessionService() {
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Main.immediate)
    private val queueCheckpoints = Channel<QueueCheckpoint>(Channel.CONFLATED)
    private lateinit var queueWriter: Job
    private var previousQueueWriter: Job? = null
    private val nextCoverItem = MutableStateFlow<MediaItem?>(null)
    private var cachedQueueItems: QueueItems? = null
    private var cachedShuffle: QueueShuffle? = null
    private var publishedShuffle: QueueShuffle? = null
    private var publishedQueueCount = -1
    private var checkpointJob: Job? = null
    private var positionCheckpointJob: Job? = null
    private val initialQueueRestored = CompletableDeferred<Unit>()
    private val localIndexReady = CompletableDeferred<Unit>()
    private val localIndexObserver = serviceScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
        try {
            container.dao.observeCacheRecords().collect { records ->
                if (!container.isLoggingOut.value) PlaybackLocalIndex.replace(records)
                localIndexReady.complete(Unit)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("LingerPlayback", "Could not observe cached audio", error)
            localIndexReady.complete(Unit)
        }
    }
    private var queueRestoreJob: Job? = null
    private var touchedCacheToken: String? = null
    private var touchedCache: LocalAudioEntity? = null
    private lateinit var container: AppContainer
    private lateinit var captureStore: StreamCaptureStore
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private lateinit var gentleAudioProcessor: GentleAudioProcessor
    @Volatile private var captureLimit = 0L
    @Volatile private var autoCacheQuality: String? = null
    private var lastAutoCacheToken: String? = null
    @Volatile private var queueRevision = 0L
    @Volatile private var queueReady = false
    private var suppressQueuePersistence = false
    private var queueSnapshotDirty = false
    private var pendingShuffle: PermutationShuffleOrder? = null
    private var lastSongId: String? = null
    private var lastItemToken: String? = null
    private var currentStartWallMs = 0L
    private var maxPositionMs = 0L
    private var lastDurationMs = 0L
    private var scrobbled = false
    private var recoveryInProgress: String? = null
    private var autoSkippedToToken: String? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                )
            ) updateNextCover(player)
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) {
                publishPlayOrder()
            }
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED)) {
                if (autoSkippedToToken != null && (player.isPlaying ||
                        PlaybackMediaItems.token(player.currentMediaItem) != autoSkippedToToken)
                ) autoSkippedToToken = null
                onCurrentRouteChanged()
            }
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                ) || queueSnapshotDirty
            ) {
                queueSnapshotDirty = false
                persistQueue()
            } else if (events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                (positionCheckpointJob != null && events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED))
            ) {
                schedulePositionCheckpoint()
            } else if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)) {
                persistQueue()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            finishPreviousItem(force = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            beginCurrentItem(mediaItem)
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (lastItemToken != null && PlaybackMediaItems.token(oldPosition.mediaItem) == lastItemToken) {
                maxPositionMs = maxOf(maxPositionMs, oldPosition.positionMs)
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (!timeline.isEmpty) _initialQueueEmpty.value = false
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                cachedQueueItems = null
                queueSnapshotDirty = true
                queueRevision++
            }
            applyPendingShuffleOrder()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                lastDurationMs = player?.duration?.takeIf { it > 0 } ?: lastDurationMs
            }
            if (playbackState == Player.STATE_ENDED) finishPreviousItem(force = true)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            checkpointJob?.cancel()
            checkpointJob = null
            if (!isPlaying) {
                player?.let { maxPositionMs = maxOf(maxPositionMs, it.currentPosition) }
                return
            }
            maybeStartScrobble()
            checkpointJob = serviceScope.launch {
                while (isActive) {
                    delay(15_000L)
                    val exo = player ?: break
                    maxPositionMs = maxOf(maxPositionMs, exo.currentPosition)
                    persistQueue()
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (container.isLoggingOut.value) return
            val exo = player ?: return
            val item = exo.currentMediaItem ?: return
            val token = PlaybackMediaItems.token(item) ?: return
            if (recoveryInProgress == token) return
            if (autoSkippedToToken == token) {
                autoSkippedToToken = null
                exo.pause()
                return
            }
            val entry = PlaybackMediaItems.toEntry(item)
            val badCache = (PlaybackPhysicalSource.route(item) as? PlaybackPhysicalSource.Route.Cached)?.record
            val snapshotSession = container.musicApi.session
            val online = snapshotSession != null
            val retryableNetwork = entry.origin != PlaybackOrigin.SAVED && online &&
                !PlaybackMediaItems.networkOnly(item)
            if (online && retryableNetwork) {
                recoveryInProgress = token
                val playWhenReady = exo.playWhenReady
                badCache?.let(PlaybackLocalIndex::reject)
                serviceScope.launch {
                    try {
                        if (badCache != null) invalidateAndRepair(badCache, entry, snapshotSession)
                        if (container.isLoggingOut.value || PlaybackMediaItems.token(exo.currentMediaItem) != token ||
                            exo.playerError != error || !container.musicApi.isOnline
                        ) return@launch
                        val message = if (badCache != null) R.string.backend_playback_retry_cache else R.string.backend_playback_reconnecting
                        LingerToastBus.post(lingerString(message))
                        val index = exo.currentMediaItemIndex
                        val order = exo.shuffleOrder
                        val retry = PlaybackMediaItems.build(this@PlaybackService, entry, container.musicApi, networkOnly = true)
                        exo.replaceMediaItem(index, retry)
                        exo.setShuffleOrder(order)
                        exo.seekToDefaultPosition(index)
                        exo.prepare()
                        exo.playWhenReady = playWhenReady
                    } finally {
                        if (recoveryInProgress == token) recoveryInProgress = null
                    }
                }
                return
            }
            if (entry.origin != PlaybackOrigin.SAVED && badCache == null) {
                if (!online) {
                    exo.pause()
                    LingerToastBus.post(lingerString(R.string.backend_playback_offline))
                } else {
                    LingerToastBus.post(lingerString(R.string.backend_playback_failed))
                }
                return
            }
            recoveryInProgress = token
            badCache?.let(PlaybackLocalIndex::reject)
            serviceScope.launch {
                try {
                    if (badCache != null) {
                        val broken = if (online || badCache.source != LocalSource.MANUAL.name) {
                            true
                        } else {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                !PlaybackLocalIndex.isPresent(badCache.filePath, badCache.size) ||
                                    com.linger.wear.data.storage.AudioMetadataReader
                                        .audioTrack(applicationContext, badCache.filePath) == null
                            }
                        }
                        if (broken) invalidateAndRepair(badCache, entry, snapshotSession)
                    }
                    if (container.isLoggingOut.value || PlaybackMediaItems.token(exo.currentMediaItem) != token ||
                        exo.playerError != error
                    ) {
                        return@launch
                    }
                    if (skipBroken(exo)) {
                        val message = if (entry.origin == PlaybackOrigin.SAVED) {
                            R.string.backend_playback_skip_saved
                        } else {
                            R.string.backend_playback_skip_cache
                        }
                        LingerToastBus.post(lingerString(message))
                    } else {
                        LingerToastBus.post(lingerString(R.string.backend_playback_failed))
                    }
                } finally {
                    if (recoveryInProgress == token) recoveryInProgress = null
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        _initialQueueEmpty.value = false
        container = (application as LingerApp).container
        captureStore = StreamCaptureStore({ container.paths.streamCacheDir }, { captureLimit }, ::recordCompletedStream)
        StreamCacheRegistry.discardActive = captureStore::discardActive
        val factory = LingerDataSourceFactory(
            context = applicationContext,
            api = container.musicApi,
            captureStore = captureStore,
            canCapture = { uri ->
                val quality = uri.getQueryParameter("q")
                val wanted = autoCacheQuality
                if (wanted == null) uri.getQueryParameter("direct") == "1" else quality == wanted
            },
            loggingOut = { container.isLoggingOut.value },
            awaitCacheIndex = {
                if (!localIndexReady.isCompleted) waitOnLoader { awaitLocalIndex() }
            },
            awaitServer = ::awaitStartupServer,
            httpClient = { container.networkModule.baseClient },
        )
        gentleAudioProcessor = GentleAudioProcessor()
        val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(applicationContext) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .setAudioProcessors(arrayOf(gentleAudioProcessor))
                    .build()
                    .also { it.setOffloadMode(androidx.media3.exoplayer.audio.AudioSink.OFFLOAD_MODE_DISABLED) }
        }
        val exo = ExoPlayer.Builder(applicationContext, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(factory))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMsForStreaming(30_000, 75_000, 1_500, 4_000)
                    .setBufferDurationsMsForLocalPlayback(10_000, 15_000, 1_500, 4_000)
                    .setPrioritizeTimeOverSizeThresholdsForLocalPlayback(false)
                    .build()
            )
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        exo.addListener(listener)
        exo.addAnalyticsListener(object : AnalyticsListener {
            private var lastLoggedMs = -5_000L

            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) {
                if (eventTime.realtimeMs - lastLoggedMs < 5_000L) return
                lastLoggedMs = eventTime.realtimeMs
                android.util.Log.w(
                    "LingerPlayback",
                    "Audio output underrun: feedGapMs=$elapsedSinceLastFeedMs " +
                        "outputBufferMs=$bufferSizeMs mediaBufferedMs=${eventTime.totalBufferedDurationMs}",
                )
            }
        })
        player = exo
        startNextCoverPrefetch()
        val sessionActivity = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .setAction(ACTION_OPEN_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, exo)
            .setSessionActivity(sessionActivity)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(PlaybackCommands.setShuffleOrder)
                        .add(PlaybackCommands.enqueue)
                        .add(PlaybackCommands.setAudioEffects)
                        .add(PlaybackCommands.stopAndClear)
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(commands).build()
                }

                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: List<MediaItem>,
                ): ListenableFuture<List<MediaItem>> {
                    if (container.isLoggingOut.value) {
                        return Futures.immediateFailedFuture(IllegalStateException("Playback session ended"))
                    }
                    val ownController = controller.packageName == packageName && controller.uid == applicationInfo.uid
                    val items = mediaItems.mapNotNull { item ->
                        if (ownController) PlaybackMediaItems.restoreLocalConfiguration(item)?.let { return@mapNotNull it }
                        val entry = PlaybackMediaItems.encodedEntry(item)
                            ?: return@mapNotNull item.takeIf { it.localConfiguration != null }
                        PlaybackMediaItems.build(this@PlaybackService, entry, container.musicApi,
                            itemToken = PlaybackMediaItems.token(item) ?: java.util.UUID.randomUUID().toString(),
                            networkOnly = PlaybackMediaItems.networkOnly(item))
                    }
                    return Futures.immediateFuture(items)
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    if (controller.packageName != packageName) {
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
                    }
                    when (customCommand.customAction) {
                        PlaybackCommands.ACTION_SET_AUDIO_EFFECTS -> {
                            gentleAudioProcessor.setSoftListening(args.getBoolean(PlaybackCommands.KEY_SOFT_LISTENING))
                            gentleAudioProcessor.setFadeWindow(
                                args.getLong(PlaybackCommands.KEY_FADE_START_MS),
                                args.getLong(PlaybackCommands.KEY_FADE_END_MS),
                            )
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        PlaybackCommands.ACTION_ENQUEUE -> {
                            val ownController = controller.uid == applicationInfo.uid
                            val items = args.getParcelableArrayList(PlaybackCommands.KEY_ITEMS, Bundle::class.java)
                                ?.map { bundle ->
                                    val item = MediaItem.fromBundle(bundle)
                                    if (ownController) PlaybackMediaItems.restoreLocalConfiguration(item) ?: item else item
                                }.orEmpty()
                            if (items.isEmpty() || container.isLoggingOut.value) {
                                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                            }
                            val playNext = args.getBoolean(PlaybackCommands.KEY_PLAY_NEXT)
                            if (initialQueueRestored.isCompleted) {
                                enqueueItems(exo, items, playNext)
                                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                            }
                            val future = SettableFuture.create<SessionResult>()
                            val job = serviceScope.launch {
                                initialQueueRestored.await()
                                if (container.isLoggingOut.value) {
                                    future.set(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                                } else {
                                    enqueueItems(exo, items, playNext)
                                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                                }
                            }
                            future.addListener({ if (future.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
                            job.invokeOnCompletion { if (it != null) future.cancel(false) }
                            return future
                        }
                        PlaybackCommands.ACTION_SET_SHUFFLE_ORDER -> {
                            val csv = args.getString(PlaybackCommands.KEY_SHUFFLE_CSV)
                            val order = PermutationShuffleOrder.fromCsv(csv)
                            if (order != null && order.getLength() == exo.mediaItemCount) {
                                pendingShuffle = null
                                exo.setShuffleOrder(order)
                                publishPlayOrder()
                                persistQueue()
                            } else if (order != null) {
                                pendingShuffle = order
                            }
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        PlaybackCommands.ACTION_STOP_AND_CLEAR -> {
                            queueRevision++
                            queueRestoreJob?.cancel()
                            pendingShuffle = null
                            suppressQueuePersistence = true
                            try {
                                gentleAudioProcessor.setFadeWindow(0L, 0L)
                                exo.stop()
                                exo.clearMediaItems()
                                PlaybackPhysicalSource.clear()
                                publishPlayOrder()
                            } finally {
                                suppressQueuePersistence = false
                            }
                            queueReady = true
                            _initialQueueEmpty.value = true
                            initialQueueRestored.complete(Unit)
                            val future = SettableFuture.create<SessionResult>()
                            container.applicationScope.launch(Dispatchers.IO) {
                                try {
                                    queueWrite.withLock { container.dao.clearQueue() }
                                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                                } catch (error: Exception) {
                                    future.setException(error)
                                }
                            }
                            return future
                        }
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
                }

                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = resumeFuture()
            }).build()
        setMediaNotificationProvider(LingerMediaNotificationProvider(this))

        previousQueueWriter = retiringQueueWriter
        queueWriter = container.applicationScope.launch(Dispatchers.IO) {
            previousQueueWriter?.join()
            var saved: QueueCheckpoint? = null
            for (checkpoint in queueCheckpoints) {
                try {
                    if (persistQueueNow(checkpoint, saved)) saved = checkpoint
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    android.util.Log.w("LingerPlayback", "Queue checkpoint failed", error)
                }
            }
        }
        serviceScope.launch(Dispatchers.Main) {
            PlaybackPhysicalSource.changed.collect { onCurrentRouteChanged() }
        }
        serviceScope.launch {
            container.settingsRepository.settings.collect { settings ->
                gentleAudioProcessor.setSoftListening(settings.softListeningEnabled)
                autoCacheQuality = if (settings.streamCacheEnabled) QualityCodec.encode(settings.cacheQuality) else null
                captureLimit = (settings.cacheLimitMb * 1024L * 1024L / 8).coerceIn(0L, 128L * 1024 * 1024)
            }
        }
        queueRestoreJob = serviceScope.launch {
            try {
                previousQueueWriter?.join()
                restorePersistedQueue()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("LingerPlayback", "Could not restore the initial queue", error)
            }
            queueReady = true
            _initialQueueEmpty.value = exo.mediaItemCount == 0
            initialQueueRestored.complete(Unit)
        }
    }

    private suspend fun awaitLocalIndex() {
        localIndexObserver.start()
        localIndexReady.await()
    }

    private fun <T> waitOnLoader(block: suspend CoroutineScope.() -> T): T = try {
        runBlocking(serviceJob, block)
    } catch (error: InterruptedException) {
        throw InterruptedIOException("Playback load cancelled").apply { initCause(error) }
    } catch (error: CancellationException) {
        throw InterruptedIOException("Playback session ended").apply { initCause(error) }
    }

    private fun awaitStartupServer(): Boolean {
        val connection = container.connectionManager.state
        if (container.isLoggingOut.value) return false
        if (connection.value is ConnectionState.Checking) {
            container.requestServerConnection()
            waitOnLoader {
                withTimeoutOrNull(8_000L) {
                    combine(connection, container.isLoggingOut) { state, loggingOut ->
                        state !is ConnectionState.Checking || loggingOut
                    }.first { it }
                }
            }
        }
        return container.musicApi.isOnline && !container.isLoggingOut.value
    }

    private fun onCurrentRouteChanged() {
        val exo = player ?: return
        val item = exo.currentMediaItem ?: return
        if (!exo.isPlaying || container.isLoggingOut.value) return
        val token = PlaybackMediaItems.token(item) ?: return
        when (val route = PlaybackPhysicalSource.route(item)) {
            is PlaybackPhysicalSource.Route.Cached -> {
                val record = route.record
                if (touchedCacheToken == token && touchedCache?.filePath == record.filePath &&
                    touchedCache?.completedAt == record.completedAt) return
                touchedCacheToken = token
                touchedCache = record
                serviceScope.launch(Dispatchers.IO) {
                    try {
                        if (!container.isLoggingOut.value) {
                            container.dao.touchLocalAudio(record.fingerprint, record.kind, System.currentTimeMillis())
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("LingerPlayback", "Could not record cache access", error)
                    }
                }
            }
            PlaybackPhysicalSource.Route.Network -> queueSeparateCache(item, token)
            else -> Unit
        }
    }

    private fun queueSeparateCache(item: MediaItem, token: String) {
        val wanted = autoCacheQuality ?: return
        if (lastAutoCacheToken == token) return
        val encoding = item.localConfiguration?.uri?.takeIf { it.scheme == "linger" }?.getQueryParameter("q") ?: return
        if (encoding == wanted) return
        lastAutoCacheToken = token
        serviceScope.launch(Dispatchers.IO) {
            try {
                val entry = PlaybackMediaItems.toEntry(item)
                if (entry.origin == PlaybackOrigin.ONLINE) container.downloadManager.cachePlayedSong(entry.song, QualityCodec.decode(encoding))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("LingerPlayback", "Could not queue played-song cache", error)
            }
        }
    }

    private suspend fun invalidateAndRepair(
        record: LocalAudioEntity,
        entry: PlaybackEntry,
        session: com.linger.wear.data.network.ActiveSession?,
    ) {
        val removed = runCatching { container.cacheManager.invalidate(record) }.getOrDefault(false)
        if (!removed || record.source != LocalSource.MANUAL.name || session == null) return
        if (container.isLoggingOut.value || container.musicApi.session !== session) return
        runCatching { container.downloadManager.repairCache(entry.song, record.qualityEncoded) }
    }

    private fun skipBroken(exo: ExoPlayer): Boolean {
        val broken = exo.currentMediaItemIndex
        val next = exo.nextMediaItemIndex
        if (next == C.INDEX_UNSET || next == broken) {
            exo.pause()
            return false
        }
        val successorToken = PlaybackMediaItems.token(exo.getMediaItemAt(next))
        exo.removeMediaItem(broken)
        exo.seekToDefaultPosition(if (next > broken) next - 1 else next)
        autoSkippedToToken = successorToken
        exo.prepare()
        return true
    }

    private fun recordCompletedStream(completed: StreamCaptureStore.Completed) {
        serviceScope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) {
            val uri = completed.uri
            captureStore.publish(completed) { file, format ->
                if (container.isLoggingOut.value) return@publish false
                val songId = uri.getQueryParameter("sid") ?: return@publish false
                val fingerprint = uri.getQueryParameter("fp") ?: return@publish false
                val encoded = uri.getQueryParameter("q") ?: return@publish false
                val quality = QualityCodec.decode(encoded)
                val originalLossless = uri.getQueryParameter("ol") == "1"
                val originalBitrate = uri.getQueryParameter("ob")?.toIntOrNull()?.takeIf { it > 0 }
                val item = resolveToken(uri.getQueryParameter("token"))
                val song = item?.let(PlaybackMediaItems::toEntry)?.song ?: container.dao.song(songId)?.let { EntityMappers.run { it.toSong() } }
                withContext(kotlinx.coroutines.NonCancellable) {
                    if (container.dao.localAudio(fingerprint, "CACHE") != null) return@withContext false
                    if (!container.cacheManager.admitAudioLocked(
                            container.settingsRepository.current().cacheLimitMb, completed.size,
                        )
                    ) return@withContext false
                    val now = System.currentTimeMillis()
                    container.dao.insertLocalAudioIfAbsent(LocalAudioEntity(
                        fingerprint = fingerprint, kind = "CACHE",
                        effectiveBitrate = quality.effectiveBitrate(originalBitrate, originalLossless),
                        lossless = originalLossless && quality.isFullyOriginal,
                        format = format ?: "bin", filePath = file.absolutePath, size = completed.size,
                        lastAccess = now, source = LocalSource.STREAM.name, songId = songId,
                        qualityEncoded = encoded, completedAt = now,
                        songJson = song?.let { EntityMappers.encodeLocalSong(it) },
                    )) != -1L
                }
            }
        }
    }

    private suspend fun resolveToken(token: String?): MediaItem? {
        if (token == null) return null
        val (timeline, currentIndex) = withContext(Dispatchers.Main.immediate) {
            player?.let { it.currentTimeline to it.currentMediaItemIndex }
        } ?: return null
        val window = Timeline.Window()
        fun matchingItem(index: Int): MediaItem? = timeline.getWindow(index, window).mediaItem
            .takeIf { PlaybackMediaItems.token(it) == token }
        if (currentIndex in 0 until timeline.windowCount) matchingItem(currentIndex)?.let { return it }
        repeat(timeline.windowCount) { index ->
            if (index != currentIndex) matchingItem(index)?.let { return it }
        }
        return null
    }

    private suspend fun restorePersistedQueue() {
        val exo = player ?: return
        if (container.isLoggingOut.value || exo.mediaItemCount > 0) return
        val revision = queueRevision
        val queue = withContext(Dispatchers.IO) { container.dao.queue() } ?: return
        val preferences = container.settingsRepository.current()
        val (items, order) = withContext(Dispatchers.Default) {
            val quality = QualityCodec.encode(preferences.playQuality)
            val entries = EntityMappers.decodeQueueEntries(queue.songsJson)
            val items = entries.map { entry ->
                ensureActive()
                PlaybackMediaItems.build(this@PlaybackService, entry.copy(qualityEncoded = quality), container.musicApi)
            }
            items to PermutationShuffleOrder.fromCsv(queue.shuffleOrderCsv)
        }
        if (items.isEmpty() || exo.mediaItemCount > 0 || revision != queueRevision ||
            container.isLoggingOut.value
        ) return
        suppressQueuePersistence = true
        try {
            pendingShuffle = order?.takeIf { it.getLength() == items.size }
            exo.setMediaItems(items, queue.currentIndex.coerceIn(0, items.lastIndex), queue.positionMs.coerceAtLeast(0L))
            exo.shuffleModeEnabled = queue.shuffleEnabled
            exo.repeatMode = queue.repeatMode
            publishPlayOrder()
        } finally {
            suppressQueuePersistence = false
        }
    }

    private fun resumeFuture(): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        val job = serviceScope.launch {
            initialQueueRestored.await()
            future.setException(IllegalStateException("Initial playback queue already resolved"))
        }
        future.addListener({ if (future.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        job.invokeOnCompletion { if (it != null) future.cancel(false) }
        return future
    }

    private fun beginCurrentItem(item: MediaItem?) {
        lastSongId = item?.takeUnless(PlaybackMediaItems::isSaved)?.mediaId
        lastItemToken = PlaybackMediaItems.token(item)
        maxPositionMs = 0L
        lastDurationMs = item?.mediaMetadata?.durationMs ?: 0L
        scrobbled = false
        if (player?.isPlaying == true) maybeStartScrobble()
    }

    private fun maybeStartScrobble() {
        val id = lastSongId ?: return
        if (scrobbled) return
        val startedAt = System.currentTimeMillis()
        currentStartWallMs = startedAt
        scrobbled = true
        serviceScope.launch(Dispatchers.IO) { submitScrobble(id, false, startedAt) }
    }

    private fun finishPreviousItem(force: Boolean = false) {
        val id = lastSongId ?: return
        val startedAt = currentStartWallMs
        val played = if (force) maxOf(maxPositionMs, lastDurationMs) else maxPositionMs
        if (scrobbled && lastDurationMs > 0 && (played >= lastDurationMs / 2 || played >= 240_000)) {
            serviceScope.launch(Dispatchers.IO) { submitScrobble(id, true, startedAt) }
        }
        lastSongId = null
        lastItemToken = null
    }

    private suspend fun submitScrobble(id: String, submission: Boolean, startedAt: Long) {
        if (container.musicApi.isOnline && !container.isLoggingOut.value) {
            runCatching { container.musicApi.scrobble(id, submission, startedAt) }
        }
    }

    private fun enqueueItems(exo: ExoPlayer, items: List<MediaItem>, playNext: Boolean) {
        val count = exo.mediaItemCount
        val current = exo.currentMediaItemIndex
        val shuffle = exo.shuffleModeEnabled && count > 0
        val existingOrder = if (shuffle) queueShuffle(exo).indices else emptyList()
        var rawInsertion = count
        var orderInsertion = count
        if (playNext && current in 0 until count) {
            if (shuffle) {
                val firstUpcoming = existingOrder.indexOf(current) + 1
                orderInsertion = firstUpcoming
                for (position in firstUpcoming until count) {
                    val raw = existingOrder[position]
                    if (PlaybackMediaItems.queuedNext(exo.getMediaItemAt(raw))) {
                        orderInsertion = position + 1
                    }
                }
                rawInsertion = current + 1
                for (raw in rawInsertion until count) {
                    if (PlaybackMediaItems.queuedNext(exo.getMediaItemAt(raw))) rawInsertion = raw + 1
                }
            } else {
                rawInsertion = current + 1
                for (raw in rawInsertion until count) {
                    if (PlaybackMediaItems.queuedNext(exo.getMediaItemAt(raw))) rawInsertion = raw + 1
                }
            }
        }
        val order = if (shuffle) {
            PermutationShuffleOrder.insert(existingOrder, rawInsertion, orderInsertion, items.size)
        } else null
        pendingShuffle = null
        val wasSuppressed = suppressQueuePersistence
        suppressQueuePersistence = true
        try {
            exo.addMediaItems(rawInsertion, items)
            if (order != null) exo.setShuffleOrder(order)
            if (count == 0) {
                exo.prepare()
                exo.play()
            }
        } finally {
            suppressQueuePersistence = wasSuppressed
        }
        publishPlayOrder()
        persistQueue()
    }

    private fun applyPendingShuffleOrder() {
        val order = pendingShuffle ?: return
        val exo = player ?: return
        if (order.getLength() != exo.mediaItemCount) return
        pendingShuffle = null
        queueSnapshotDirty = true
        exo.setShuffleOrder(order)
    }

    private class QueueItems(timeline: Timeline) {
        val count = timeline.windowCount
        val json by lazy(LazyThreadSafetyMode.NONE) {
            val window = Timeline.Window()
            buildString {
                append('[')
                repeat(count) { index ->
                    if (index > 0) append(',')
                    append(PlaybackMediaItems.queueEntryJson(timeline.getWindow(index, window).mediaItem))
                }
                append(']')
            }
        }
    }

    private class QueueShuffle(val order: ShuffleOrder, val count: Int) {
        val indices: List<Int> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            if (order is PermutationShuffleOrder) order.indices() else collectShuffleIndices(order, count)
        }
        val csv: String by lazy(LazyThreadSafetyMode.NONE) {
            if (order is PermutationShuffleOrder) order.toCsv() else indices.joinToString(",")
        }
    }

    private fun queueShuffle(exo: ExoPlayer): QueueShuffle {
        val order = exo.shuffleOrder
        val count = exo.mediaItemCount
        return cachedShuffle?.takeIf { it.order === order && it.count == count }
            ?: QueueShuffle(order, count).also { cachedShuffle = it }
    }

    private fun publishPlayOrder() {
        val exo = player ?: return PlayOrder.clear()
        val count = exo.mediaItemCount
        val shuffle = if (exo.shuffleModeEnabled) queueShuffle(exo) else null
        if (publishedQueueCount == count && publishedShuffle === shuffle) return
        publishedQueueCount = count
        publishedShuffle = shuffle
        PlayOrder.publish(shuffle?.indices ?: rawQueueOrder(count))
        updateNextCover(exo)
    }

    private fun updateNextCover(player: Player) {
        val index = if (player.playWhenReady && player.playbackState == Player.STATE_READY &&
            player.repeatMode != Player.REPEAT_MODE_ONE
        ) {
            player.nextMediaItemIndex
        } else C.INDEX_UNSET
        nextCoverItem.value = if (index != C.INDEX_UNSET && index != player.currentMediaItemIndex) {
            player.getMediaItemAt(index)
        } else null
    }

    private fun startNextCoverPrefetch() {
        serviceScope.launch(Dispatchers.IO) {
            nextCoverItem.filterNotNull().first()
            val repository = container.artworkRepository
            combine(nextCoverItem, container.musicApi.activeSession, container.isLoggingOut, repository.playerArtworkVisible) {
                item, session, loggingOut, playerVisible ->
                if (item == null || loggingOut || !playerVisible) null else {
                    val source = repository.playbackCover(PlaybackMediaItems.toEntry(item))
                    source?.let { it to session.takeIf { source is ArtworkSource.Remote } }
                }
            }.distinctUntilChanged().collectLatest { request ->
                val source = request?.first ?: return@collectLatest
                delay(500)
                try {
                    repository.prefetch(source)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            }
        }
    }

    private data class QueueCheckpoint(
        val revision: Long,
        val items: QueueItems?,
        val shuffle: QueueShuffle?,
        val index: Int,
        val positionMs: Long,
        val shuffleEnabled: Boolean,
        val repeatMode: Int,
        val timestamp: Long,
    ) {
        fun sameResumeState(saved: QueueCheckpoint?): Boolean = saved != null && items === saved.items &&
            (items == null || (shuffle === saved.shuffle && index == saved.index &&
                positionMs == saved.positionMs && shuffleEnabled == saved.shuffleEnabled && repeatMode == saved.repeatMode))

        fun entity(): QueueEntity? = items?.let {
            QueueEntity(
                songsJson = it.json,
                currentIndex = index,
                positionMs = positionMs,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                shuffleOrderCsv = checkNotNull(shuffle).csv,
                updatedAt = timestamp,
            )
        }
    }

    private fun snapshotQueue(revision: Long): QueueCheckpoint? {
        val exo = player ?: return null
        val count = exo.mediaItemCount
        val items = if (count == 0) {
            cachedQueueItems = null
            cachedShuffle = null
            null
        } else cachedQueueItems?.takeIf { it.count == count }
            ?: QueueItems(exo.currentTimeline).also { cachedQueueItems = it }
        return QueueCheckpoint(
            revision, items, if (items == null) null else queueShuffle(exo),
            exo.currentMediaItemIndex.coerceIn(0, (count - 1).coerceAtLeast(0)),
            exo.currentPosition.coerceAtLeast(0L), exo.shuffleModeEnabled, exo.repeatMode,
            System.currentTimeMillis(),
        )
    }

    private fun schedulePositionCheckpoint() {
        if (!queueReady || suppressQueuePersistence || container.isLoggingOut.value) return
        positionCheckpointJob?.cancel()
        positionCheckpointJob = serviceScope.launch {
            delay(500L)
            positionCheckpointJob = null
            persistQueue()
        }
    }

    private fun persistQueue() {
        if (!queueReady || suppressQueuePersistence || container.isLoggingOut.value) return
        positionCheckpointJob?.cancel()
        positionCheckpointJob = null
        snapshotQueue(++queueRevision)?.let { queueCheckpoints.trySend(it) }
    }

    private suspend fun persistQueueNow(checkpoint: QueueCheckpoint, saved: QueueCheckpoint?): Boolean {
        if (checkpoint.revision != queueRevision || container.isLoggingOut.value) return false
        if (checkpoint.sameResumeState(saved)) return false
        val entity = checkpoint.entity()
        return queueWrite.withLock {
            if (checkpoint.revision != queueRevision || container.isLoggingOut.value) return@withLock false
            entity?.let { container.dao.saveQueue(it) } ?: container.dao.clearQueue()
            true
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistQueue()
        val exo = player
        if (exo?.playWhenReady == true &&
            (exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING) &&
            isPlaybackOngoing
        ) return
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        _initialQueueEmpty.value = false
        if (!container.isLoggingOut.value && (queueReady || (player?.mediaItemCount ?: 0) > 0)) {
            snapshotQueue(++queueRevision)?.let { queueCheckpoints.trySend(it) }
        }
        queueCheckpoints.close()
        retiringQueueWriter = queueWriter
        serviceScope.cancel()  
        captureStore.stop()
        player?.removeListener(listener)
        session?.release()
        session = null
        player?.release()
        player = null
        StreamCacheRegistry.discardActive = null
        PlaybackPhysicalSource.clear()
        PlayOrder.clear()
        super.onDestroy()
    }

    companion object {
        private val queueWrite = Mutex()
        private var retiringQueueWriter: Job? = null
        private val _initialQueueEmpty = MutableStateFlow(false)
        internal val initialQueueEmpty = _initialQueueEmpty.asStateFlow()

        private fun collectShuffleIndices(order: ShuffleOrder, count: Int): List<Int> {
            val values = ArrayList<Int>(count)
            var index = order.firstIndex
            while (index != C.INDEX_UNSET && values.size < count) {
                values.add(index)
                index = order.getNextIndex(index)
            }
            return if (values.size == count) values else (0 until count).toList()
        }

        const val ACTION_OPEN_PLAYER = "com.linger.wear.OPEN_PLAYER"
    }
}
