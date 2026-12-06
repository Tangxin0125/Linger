package com.linger.wear.data.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.linger.wear.LingerApp
import com.linger.wear.R
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.core.model.LocalKind
import com.linger.wear.core.model.QualityCodec
import com.linger.wear.core.model.QualitySpec
import com.linger.wear.core.model.Song
import com.linger.wear.data.db.LingerDao
import com.linger.wear.data.network.MusicApi
import com.linger.wear.data.settings.LingerSettings
import com.linger.wear.data.settings.SettingsRepository
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor

internal fun Context.qualityLevelLabel(level: Int): String = when (level) {
    Int.MAX_VALUE -> lingerString(R.string.backend_quality_lossless)
    else -> lingerString(R.string.backend_quality_kbps, level)
}

class DownloadManager(
    context: Context,
    private val api: MusicApi,
    private val dao: LingerDao,
    private val settings: SettingsRepository,
) {
    private val app = context.applicationContext
    private val workManager by lazy { WorkManager.getInstance(app) }
    private val json = Json { encodeDefaults = true }
    private val requests = Mutex()

    suspend fun request(song: Song, kind: LocalKind) = withContext(Dispatchers.IO) {
        requests.withLock {
            val container = (app as LingerApp).container
            val current = settings.current()
            if (container.isLoggingOut.value || !api.isOnline || !current.isConfigured) {
                LingerToastBus.post(app.lingerString(R.string.backend_operation_offline))
                return@withLock
            }
            val account = current.transferAccount()
            TransferRuntime.reactivate(account)
            val quality = when (kind) {
                LocalKind.DOWNLOAD -> current.downloadQuality
                LocalKind.CACHE -> current.cacheQuality
            }
            val existing = dao.localAudio(song.fingerprint, kind.name)
                ?.takeIf { it.source != com.linger.wear.core.model.LocalSource.STREAM.name }
            if (existing != null && container.audioFileStore.exists(existing.filePath)) {
                val target = quality.effectiveBitrate(song.bitRate, song.isLossless)
                val have = if (existing.lossless) Int.MAX_VALUE else existing.effectiveBitrate
                if (have >= target) {
                    if (have > target) {
                        LingerToastBus.post(app.lingerString(R.string.backend_transfer_higher_existing, app.qualityLevelLabel(have)))
                    }
                    return@withLock
                }
            }
            val started = runCatching { enqueue(account, song, kind, quality) }
                .onFailure {
                    if (it is CancellationException) throw it
                    android.util.Log.w("LingerTransfer", "enqueue failed", it)
                    LingerToastBus.post(app.lingerString(R.string.backend_transfer_failed))
                }
                .getOrDefault(false)
            if (started) {
                val message = if (kind == LocalKind.DOWNLOAD) R.string.backend_download_started else R.string.backend_cache_started
                LingerToastBus.post(app.lingerString(message))
            }
        }
    }

    suspend fun repairCache(song: Song, qualityEncoded: String?) = withContext(Dispatchers.IO) {
        requests.withLock {
            val current = settings.current()
            val container = (app as LingerApp).container
            if (!container.isLoggingOut.value && api.isOnline && current.isConfigured) {
                val account = current.transferAccount()
                TransferRuntime.reactivate(account)
                val quality = qualityEncoded?.let(QualityCodec::decode) ?: current.cacheQuality
                runCatching { enqueue(account, song, LocalKind.CACHE, quality) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    internal suspend fun cachePlayedSong(song: Song, playbackQuality: QualitySpec) = withContext(Dispatchers.IO) {
        requests.withLock {
            val container = (app as LingerApp).container
            val current = settings.current()
            if (container.isLoggingOut.value || !current.isConfigured || !api.isOnline ||
                !current.streamCacheEnabled || playbackQuality == current.cacheQuality
            ) return@withLock
            val encoded = QualityCodec.encode(current.cacheQuality)
            val existing = dao.localAudio(song.fingerprint, LocalKind.CACHE.name)
            if (existing?.qualityEncoded == encoded && container.audioFileStore.exists(existing.filePath)) return@withLock
            val account = current.transferAccount()
            TransferRuntime.reactivate(account)
            enqueue(account, song, LocalKind.CACHE, current.cacheQuality, playbackCache = true)
        }
    }

    private suspend fun enqueue(
        account: String,
        song: Song,
        kind: LocalKind,
        quality: QualitySpec,
        playbackCache: Boolean = false,
    ): Boolean {
        if (TransferProgress.jobs.value.values.any { it.song.fingerprint == song.fingerprint && it.kind == kind }) return false
        val data = Data.Builder()
            .putString(TransferWorker.KEY_SONG, json.encodeToString(Song.serializer(), song))
            .putString(TransferWorker.KEY_KIND, kind.name)
            .putString(TransferWorker.KEY_QUALITY, QualityCodec.encode(quality))
            .putString(TransferWorker.KEY_ACCOUNT, account)
            .putBoolean(TransferWorker.KEY_PLAYED_CACHE, playbackCache)
            .build()
        val request = OneTimeWorkRequestBuilder<TransferWorker>()
            .setInputData(data)
            .addTag(TAG)
            .apply {
                if (kind == LocalKind.DOWNLOAD) {
                    setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                } else {
                    setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                }
            }
            .build()
        return withContext(NonCancellable) {
            if (!playbackCache) TransferProgress.queued(request.id, song, kind)
            try {
                val policy = if (kind == LocalKind.DOWNLOAD) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
                val operation = workManager.enqueueUniqueWork("linger-${kind.name}-${song.fingerprint}", policy, request)
                operation.result.awaitWorkManager()
                if (playbackCache || policy != ExistingWorkPolicy.KEEP || workManager.getWorkInfoById(request.id).awaitWorkManager() != null) {
                    return@withContext true
                }
                TransferProgress.finish(request.id)
                false
            } catch (error: Exception) {
                TransferProgress.finish(request.id)
                throw error
            }
        }
    }

    suspend fun cancel(taskId: UUID) = withContext(NonCancellable + Dispatchers.IO) {
        requests.withLock {
            val cleanup = TransferRuntime.cancel(taskId)
            try {
                workManager.cancelWorkById(taskId).result.awaitWorkManager()
            } catch (error: Exception) {
                android.util.Log.w("LingerTransfer", "Couldn't cancel persisted transfer", error)
            } finally {
                cleanup?.let { withTimeoutOrNull(5_000) { it.await() } }
                TransferProgress.finish(taskId)
            }
        }
    }

    suspend fun cancelAll() = withContext(Dispatchers.IO) {
        requests.withLock {
            val cleanup = TransferRuntime.retire(settings.current().transferAccount())
            try {
                workManager.cancelAllWorkByTag(TransferWorker::class.java.name).result.awaitWorkManager()
            } finally {
                withContext(NonCancellable) {
                    withTimeoutOrNull(5_000) { cleanup.forEach { it.await() } }
                    TransferProgress.jobs.value.values.forEach { TransferProgress.finish(it.taskId) }
                    runCatching { TransferTransactions.recover((app as LingerApp).container, discardCache = true) }
                }
            }
        }
    }

    private companion object { const val TAG = "linger-transactional-transfer" }
}

internal fun LingerSettings.transferAccount(): String {
    val text = listOf(primaryUrl, backupUrl, username, encryptedPassword).joinToString("\u0000")
    return cacheToken(text)
}

internal suspend fun <T> ListenableFuture<T>.awaitWorkManager(): T = suspendCancellableCoroutine { continuation ->
    addListener(
        {
            val result = runCatching {
                try {
                    get()
                } catch (error: ExecutionException) {
                    throw error.cause ?: error
                }
            }
            continuation.resumeWith(result)
        },
        Executor { it.run() },
    )
}

internal object TransferRuntime {
    private data class Work(val job: Job, val account: String, val done: CompletableDeferred<Unit>)
    private val active = mutableMapOf<UUID, Work>()
    private val cancelled = mutableSetOf<UUID>()
    private val retiredAccounts = mutableSetOf<String>()

    @Synchronized fun retired(account: String) = account in retiredAccounts

    @Synchronized fun reactivate(account: String) { retiredAccounts -= account }

    @Synchronized fun activeTasks(): Set<String> = active.keys.map { it.toString() }.toSet()

    @Synchronized fun committing(taskId: UUID, account: String) =
        account !in retiredAccounts && taskId !in cancelled

    @Synchronized fun cancel(taskId: UUID): CompletableDeferred<Unit>? {
        cancelled += taskId
        return active[taskId]?.also { it.job.cancel() }?.done
    }

    @Synchronized fun retire(account: String): List<CompletableDeferred<Unit>> {
        retiredAccounts += account
        active.values.forEach { retiredAccounts += it.account }
        return active.values.map { it.job.cancel(); it.done }
    }

    suspend fun enter(taskId: UUID, account: String): Boolean {
        val job = currentCoroutineContext()[Job] ?: error("Missing transfer job")
        return synchronized(this) {
            if (account in retiredAccounts || taskId in cancelled || !job.isActive) false
            else {
                active[taskId] = Work(job, account, CompletableDeferred())
                true
            }
        }
    }

    @Synchronized fun leave(taskId: UUID) { active.remove(taskId)?.done?.complete(Unit) }
}
