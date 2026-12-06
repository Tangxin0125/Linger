package com.linger.wear.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Log
import com.linger.wear.R
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.i18n.lingerString
import com.linger.wear.core.model.AuthFailureReason
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.data.settings.LingerSettings
import com.linger.wear.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ConnectionManager(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val musicApi: MusicApi,
    okHttpClient: () -> OkHttpClient,
    private val prepareLibrary: suspend () -> Unit,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Checking)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val refreshMutex = Mutex()
    private val sessionGuard = Any()
    private var sessionGeneration = 0L
    private var networkGeneration = 0L
    private var invalidated: LingerSettings? = null
    private var published: LingerSettings? = null
    private var lastFailureCheck = -FAILURE_CHECK_INTERVAL_MS
    private var started = false

    private val metadataClient by lazy {
        okHttpClient().newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
    }
    private val probeClient by lazy {
        metadataClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun invalidateSession() = synchronized(sessionGuard) {
        sessionGeneration++
        invalidated = settingsRepository.settings.value
        published = null
        musicApi.session = null
        musicApi.forgetArtworkServer()
        _state.value = ConnectionState.NotConfigured
    }

    fun start(scope: CoroutineScope) {
        if (started) return
        started = true
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val networkChanges = Channel<Unit>(Channel.CONFLATED)
        val activeNetwork = AtomicReference<Network?>(connectivity.activeNetwork)
        runCatching {
            connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (activeNetwork.getAndSet(network) != network) networkChanges.trySend(Unit)
                }

                override fun onLost(network: Network) {
                    val current = activeNetwork.get()
                    if (current == network && activeNetwork.compareAndSet(current, null)) {
                        networkChanges.trySend(Unit)
                    }
                }
            })
        }.onFailure { Log.w(TAG, "Unable to observe default network changes", it) }

        scope.launch {
            for (change in networkChanges) {
                delay(NETWORK_DEBOUNCE_MS)
                while (networkChanges.tryReceive().isSuccess) Unit
                if (connectivity.activeNetwork == null) {
                    synchronized(sessionGuard) {
                        val settings = settingsRepository.settings.value
                        if (settings.isConfigured && invalidated?.sameCredentials(settings) != true) {
                            networkGeneration++
                            published = null
                            musicApi.session = null
                            _state.value = ConnectionState.Offline
                        }
                    }
                } else {
                    refresh(auto = true)
                }
            }
        }

        musicApi.onTransportFailure = { failedSession ->
            val check = synchronized(sessionGuard) {
                val now = SystemClock.elapsedRealtime()
                if (musicApi.session !== failedSession || now - lastFailureCheck < FAILURE_CHECK_INTERVAL_MS) {
                    false
                } else {
                    lastFailureCheck = now
                    true
                }
            }
            if (check) scope.launch {
                if (musicApi.session === failedSession && refreshMutex.tryLock()) {
                    try { refreshLocked(auto = true) } finally { refreshMutex.unlock() }
                }
            }
        }

        scope.launch {
            settingsRepository.settings
                .distinctUntilChanged { old, new -> old.sameCredentials(new) }
                .collectLatest { snapshot ->
                    refreshMutex.withLock {
                        if (!snapshot.sameCredentials(settingsRepository.settings.value)) return@withLock
                        val alreadyPublished = synchronized(sessionGuard) {
                            published?.sameCredentials(snapshot) == true
                        }
                        if (!alreadyPublished) refreshLocked(auto = false)
                    }
                }
        }
    }

    suspend fun refresh(auto: Boolean = false) = refreshMutex.withLock {
        refreshLocked(auto)
    }

    suspend fun reconnect(): Boolean {
        if (!refreshMutex.tryLock()) return false
        try {
            refreshLocked(auto = false)
            return true
        } finally {
            refreshMutex.unlock()
        }
    }

    private suspend fun refreshLocked(auto: Boolean) {
        _refreshing.value = true
        try {
            checkConnection(auto)
        } finally {
            _refreshing.value = false
        }
    }

    private suspend fun checkConnection(auto: Boolean) {
        val settings = settingsRepository.current()
        val (generation, network, previous) = synchronized(sessionGuard) {
            if (invalidated?.sameCredentials(settings) == true) return
            if (!settings.isConfigured) {
                published = null
                musicApi.session = null
                _state.value = ConnectionState.NotConfigured
                return
            }
            val last = _state.value
            val sameCredentials = published?.sameCredentials(settings) == true
            if (!sameCredentials) {
                published = null
                musicApi.session = null
            }
            if (!sameCredentials || last !is ConnectionState.Online) _state.value = ConnectionState.Checking
            Triple(sessionGeneration, networkGeneration, last)
        }
        if (!prepareCatalogue(settings)) {
            publishFailure(settings, generation, ConnectionState.Offline)
            return
        }
        val password = settingsRepository.decryptPassword(settings)
        if (password.isNullOrBlank()) {
            publishFailure(settings, generation, ConnectionState.AuthFailed(AuthFailureReason.CREDENTIALS_UNAVAILABLE))
            return
        }
        if (!synchronized(sessionGuard) { isCurrent(settings, generation) }) return

        val endpoints = probeEndpoints(settings, password)
        val success = (endpoints.first?.probe as? Probe.Ok) ?: (endpoints.second?.probe as? Probe.Ok)
        if (success != null) {
            publishSession(settings, generation, success.session, auto && previous is ConnectionState.Offline, network)
        } else {
            val authFailed = endpoints.first?.probe == Probe.AuthError || endpoints.second?.probe == Probe.AuthError
            publishFailure(settings, generation, if (authFailed) {
                ConnectionState.AuthFailed(AuthFailureReason.INVALID_CREDENTIALS)
            } else {
                ConnectionState.Offline
            })
        }
    }

    private suspend fun prepareCatalogue(settings: LingerSettings): Boolean {
        if (!settings.catalogueResetPending) return true
        return try {
            prepareLibrary()
            settingsRepository.finishCatalogueReset(settings)
            withTimeoutOrNull(3_000L) {
                settingsRepository.settings.first { !it.sameCredentials(settings) || !it.catalogueResetPending }
            }?.sameCredentials(settings) == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Unable to prepare the account catalogue", error)
            false
        }
    }

    private fun isCurrent(snapshot: LingerSettings, generation: Long): Boolean =
        generation == sessionGeneration && invalidated?.sameCredentials(snapshot) != true &&
            settingsRepository.settings.value.sameCredentials(snapshot)

    private fun publishFailure(settings: LingerSettings, generation: Long, failure: ConnectionState) {
        synchronized(sessionGuard) {
            if (!isCurrent(settings, generation)) return
            published = null
            musicApi.session = null
            _state.value = failure
        }
    }

    private fun publishSession(
        settings: LingerSettings,
        generation: Long,
        next: ActiveSession,
        notify: Boolean,
        network: Long? = null,
    ): Boolean = synchronized(sessionGuard) {
            if (!isCurrent(settings, generation) || (network != null && network != networkGeneration)) {
                return@synchronized false
            }
            val current = musicApi.session
            if (current?.baseUrl != next.baseUrl || current.usingBackup != next.usingBackup ||
                published?.sameCredentials(settings) != true || current.isAdmin != next.isAdmin ||
                current.version != next.version
            ) {
                musicApi.session = next
            }
            published = settings
            _state.value = ConnectionState.Online(
                baseUrl = next.baseUrl,
                usingBackup = next.usingBackup,
                latencyMs = next.latencyMs,
                isAdmin = next.isAdmin,
                serverVersion = next.version,
            )
            if (notify) LingerToastBus.post(context.lingerString(R.string.backend_connection_restored))
            true
        }

    sealed interface TestResult {
        class Ok internal constructor(
            val primaryUrl: String,
            val backupUrl: String,
            internal val username: String,
            internal val password: String,
            internal val session: ActiveSession,
            internal val previous: LingerSettings,
            internal val generation: Long,
        ) : TestResult
        data object AuthFailed : TestResult
        data object Unreachable : TestResult
    }

    suspend fun testCredentials(
        primaryUrl: String,
        backupUrl: String,
        username: String,
        password: String,
    ): TestResult {
        val previous = settingsRepository.current()
        val generation = synchronized(sessionGuard) { sessionGeneration }
        val candidate = previous.copy(primaryUrl = primaryUrl.trim(), backupUrl = backupUrl.trim(), username = username.trim())
        val endpoints = probeEndpoints(candidate, password)
        val primary = endpoints.first
        val backup = endpoints.second
        val success = (primary?.probe as? Probe.Ok) ?: (backup?.probe as? Probe.Ok)
        if (success != null) {
            return TestResult.Ok(
                primaryUrl = primary?.url ?: candidate.primaryUrl,
                backupUrl = backup?.url ?: candidate.backupUrl,
                username = candidate.username,
                password = password,
                session = success.session,
                previous = previous,
                generation = generation,
            )
        }
        return if (primary?.probe == Probe.AuthError || backup?.probe == Probe.AuthError) {
            TestResult.AuthFailed
        } else {
            TestResult.Unreachable
        }
    }

    suspend fun saveTestedServer(result: TestResult.Ok) = refreshMutex.withLock {
        check(synchronized(sessionGuard) { isCurrent(result.previous, result.generation) }) {
            "Server settings changed during login"
        }
        val saved = settingsRepository.saveServerSnapshot(
            result.primaryUrl, result.backupUrl, result.username, result.password, expected = result.previous,
        ) { synchronized(sessionGuard) { isCurrent(result.previous, result.generation) } }
        checkNotNull(withTimeoutOrNull(3_000L) {
            settingsRepository.settings.first { it.sameCredentials(saved) }
        }) { "Saved credentials were not loaded" }

        synchronized(sessionGuard) {
            check(isCurrent(saved, result.generation)) { "Server settings changed during login" }
            published = null
            musicApi.session = null
            _state.value = ConnectionState.Checking
        }
        if (!prepareCatalogue(saved)) {
            publishFailure(saved, result.generation, ConnectionState.Offline)
            error("Unable to prepare the account catalogue")
        }
        val session = result.session.copy(
            artworkServerId = requireNotNull(saved.serverAccountId),
            credentialId = saved.serverCredentialId(),
        )
        check(publishSession(saved, result.generation, session, notify = false)) { "Server settings changed during login" }
    }

    private data class Endpoint(val url: String, val probe: Probe)

    private suspend fun probeEndpoints(settings: LingerSettings, password: String): Pair<Endpoint?, Endpoint?> =
        withContext(Dispatchers.IO) {
            val primary = async { probeAddress(settings.primaryUrl, settings, password, backup = false) }
            val backup = settings.backupUrl.takeUnless {
                it.isBlank() || it.equals(settings.primaryUrl, ignoreCase = false)
            }?.let { url -> async { probeAddress(url, settings, password, backup = true) } }
            prefer(primary, backup) { it?.probe is Probe.Ok }
        }

    private suspend fun probeAddress(raw: String, settings: LingerSettings, password: String, backup: Boolean): Endpoint? = coroutineScope {
        val candidates = candidateUrls(raw)
        val firstUrl = candidates.firstOrNull() ?: return@coroutineScope null
        val http = async { Endpoint(firstUrl, probe(firstUrl, settings, password, backup)) }
        val https = candidates.getOrNull(1)?.let { url -> async { Endpoint(url, probe(url, settings, password, backup)) } }
        val (first, second) = prefer(http, https) { it.probe is Probe.Ok }
        when {
            first?.probe is Probe.Ok -> first
            second?.probe is Probe.Ok -> second
            first?.probe == Probe.AuthError || second?.probe == Probe.AuthError -> Endpoint(raw.trim(), Probe.AuthError)
            else -> Endpoint(raw.trim(), Probe.Unreachable)
        }
    }

    private suspend fun <T> prefer(
        first: Deferred<T>,
        second: Deferred<T>?,
        success: (T) -> Boolean,
    ): Pair<T?, T?> {
        if (second == null) return first.await() to null
        return select {
            first.onAwait { result ->
                if (success(result)) {
                    val extra = if (second.isCompleted) second.await() else null
                    second.cancel()
                    result to extra
                } else {
                    result to second.await()
                }
            }
            second.onAwait { result ->
                val preferred = if (success(result)) {
                    withTimeoutOrNull(PRIMARY_GRACE_MS) { first.await() }
                } else {
                    first.await()
                }
                first.cancel()
                preferred to result
            }
        }
    }

    private fun candidateUrls(raw: String): List<String> {
        val value = raw.trim().trimEnd('/')
        return when {
            value.isBlank() -> emptyList()
            value.startsWith("https://", ignoreCase = true) -> listOf("https://" + value.substring(8))
            value.startsWith("http://", ignoreCase = true) -> listOf("http://" + value.substring(7))
            else -> listOf("http://$value", "https://$value")
        }
    }

    private suspend fun probe(url: String, settings: LingerSettings, password: String, backup: Boolean): Probe {
        val subsonic = SubsonicClient(url, metadataClient, settings.username, password, probeClient)
        val native = NavidromeNativeClient(url, metadataClient, settings.username, password, probeClient)
        return try {
            val start = SystemClock.elapsedRealtime()
            val (version, admin) = coroutineScope {
                val ping = async { subsonic.ping() }
                val login = async {
                    if (!native.login()) throw ApiException("Native login returned no token")
                    if (native.hasAdminRole) {
                        native.isAdmin
                    } else {
                        try {
                            withTimeoutOrNull(1_000L) { subsonic.isAdmin() } == true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                    }
                }
                ping.await() to login.await()
            }
            val latency = SystemClock.elapsedRealtime() - start
            Probe.Ok(ActiveSession(url, backup, latency, admin, version, subsonic, native,
                artworkServerId = settings.serverAccountId ?: url,
                credentialId = settings.serverCredentialId(),
            ))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            Log.w(TAG, "Server probe failed (backup=$backup, auth=${error.authFailure})")
            if (error.authFailure) Probe.AuthError else Probe.Unreachable
        } catch (error: Exception) {
            Log.w(TAG, "Server probe failed (backup=$backup, ${error.javaClass.simpleName})")
            Probe.Unreachable
        }
    }

    private sealed interface Probe {
        data class Ok(val session: ActiveSession) : Probe
        data object AuthError : Probe
        data object Unreachable : Probe
    }

    private companion object {
        const val TAG = "LingerNet"
        const val PRIMARY_GRACE_MS = 350L
        const val NETWORK_DEBOUNCE_MS = 350L
        const val FAILURE_CHECK_INTERVAL_MS = 2_000L
    }
}
