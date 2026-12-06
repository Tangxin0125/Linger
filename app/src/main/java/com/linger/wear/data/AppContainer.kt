package com.linger.wear.data

import android.content.Context
import android.os.SystemClock
import androidx.work.WorkManager
import com.linger.wear.R
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.data.cache.CacheManager
import com.linger.wear.data.cache.StreamCacheRegistry
import com.linger.wear.data.db.LingerDao
import com.linger.wear.data.db.LingerDatabase
import com.linger.wear.data.download.DownloadManager
import com.linger.wear.data.download.TransferTransactions
import com.linger.wear.data.image.ArtworkRepository
import com.linger.wear.data.image.PaletteRepository
import com.linger.wear.data.network.ConnectionManager
import com.linger.wear.data.network.HighBandwidthNetwork
import com.linger.wear.data.network.MusicApi
import com.linger.wear.data.network.NetworkModule
import com.linger.wear.data.repo.MusicRepository
import com.linger.wear.data.settings.CredentialCipher
import com.linger.wear.data.settings.SettingsRepository
import com.linger.wear.data.storage.AudioFileStore
import com.linger.wear.data.storage.DownloadedFileStore
import com.linger.wear.data.storage.LingerPaths
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.playback.PlayerConnection
import com.linger.wear.playback.StreamCaptureStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal data class OfflineLibrary(
    val entries: List<PlaybackEntry>,
    val savedScanFailed: Boolean,
)

class AppContainer(val context: Context) {
    val applicationContext: Context = context.applicationContext
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val paths = LingerPaths(applicationContext)
    val credentialCipher = CredentialCipher()
    val settingsRepository = SettingsRepository(applicationContext, credentialCipher)
    val database: LingerDatabase by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LingerDatabase.build(applicationContext)
    }
    val dao: LingerDao by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { database.dao() }

    val networkModule: NetworkModule by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        NetworkModule(applicationContext)
    }
    val highBandwidthNetwork: HighBandwidthNetwork by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        HighBandwidthNetwork(applicationContext)
    }
    val musicApi = MusicApi()
    val connectionManager = ConnectionManager(
        context = applicationContext,
        settingsRepository = settingsRepository,
        musicApi = musicApi,
        okHttpClient = { networkModule.baseClient },
        prepareLibrary = { musicRepository.clearServerCatalogue() },
    )

    val artworkRepository: ArtworkRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ArtworkRepository(applicationContext, musicApi, paths, { networkModule.baseClient }) {
            settingsRepository.settings.value.serverAccountId
        }
    }
    val paletteRepository: PaletteRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PaletteRepository()
    }
    val musicRepository: MusicRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        MusicRepository(applicationContext, musicApi, database, settingsRepository)
    }
    val audioFileStore: AudioFileStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AudioFileStore(applicationContext, paths)
    }
    val downloadedFileStore: DownloadedFileStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DownloadedFileStore(applicationContext, dao, applicationScope)
    }
    internal val offlineLibrary by lazy {
        combine(musicRepository.observeCachedEntries(), downloadedFileStore.snapshots) { cached, saved ->
            if (saved.files == null && !saved.failed) return@combine null
            val entries = LinkedHashMap<String, PlaybackEntry>()
            cached.forEach { entries[it.song.id] = it }
            saved.files.orEmpty().forEach { entries[it.song.id] = it.savedEntry(fromSavedSongsPage = false) }
            OfflineLibrary(entries.values.toList(), saved.failed && saved.files == null)
        }.flowOn(Dispatchers.Default)
            .stateIn(applicationScope, SharingStarted.WhileSubscribed(2_000, 0), null)
    }

    val cacheManager: CacheManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CacheManager(
            database = database,
            paths = paths,
            artworkRepository = artworkRepository,
            paletteRepository = paletteRepository,
            applicationScope = applicationScope,
            beforeClearAudio = { collectionCache.stopAll(discardSnapshots = true) },
        )
    }
    internal val collectionCache by lazy { com.linger.wear.data.download.CollectionCache(this) }
    val downloadManager: DownloadManager by lazy {
        DownloadManager(
            context = applicationContext,
            api = musicApi,
            dao = dao,
            settings = settingsRepository,
        )
    }
    val playerConnection: PlayerConnection by lazy {
        PlayerConnection(
            context = applicationContext,
            clearStoredQueue = { dao.clearQueue() },
            api = musicApi,
            settings = settingsRepository,
            scope = applicationScope,
        )
    }

    private val loggingOut = MutableStateFlow(false)
    val isLoggingOut = loggingOut.asStateFlow()

    fun logOut() {
        if (!loggingOut.compareAndSet(false, true)) return
        applicationScope.launch(Dispatchers.Main.immediate) {
            var failed = false
            suspend fun cleanup(block: suspend () -> Unit) {
                try { block() } catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    android.util.Log.w("LingerLogout", "Cleanup failed", error)
                    failed = true
                }
            }
            try {
                connectionManager.invalidateSession()
                musicApi.forgetArtworkServer()
                cleanup { collectionCache.stopAll(discardSnapshots = true) }
                cleanup { withTimeoutOrNull(8000) { downloadManager.cancelAll() } ?: run { failed = true } }
                cleanup { withTimeoutOrNull(5000) { playerConnection.stopAndClear() } ?: run { failed = true } }
                cleanup { settingsRepository.clearCredentials() }
                cleanup { cacheManager.clearAllForLogout() }
                cleanup { musicRepository.clearServerCatalogue() }
            } finally {
                loggingOut.value = false
                if (failed) LingerToastBus.post(context.lingerString(R.string.backend_logout_cleanup_failed))
            }
        }
    }

    private val activityStarting = CompletableDeferred<Unit>()
    private val firstUiFrame = CompletableDeferred<Unit>()
    private val startupConnectionReady = CompletableDeferred<Unit>()

    @Volatile private var lastUserInteractionMs = -MAINTENANCE_QUIET_MS

    internal fun onActivityStarting() { activityStarting.complete(Unit) }
    internal fun onFirstUiFrame() { firstUiFrame.complete(Unit) }
    internal fun noteUserInteraction() { lastUserInteractionMs = SystemClock.uptimeMillis() }
    internal fun requestServerConnection() { startupConnectionReady.complete(Unit) }

    internal fun start() {
        settingsRepository.start(applicationScope)
        applicationScope.launch {
            val settings = settingsRepository.current()
            if (settings.isConfigured) {
                val waitForReveal = withTimeoutOrNull(350L) {
                    select {
                        startupConnectionReady.onAwait { false }
                        activityStarting.onAwait { true }
                    }
                } == true
                if (waitForReveal) withTimeoutOrNull(2_400L) { startupConnectionReady.await() }
            }
            connectionManager.start(applicationScope)
        }
        applicationScope.launch(Dispatchers.IO) {
            settingsRepository.loaded.first { it }
            withTimeoutOrNull(3_000L) { firstUiFrame.await() }
            delay(2_500L)
            runMaintenance("work scheduling") { WorkManager.getInstance(applicationContext) }
            val maintenanceDeadline = SystemClock.uptimeMillis() + MAINTENANCE_MAX_DEFER_MS
            awaitQuietWindow(maintenanceDeadline)
            runMaintenance("transfer recovery") { TransferTransactions.recover(this@AppContainer) }
            awaitQuietWindow(maintenanceDeadline)
            runMaintenance("stale capture cleanup") { StreamCaptureStore.purgeStaleFiles(paths.streamCacheDir) }
            awaitQuietWindow(maintenanceDeadline)
            runMaintenance("legacy stream cleanup") {
                StreamCacheRegistry.mutation.withLock { cacheManager.purgeLegacyStreamRecords() }
            }
            settingsRepository.settings
                .map { it.cacheLimitMb }
                .distinctUntilChanged()
                .collect { limitMb ->
                    awaitQuietWindow(SystemClock.uptimeMillis() + MAINTENANCE_MAX_DEFER_MS)
                    if (settingsRepository.settings.value.cacheLimitMb != limitMb) return@collect
                    runMaintenance("artwork cache limit") { artworkRepository.updateCacheLimit(limitMb) }
                    runMaintenance("audio cache limit") { cacheManager.enforceLimit(limitMb) }
                }
        }
    }

    internal suspend fun awaitPlayerFrostIdle() = awaitQuietWindow(Long.MAX_VALUE)

    private suspend fun awaitQuietWindow(deadlineMs: Long) {
        while (true) {
            val now = SystemClock.uptimeMillis()
            val wait = minOf(lastUserInteractionMs + MAINTENANCE_QUIET_MS - now, deadlineMs - now)
            if (wait <= 0L) return
            delay(wait)
        }
    }

    private companion object {
        const val MAINTENANCE_QUIET_MS = 650L
        const val MAINTENANCE_MAX_DEFER_MS = 6_000L
    }

    private suspend fun runMaintenance(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("LingerStartup", "$label failed", error)
        }
    }
}
