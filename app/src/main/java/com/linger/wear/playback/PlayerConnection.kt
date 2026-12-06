package com.linger.wear.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.linger.wear.R
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.core.model.PlayMode
import com.linger.wear.core.model.QualityCodec
import com.linger.wear.core.model.Song
import com.linger.wear.data.network.MusicApi
import com.linger.wear.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class PlaybackError { OFFLINE, FAILED }
enum class TrackDirection { FORWARD, BACKWARD }

@Immutable
data class PlayerUiState(
    val connected: Boolean = false,
    val queue: List<Song> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val showPause: Boolean = false,
    val durationMs: Long = 0,
    val playMode: PlayMode = PlayMode.SEQUENTIAL,
    val listLoop: Boolean = false,
    val volume: Float = 1f,
    val playbackError: PlaybackError? = null,
    internal val currentItemPreview: PlaybackEntry? = null,
    val playbackOrder: List<Int> = emptyList(),
    val sleepEndsAtMs: Long = 0L,
    val sleepFinishSong: Boolean = false,
    val sleepFadeLastThirty: Boolean = false,
    val queueEntries: List<PlaybackEntry> = emptyList(),
    val currentLocalUri: String? = null,
    val trackRevision: Long = 0L,
    val trackDirection: TrackDirection = TrackDirection.FORWARD,
) {
    val currentSong: Song? get() = queue.getOrNull(currentIndex)
    val currentEntry: PlaybackEntry? get() = queueEntries.getOrNull(currentIndex)
    val hasQueue: Boolean get() = queue.isNotEmpty()
}

@Immutable
data class PlayerProgress(
    val positionMs: Long = 0,
    val bufferedMs: Long = 0,
)

class PlayerConnection(
    private val context: Context,
    private val clearStoredQueue: suspend () -> Unit,
    private val api: MusicApi,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val _progress = MutableStateFlow(PlayerProgress())
    val progress: StateFlow<PlayerProgress> = _progress.asStateFlow()

    @Volatile
    private var shuffleCsv: String = ""

    private var sleepJob: Job? = null
    private var sleepFadeJob: Job? = null
    private val queueInsert = Mutex()
    private val queueWorker = Dispatchers.Default.limitedParallelism(1)
    @Volatile private var selectionRevision = 0L
    private val playing = MutableStateFlow(false)

    @Volatile
    private var finishAfterSong = false

    private var queueDirty = true
    private var queueGeneration = 0L
    private var queueJob: Job? = null
    private var decodingCount = 0
    private class DecodedQueue(
        val entries: List<PlaybackEntry> = emptyList(),
        val songs: List<Song> = emptyList(),
        val encodedEntries: List<String?> = emptyList(),
    )
    private var knownQueue = DecodedQueue()
    private var previewItem: MediaItem? = null
    private var fallbackOrderCount = -1
    private var fallbackOrderCsv: String? = null
    private var fallbackOrder: List<Int> = emptyList()

    private class QueueStart(val mode: PlayMode, val shuffle: PermutationShuffleOrder?, val loop: Boolean)
    private var pendingStart: QueueStart? = null

    private var trackRevision = 0L
    private var trackDirection = TrackDirection.FORWARD
    private var seekDirection: TrackDirection? = null

    @Volatile
    private var controller: MediaController? = null
    private var connection: CompletableDeferred<MediaController?>? = null

    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) invalidateQueue()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) playing.value = player.isPlaying
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_PLAYER_ERROR,
                )
            ) {
                refresh(player)
                return
            }
            if (pendingStart != null || !events.containsAny(
                    Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_VOLUME_CHANGED,
                )
            ) return
            val state = _state.value
            val count = player.mediaItemCount
            val index = if (count == 0) -1 else player.currentMediaItemIndex
            if (queueDirty || count != knownQueue.entries.size || index != state.currentIndex ||
                player.duration.coerceAtLeast(0) != state.durationMs
            ) {
                refresh(player)
                return
            }
            updateProgress(player)
            val volume = player.volume
            if (volume != state.volume) _state.value = state.copy(volume = volume)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (pendingStart == null && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                trackRevision++
                trackDirection = if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                    seekDirection ?: TrackDirection.FORWARD
                } else TrackDirection.FORWARD
            }
            if (finishAfterSong) completeSleepTimer()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (finishAfterSong && playbackState == Player.STATE_ENDED) completeSleepTimer()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val failure = when (error.errorCode) {
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                -> PlaybackError.OFFLINE

                else -> PlaybackError.FAILED
            }
            _state.value = _state.value.copy(playbackError = failure)
        }
    }

    init {
        scope.launch(Dispatchers.Main.immediate) { connect() }
        scope.launch(Dispatchers.Main) {
            PlayOrder.order.collect {
                val c = controller ?: return@collect
                if (c.isConnected && pendingStart == null && !queueDirty) {
                    val order = currentPlaybackOrder(c.mediaItemCount, _state.value.playMode)
                    if (_state.value.playbackOrder !== order) {
                        _state.value = _state.value.copy(playbackOrder = order)
                    }
                }
            }
        }
        scope.launch(Dispatchers.Main) {
            PlaybackPhysicalSource.changed.collect {
                val c = controller ?: return@collect
                if (c.isConnected && pendingStart == null && !queueDirty) {
                    val uri = currentLocalUri(c.currentMediaItem, _state.value.currentEntry)
                    if (_state.value.currentLocalUri != uri) _state.value = _state.value.copy(currentLocalUri = uri)
                }
            }
        }
        scope.launch(Dispatchers.Main) {
            combine(playing, _progress.subscriptionCount) { active, subscribers -> active && subscribers > 0 }
                .distinctUntilChanged().collectLatest { poll ->
                    if (!poll) return@collectLatest
                    while (isActive) {
                        val c = controller
                        if (c != null && c.isConnected && pendingStart == null && c.isPlaying) {
                            updateProgress(c)
                            val duration = c.duration.coerceAtLeast(0)
                            if (!queueDirty && _state.value.durationMs != duration) {
                                _state.value = _state.value.copy(durationMs = duration)
                            }
                        }
                        delay(500L)
                    }
                }
        }
    }

    private fun connect(): CompletableDeferred<MediaController?> {
        connection?.let { return it }
        val ready = CompletableDeferred<MediaController?>().also { connection = it }
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(disconnected: MediaController) {
                    if (controller !== disconnected) return
                    disconnected.removeListener(listener)
                    controller = null
                    connection = null
                    playing.value = false
                    invalidateQueue()
                    _state.value = _state.value.copy(connected = false)
                }
            })
            .buildAsync()
        future.addListener(
            {
                val active = runCatching { future.get() }.getOrNull()?.takeIf { it.isConnected }
                if (active == null) {
                    connection = null
                } else {
                    controller = active
                    active.addListener(listener)
                    playing.value = active.isPlaying
                    refresh(active)
                }
                ready.complete(active)
            },
            ContextCompat.getMainExecutor(context),
        )
        return ready
    }

    internal suspend fun awaitInitialQueue() {
        if (requireController() == null) return
        combine(state, PlaybackService.initialQueueEmpty) { player, empty ->
            !player.connected || player.currentEntry != null || player.currentItemPreview != null || empty
        }.first { it }
    }

    private suspend fun requireController(): MediaController? = withContext(Dispatchers.Main.immediate) {
        controller?.takeIf { it.isConnected } ?: connect().await()?.takeIf { it.isConnected }
    }

    private fun invalidateQueue() {
        queueDirty = true
        queueGeneration++
        queueJob?.cancel()
        queueJob = null
    }

    private fun decodeQueue(c: Player, count: Int) {
        val timeline = c.currentTimeline
        val generation = queueGeneration
        val previous = knownQueue
        decodingCount = count
        queueJob = scope.launch(Dispatchers.Main) {
            val decoded = withContext(queueWorker) {
                val window = Timeline.Window()
                var firstChanged = 0
                if (previous.entries.size == count) {
                    while (firstChanged < count) {
                        ensureActive()
                        val item = timeline.getWindow(firstChanged, window).mediaItem
                        val encoded = PlaybackMediaItems.entryJson(item)
                        if (encoded == null || encoded != previous.encodedEntries[firstChanged]) break
                        firstChanged++
                    }
                    if (firstChanged == count) return@withContext previous
                }
                val entries = ArrayList<PlaybackEntry>(count)
                val songs = ArrayList<Song>(count)
                val encodedEntries = ArrayList<String?>(count)
                for (index in 0 until count) {
                    ensureActive()
                    val encoded: String?
                    val entry: PlaybackEntry
                    if (index < firstChanged) {
                        encoded = previous.encodedEntries[index]
                        entry = previous.entries[index]
                    } else {
                        val item = timeline.getWindow(index, window).mediaItem
                        encoded = PlaybackMediaItems.entryJson(item)
                        entry = if (encoded != null && encoded == previous.encodedEntries.getOrNull(index)) {
                            previous.entries[index]
                        } else PlaybackMediaItems.toEntry(item)
                    }
                    entries.add(entry)
                    songs.add(entry.song)
                    encodedEntries.add(encoded)
                }
                DecodedQueue(entries, songs, encodedEntries)
            }
            val active = controller
            if (generation != queueGeneration || pendingStart != null || active == null ||
                active !== c || !active.isConnected
            ) return@launch
            queueJob = null
            if (c.mediaItemCount == count) {
                knownQueue = decoded
                queueDirty = false
            }
            refresh(c)
        }
    }

    private fun refresh(c: Player) {
        if (pendingStart != null) {
            if (!_state.value.connected) _state.value = _state.value.copy(connected = true)
            return
        }
        val count = c.mediaItemCount
        if (queueJob != null && decodingCount != count) invalidateQueue()
        if (count == 0) {
            if (knownQueue.entries.isNotEmpty()) knownQueue = DecodedQueue()
            queueDirty = false
        } else if (queueDirty || knownQueue.entries.size != count) {
            val current = _state.value
            if (current.currentEntry == null) {
                val item = c.currentMediaItem
                val preview = if (item === previewItem) current.currentItemPreview
                    else item?.let(PlaybackMediaItems::toEntry)
                previewItem = item
                if (preview != null) {
                    updateProgress(c)
                    _state.value = current.copy(
                        connected = true,
                        currentItemPreview = preview,
                        currentLocalUri = currentLocalUri(item, preview),
                        isPlaying = c.isPlaying,
                        showPause = showPause(c),
                        durationMs = c.duration.coerceAtLeast(0),
                        playMode = playMode(c),
                        listLoop = c.repeatMode == Player.REPEAT_MODE_ALL,
                        volume = c.volume,
                        playbackError = if (c.playerError == null) null else current.playbackError,
                        trackRevision = trackRevision,
                        trackDirection = trackDirection,
                    )
                }
            }
            if (queueJob == null) decodeQueue(c, count)
            if (!_state.value.connected) _state.value = _state.value.copy(connected = true)
            return
        }
        previewItem = null
        val mode = playMode(c)
        updateProgress(c)
        val index = if (count == 0) -1 else c.currentMediaItemIndex
        val localUri = currentLocalUri(c.currentMediaItem, knownQueue.entries.getOrNull(index))
        _state.value = _state.value.copy(
            connected = true,
            queue = knownQueue.songs,
            queueEntries = knownQueue.entries,
            currentLocalUri = localUri,
            currentIndex = index,
            isPlaying = c.isPlaying,
            showPause = showPause(c),
            durationMs = c.duration.coerceAtLeast(0),
            playMode = mode,
            listLoop = c.repeatMode == Player.REPEAT_MODE_ALL,
            volume = c.volume,
            playbackError = if (c.playerError == null) null else _state.value.playbackError,
            currentItemPreview = null,
            playbackOrder = currentPlaybackOrder(count, mode),
            trackRevision = trackRevision,
            trackDirection = trackDirection,
        )
    }

    private fun playMode(c: Player): PlayMode = when {
        c.repeatMode == Player.REPEAT_MODE_ONE -> PlayMode.REPEAT_ONE
        c.shuffleModeEnabled -> PlayMode.SHUFFLE
        else -> PlayMode.SEQUENTIAL
    }

    private fun updateProgress(c: Player) {
        _progress.value = PlayerProgress(
            positionMs = c.currentPosition.coerceAtLeast(0),
            bufferedMs = c.bufferedPosition.coerceAtLeast(0),
        )
    }

    private fun currentLocalUri(item: MediaItem?, entry: PlaybackEntry?): String? = when {
        item == null -> null
        entry?.origin == PlaybackOrigin.SAVED -> entry.localUri?.let(PlaybackLocalIndex::localUri)?.toString()
        else -> (PlaybackPhysicalSource.route(item) as? PlaybackPhysicalSource.Route.Cached)?.uri?.toString()
    }

    private fun currentPlaybackOrder(count: Int, mode: PlayMode): List<Int> {
        val serviceOrder = PlayOrder.order.value
        if (serviceOrder.size == count) return serviceOrder

        val csv = if (mode == PlayMode.SHUFFLE) shuffleCsv else null
        if (count != fallbackOrderCount || csv != fallbackOrderCsv) {
            fallbackOrder = playbackOrderFor(count, csv)
            fallbackOrderCount = count
            fallbackOrderCsv = csv
        }
        return fallbackOrder
    }

    private fun playbackOrderFor(count: Int, csv: String?): List<Int> {
        if (count <= 0) return emptyList()
        val order = csv?.let { PermutationShuffleOrder.fromCsv(it) }
        return order?.takeIf { it.getLength() == count }?.indices() ?: rawQueueOrder(count)
    }

    suspend fun reorderQueueTo(rawOrder: List<Int>, startIndex: Int = 0) {
        val c = requireController() ?: return
        withContext(Dispatchers.Main) {
            val count = c.mediaItemCount
            if (count == 0 || rawOrder.size != count || rawOrder.distinct().size != count) return@withContext
            if (rawOrder.any { it !in 0 until count }) return@withContext
            if (rawOrder == _state.value.playbackOrder) return@withContext
            if (c.shuffleModeEnabled) {
                sendShuffleOrder(rawOrder.joinToString(","))
                refresh(c)
                return@withContext
            }
            val wasPlaying = c.isPlaying
            val firstChanged = rawOrder.indices.firstOrNull { rawOrder[it] != it } ?: return@withContext
            val lastChanged = rawOrder.indices.last { rawOrder[it] != it }
            invalidateQueue()
            when {
                rawOrder[lastChanged] == firstChanged &&
                    (firstChanged until lastChanged).all { rawOrder[it] == it + 1 } ->
                    c.moveMediaItem(firstChanged, lastChanged)
                rawOrder[firstChanged] == lastChanged &&
                    (firstChanged + 1..lastChanged).all { rawOrder[it] == it - 1 } ->
                    c.moveMediaItem(lastChanged, firstChanged)
                else -> {
                    val order = (0 until count).toMutableList()
                    rawOrder.forEachIndexed { destination, raw ->
                        if (order[destination] != raw) {
                            val source = order.indexOf(raw)
                            c.moveMediaItem(source, destination)
                            order.add(destination, order.removeAt(source))
                        }
                    }
                }
            }
            if (wasPlaying && !c.isPlaying) c.play()
            sendShuffleOrder((0 until count).joinToString(","))
            refresh(c)
        }
    }

    fun setSleepTimer(minutes: Int, finishSong: Boolean, fadeLastThirty: Boolean = false) {
        sleepJob?.cancel()
        sleepFadeJob?.cancel()
        finishAfterSong = false
        scope.launch(Dispatchers.Main.immediate) { sendAudioEffects(false, 0L, 0L) }
        if (minutes <= 0) {
            _state.value = _state.value.copy(
                sleepEndsAtMs = 0L,
                sleepFinishSong = finishSong,
                sleepFadeLastThirty = false,
            )
            return
        }
        val endsAt = System.currentTimeMillis() + minutes * 60_000L
        val fadeStart = endsAt - 30_000L
        _state.value = _state.value.copy(
            sleepEndsAtMs = endsAt,
            sleepFinishSong = finishSong,
            sleepFadeLastThirty = fadeLastThirty,
        )
        if (fadeLastThirty && !finishSong) {
            sleepFadeJob = scope.launch {
                delay((fadeStart - System.currentTimeMillis()).coerceAtLeast(0L))
                withContext(Dispatchers.Main.immediate) {
                    sendAudioEffects(false, fadeStart, endsAt)
                }
            }
        }
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            if (finishSong) {
                withContext(Dispatchers.Main.immediate) {
                    finishAfterSong = true
                    if (controller?.playbackState == Player.STATE_ENDED) {
                        completeSleepTimer()
                        return@withContext
                    }
                    if (fadeLastThirty) {
                        val remaining = (controller?.duration ?: 0L) - (controller?.currentPosition ?: 0L)
                        val stopAt = System.currentTimeMillis() + remaining.coerceAtLeast(0L)
                        sendAudioEffects(false, stopAt - 30_000L, stopAt)
                    }
                }
            } else {
                withContext(Dispatchers.Main.immediate) {
                    sendAudioEffects(false, 0L, 0L)
                    controller?.pause()
                }
                _state.value = _state.value.copy(
                    sleepEndsAtMs = 0L,
                    sleepFinishSong = false,
                    sleepFadeLastThirty = false,
                )
            }
        }
    }

    private fun completeSleepTimer() {
        finishAfterSong = false
        sleepFadeJob?.cancel()
        scope.launch(Dispatchers.Main.immediate) { sendAudioEffects(false, 0L, 0L) }
        controller?.pause()
        _state.value = _state.value.copy(sleepEndsAtMs = 0L, sleepFinishSong = false, sleepFadeLastThirty = false)
    }

    private suspend fun sendAudioEffects(softListening: Boolean, fadeStartMs: Long, fadeEndMs: Long) {
        val c = requireController() ?: return
        val args = Bundle().apply {
            putBoolean(PlaybackCommands.KEY_SOFT_LISTENING, settings.current().softListeningEnabled)
            putLong(PlaybackCommands.KEY_FADE_START_MS, fadeStartMs)
            putLong(PlaybackCommands.KEY_FADE_END_MS, fadeEndMs)
        }
        runCatching { c.sendCustomCommand(PlaybackCommands.setAudioEffects, args).await() }
    }

    suspend fun playSongs(songs: List<Song>, startIndex: Int = 0, autoplay: Boolean = true) {
        if (songs.isEmpty()) return
        startQueue(songs.size, startIndex, autoplay) { index -> PlaybackEntry(songs[index]) }
    }

    suspend fun playEntries(entries: List<PlaybackEntry>, startIndex: Int = 0, autoplay: Boolean = true) {
        if (entries.isEmpty()) return
        startQueue(entries.size, startIndex, autoplay, entries::get)
    }

    private suspend fun startQueue(
        count: Int,
        startIndex: Int,
        autoplay: Boolean,
        entryAt: (Int) -> PlaybackEntry,
    ) = withContext(Dispatchers.Main.immediate) {
        val revision = ++selectionRevision
        pendingStart = null
        val c = requireController()
        if (revision != selectionRevision) return@withContext
        if (c == null) {
            LingerToastBus.post(context.lingerString(R.string.backend_playback_service_unavailable))
            return@withContext
        }
        val preferences = settings.current()
        val index = startIndex.coerceIn(0, count - 1)
        val (entries, songs, shuffle) = withContext(queueWorker) {
            if (revision != selectionRevision) return@withContext null
            val entries = ArrayList<PlaybackEntry>(count)
            val songs = ArrayList<Song>(count)
            repeat(count) { position ->
                ensureActive()
                if (revision != selectionRevision) return@withContext null
                val entry = entryAt(position)
                entries.add(entry)
                songs.add(entry.song)
            }
            Triple(entries, songs, PermutationShuffleOrder.create(count, index))
        } ?: return@withContext
        if (revision != selectionRevision || !c.isConnected) return@withContext
        val request = QueueStart(
            mode = preferences.playMode,
            shuffle = shuffle.takeIf { preferences.playMode == PlayMode.SHUFFLE },
            loop = preferences.listLoop && preferences.playMode != PlayMode.REPEAT_ONE,
        )
        pendingStart = request
        invalidateQueue()
        publishPendingStart(entries, songs, index, autoplay, request)
        try {
            val (items, shuffleOrder, installedQueue) = withContext(queueWorker) {
                if (revision != selectionRevision) return@withContext null
                val quality = QualityCodec.encode(preferences.playQuality)
                val installedEntries = ArrayList<PlaybackEntry>(entries.size)
                val encodedEntries = ArrayList<String?>(entries.size)
                val items = entries.map { entry ->
                    ensureActive()
                    if (revision != selectionRevision) return@withContext null
                    val installed = if (entry.qualityEncoded != null) entry else entry.copy(qualityEncoded = quality)
                    val item = PlaybackMediaItems.build(context, installed, api)
                    installedEntries.add(installed)
                    encodedEntries.add(PlaybackMediaItems.entryJson(item))
                    item
                }
                if (revision != selectionRevision) return@withContext null
                Triple(items, shuffle.toCsv(), DecodedQueue(installedEntries, songs, encodedEntries))
            } ?: return@withContext
            if (pendingStart !== request || revision != selectionRevision || !c.isConnected) return@withContext
            val desired = _state.value
            c.setMediaItems(items, desired.currentIndex, 0)
            c.repeatMode = repeatFor(preferences.playMode, preferences.listLoop)
            sendShuffleOrder(c, shuffleOrder)
            c.shuffleModeEnabled = request.shuffle != null
            c.playWhenReady = desired.showPause
            c.prepare()
            knownQueue = installedQueue
            pendingStart = null
            refresh(c)
        } finally {
            if (pendingStart === request) {
                pendingStart = null
                if (c.isConnected) refresh(c)
            }
        }
    }

    private fun publishPendingStart(
        entries: List<PlaybackEntry>,
        songs: List<Song>,
        index: Int,
        autoplay: Boolean,
        request: QueueStart,
    ) {
        trackRevision++
        trackDirection = TrackDirection.FORWARD
        _progress.value = PlayerProgress()
        _state.value = _state.value.copy(
            trackRevision = trackRevision,
            trackDirection = trackDirection,
            queue = songs,
            queueEntries = entries,
            currentItemPreview = null,
            currentIndex = index,
            currentLocalUri = null,
            isPlaying = autoplay,
            showPause = autoplay,
            durationMs = entries[index].song.durationMs,
            playMode = request.mode,
            listLoop = request.loop,
            playbackOrder = request.shuffle?.indices() ?: rawQueueOrder(entries.size),
            playbackError = null,
        )
    }

    fun playNext(entry: PlaybackEntry, confirmation: String) {
        scope.launch(Dispatchers.Main.immediate) {
            queueInsert.withLock {
                val c = requireController()
                if (c == null || !c.isConnected) {
                    LingerToastBus.post(context.lingerString(R.string.backend_playback_service_unavailable))
                    return@withLock
                }
                val inserted = try {
                    val quality = settings.current().playQuality
                    val item = withContext(Dispatchers.IO) {
                        PlaybackMediaItems.build(context, listOf(entry.copy(queuedNext = true)), quality, api)
                            .single().toBundleIncludeLocalConfiguration()
                    }
                    val args = Bundle().apply {
                        putParcelableArrayList(PlaybackCommands.KEY_ITEMS, arrayListOf(item))
                        putBoolean(PlaybackCommands.KEY_PLAY_NEXT, true)
                    }
                    c.sendCustomCommand(PlaybackCommands.enqueue, args).await().resultCode == SessionResult.RESULT_SUCCESS
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                LingerToastBus.post(if (inserted) confirmation else context.lingerString(R.string.backend_playback_failed))
            }
        }
    }

    private fun showPause(c: Player): Boolean = c.playWhenReady &&
        (c.playbackState == Player.STATE_READY || c.playbackState == Player.STATE_BUFFERING)

    fun toggle() {
        if (pendingStart != null) {
            val current = _state.value
            _state.value = current.copy(isPlaying = !current.showPause, showPause = !current.showPause)
            return
        }
        val c = controller ?: return
        if (showPause(c)) {
            c.pause()
        } else {
            ensurePrepared(c)
            c.play()
        }
    }

    fun play() {
        val c = controller ?: return
        ensurePrepared(c)
        c.play()
    }

    fun pause() {
        controller?.pause()
    }

    fun next() = skip(TrackDirection.FORWARD)

    fun previous() = skip(TrackDirection.BACKWARD)

    private fun skip(direction: TrackDirection) {
        val forward = direction == TrackDirection.FORWARD
        val starting = pendingStart
        if (starting != null) {
            val current = _state.value
            val index = current.currentIndex
            val count = current.queue.size
            val target = when {
                starting.shuffle != null -> {
                    val adjacent = if (forward) starting.shuffle.getNextIndex(index)
                        else starting.shuffle.getPreviousIndex(index)
                    if (adjacent != -1 || !starting.loop) adjacent
                    else if (forward) starting.shuffle.getFirstIndex() else starting.shuffle.getLastIndex()
                }
                forward -> if (index + 1 < count) index + 1 else if (starting.loop) 0 else -1
                else -> if (index > 0) index - 1 else if (starting.loop) count - 1 else -1
            }
            if (target in 0 until count && target != index) {
                trackRevision++
                trackDirection = direction
                _state.value = current.copy(
                    currentIndex = target,
                    durationMs = current.queue[target].durationMs,
                    trackRevision = trackRevision,
                    trackDirection = direction,
                )
            }
            return
        }
        val c = controller?.takeIf { it.isConnected } ?: return
        val currentIndex = c.currentMediaItemIndex
        val target = when {
            !forward && c.currentPosition > 5_000 -> currentIndex
            forward -> c.nextMediaItemIndex
            else -> c.previousMediaItemIndex
        }
        if (target !in 0 until c.mediaItemCount) return
        withSeekDirection(direction) { c.seekTo(target, 0) }
        ensurePrepared(c)
    }

    private inline fun withSeekDirection(direction: TrackDirection, seek: () -> Unit) {
        seekDirection = direction
        try {
            seek()
        } finally {
            seekDirection = null
        }
    }

    private fun ensurePrepared(c: MediaController) {
        if (c.playbackState == Player.STATE_IDLE || c.playerError != null) c.prepare()
    }

    fun seekTo(positionMs: Long) {
        val c = controller ?: return
        c.seekTo(positionMs.coerceIn(0L, endLimit(c)))
    }

    fun seekBy(deltaMs: Long) {
        val c = controller ?: return
        c.seekTo((c.currentPosition + deltaMs).coerceIn(0L, endLimit(c)))
    }

    private fun endLimit(c: MediaController): Long {
        val duration = c.duration
        return if (duration > 0) (duration - 1_500L).coerceAtLeast(0L) else Long.MAX_VALUE
    }

    fun setVolume(volume: Float) {
        controller?.volume = volume.coerceIn(0f, 1f)
    }

    fun playAt(index: Int) {
        val c = controller ?: return
        if (index !in 0 until c.mediaItemCount) return
        ensurePrepared(c)
        c.seekToDefaultPosition(index)
        c.play()
    }

    suspend fun setPlayMode(mode: PlayMode): Boolean {
        val c = requireController() ?: return false
        var listLoop = settings.current().listLoop
        if (mode == PlayMode.REPEAT_ONE) {
            listLoop = false
            settings.setListLoop(false)
        }
        settings.setPlayMode(mode)
        withContext(Dispatchers.Main) {
            c.repeatMode = repeatFor(mode, listLoop)
            if (mode == PlayMode.SHUFFLE) {
                sendShuffleOrder(
                    PermutationShuffleOrder.create(
                        c.mediaItemCount,
                        c.currentMediaItemIndex,
                    ).toCsv()
                )
                c.shuffleModeEnabled = true
            } else {
                c.shuffleModeEnabled = false
            }
            refresh(c)
        }
        return true
    }

    suspend fun setListLoop(enabled: Boolean): Boolean {
        val c = requireController() ?: return false
        var mode = settings.current().playMode
        if (enabled && mode == PlayMode.REPEAT_ONE) {
            mode = PlayMode.SEQUENTIAL
            settings.setPlayMode(mode)
        }
        settings.setListLoop(enabled)
        withContext(Dispatchers.Main) {
            c.repeatMode = repeatFor(mode, enabled)
            refresh(c)
        }
        return true
    }

    suspend fun moveQueueItem(from: Int, to: Int) {
        val c = requireController() ?: return
        if (from == to) return
        withContext(Dispatchers.Main) {
            c.moveMediaItem(from, to)
            sendShuffleOrder(
                PermutationShuffleOrder.create(
                    c.mediaItemCount,
                    c.currentMediaItemIndex,
                ).toCsv()
            )
            refresh(c)
        }
    }

    fun removeQueueItem(index: Int) {
        controller?.removeMediaItem(index)
    }

    fun clearQueue() {
        controller?.clearMediaItems()
    }

    suspend fun stopAndClear() {
        val cleared = withContext(Dispatchers.Main.immediate) {
            selectionRevision++
            pendingStart = null
            sleepJob?.cancel()
            sleepFadeJob?.cancel()
            finishAfterSong = false
            scope.launch(Dispatchers.Main.immediate) { sendAudioEffects(false, 0L, 0L) }
            _state.value = _state.value.copy(
                sleepEndsAtMs = 0L,
                sleepFinishSong = false,
                sleepFadeLastThirty = false,
            )
            val c = requireController() ?: return@withContext false
            try {
                if (c.sendCustomCommand(PlaybackCommands.stopAndClear, Bundle.EMPTY).await().resultCode ==
                    SessionResult.RESULT_SUCCESS
                ) return@withContext true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            c.stop()
            c.clearMediaItems()
            false
        }
        if (!cleared) withContext(Dispatchers.IO) { clearStoredQueue() }
    }

    private fun repeatFor(mode: PlayMode, listLoop: Boolean): Int = when {
        mode == PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
        listLoop -> Player.REPEAT_MODE_ALL
        else -> Player.REPEAT_MODE_OFF
    }

    private suspend fun sendShuffleOrder(csv: String) {
        val c = controller ?: return
        try {
            sendShuffleOrder(c, csv).await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    private fun sendShuffleOrder(c: MediaController, csv: String): ListenableFuture<SessionResult> {
        shuffleCsv = csv
        val args = Bundle().apply { putString(PlaybackCommands.KEY_SHUFFLE_CSV, csv) }
        return c.sendCustomCommand(PlaybackCommands.setShuffleOrder, args)
    }

    private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { cont ->
        addListener(
            {
                try {
                    cont.resume(get())
                } catch (error: Throwable) {
                    cont.resumeWithException(error)
                }
            },
            MoreExecutors.directExecutor(),
        )
        cont.invokeOnCancellation { cancel(false) }
    }
}
