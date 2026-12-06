package com.linger.wear.data.settings

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.linger.wear.core.i18n.LingerLanguage
import com.linger.wear.core.model.BitrateOption
import com.linger.wear.core.model.FormatOption
import com.linger.wear.core.model.HomeSections
import com.linger.wear.core.model.PlayMode
import com.linger.wear.core.model.QualitySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString.Companion.encodeUtf8
import java.io.IOException

private val defaultQuality = QualitySpec(BitrateOption.B256, FormatOption.MP3)

private val Context.lingerDataStore: DataStore<Preferences> by preferencesDataStore("linger_settings")

@Immutable
data class LingerSettings(
    val primaryUrl: String = "",
    val backupUrl: String = "",
    val username: String = "",
    val encryptedPassword: String = "",
    val paletteId: String = "indigo",
    val playQuality: QualitySpec = defaultQuality,
    val downloadQuality: QualitySpec = defaultQuality,
    val cacheQuality: QualitySpec = defaultQuality,
    val cacheLimitMb: Int = 1024,
    val streamCacheEnabled: Boolean = false,
    val softListeningEnabled: Boolean = false,
    val homeOrder: List<String> = HomeSections.defaultOrder,
    val hiddenHomeSections: Set<String> = emptySet(),
    val playMode: PlayMode = PlayMode.SEQUENTIAL,
    val listLoop: Boolean = false,
    val listLoopBeforeRepeatOne: Boolean = false,
    val sortOrders: Map<String, String> = emptyMap(),
    val interfaceLanguage: LingerLanguage = LingerLanguage.SYSTEM,
    val playerGestureGuideCompleted: Boolean = false,
    val catalogueResetPending: Boolean = false,
) {
    val isConfigured: Boolean
        get() = primaryUrl.isNotBlank() && username.isNotBlank() && encryptedPassword.isNotBlank()

    internal val serverAccountId: String?
        get() = if (isConfigured) "${primaryUrl.trimEnd('/')}|$username" else null

    internal fun serverCredentialId(): String = encryptedPassword.encodeUtf8().sha256().hex()

    internal fun sameCredentials(other: LingerSettings): Boolean =
        primaryUrl == other.primaryUrl && backupUrl == other.backupUrl &&
            username == other.username && encryptedPassword == other.encryptedPassword

    val visibleHomeOrder: List<String>
        get() = homeOrder.filter { it !in hiddenHomeSections }
}

enum class QualityTarget { PLAY, DOWNLOAD, CACHE }

class SettingsRepository(
    private val context: Context,
    private val cipher: CredentialCipher,
) {
    private val _settings = MutableStateFlow(LingerSettings())
    val settings: StateFlow<LingerSettings> = _settings.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    fun start(scope: CoroutineScope) {
        scope.launch {
            context.lingerDataStore.data
                .retryWhen { error, attempt ->
                    if (error !is IOException) return@retryWhen false
                    _loaded.value = true
                    delay(1_000L * (attempt + 1).coerceAtMost(5L))
                    true
                }
                .collect { prefs ->
                    _settings.value = prefs.toSettings()
                    _loaded.value = true
                }
        }
    }

    suspend fun current(): LingerSettings {
        _loaded.first { it }
        return _settings.value
    }

    suspend fun decryptPassword(): String? = decryptPassword(current())

    internal suspend fun decryptPassword(snapshot: LingerSettings): String? = withContext(Dispatchers.IO) {
        snapshot.encryptedPassword.takeIf(String::isNotBlank)?.let(cipher::decrypt)
    }

    suspend fun saveServer(
        primaryUrl: String,
        backupUrl: String,
        username: String,
        password: String,
    ) = saveServerSnapshot(primaryUrl, backupUrl, username, password).let { Unit }

    internal suspend fun saveServerSnapshot(
        primaryUrl: String,
        backupUrl: String,
        username: String,
        password: String,
        expected: LingerSettings? = null,
        canSave: () -> Boolean = { true },
    ): LingerSettings {
        val encrypted = withContext(Dispatchers.IO) { cipher.encrypt(password) }
        return context.lingerDataStore.edit { prefs ->
            val current = prefs.toSettings()
            check(canSave() && (expected == null || current.sameCredentials(expected))) {
                "Server settings changed during login"
            }
            val previous = current.serverAccountId
            prefs[Keys.PrimaryUrl] = normalizeUrl(primaryUrl)
            prefs[Keys.BackupUrl] = if (backupUrl.isBlank()) "" else normalizeUrl(backupUrl)
            prefs[Keys.Username] = username.trim()
            prefs[Keys.EncryptedPassword] = encrypted
            if (previous != null && previous != prefs.toSettings().serverAccountId) {
                prefs[Keys.CatalogueResetPending] = true
            }
        }.toSettings()
    }

    internal suspend fun finishCatalogueReset(snapshot: LingerSettings) {
        context.lingerDataStore.edit { prefs ->
            if (prefs.toSettings().sameCredentials(snapshot)) prefs.remove(Keys.CatalogueResetPending)
        }
    }

    suspend fun setInterfaceLanguage(language: LingerLanguage) {
        context.lingerDataStore.edit { it[Keys.InterfaceLanguage] = language.tag }
    }

    suspend fun completePlayerGestureGuide() {
        context.lingerDataStore.edit { it[Keys.PlayerGestureGuideCompleted] = true }
    }

    suspend fun setPalette(id: String) {
        context.lingerDataStore.edit { it[Keys.PaletteId] = id }
    }

    suspend fun setQuality(target: QualityTarget, quality: QualitySpec) {
        context.lingerDataStore.edit { prefs ->
            val key = when (target) {
                QualityTarget.PLAY -> Keys.PlayQuality
                QualityTarget.DOWNLOAD -> Keys.DownloadQuality
                QualityTarget.CACHE -> Keys.CacheQuality
            }
            prefs[key] = encodeQuality(quality)
        }
    }

    suspend fun setCacheLimitMb(mb: Int) {
        context.lingerDataStore.edit { it[Keys.CacheLimitMb] = mb }
    }

    suspend fun setSortOrder(page: String, order: String) {
        if (page.isBlank()) return
        context.lingerDataStore.edit { prefs ->
            val current = parseSortOrders(prefs[Keys.SortOrders])
            prefs[Keys.SortOrders] = (current + (page to order))
                .entries.joinToString(";") { "${it.key}=${it.value}" }
        }
    }

    suspend fun setStreamCacheEnabled(enabled: Boolean) {
        context.lingerDataStore.edit { it[Keys.StreamCacheEnabled] = enabled }
    }

    suspend fun setSoftListeningEnabled(enabled: Boolean) {
        context.lingerDataStore.edit { it[Keys.SoftListeningEnabled] = enabled }
    }

    suspend fun setHomeOrder(order: List<String>) {
        val sanitized = (order + HomeSections.defaultOrder).distinct()
            .filter { HomeSections.byId(it) != null }
        context.lingerDataStore.edit { it[Keys.HomeOrder] = sanitized.joinToString(",") }
    }

    suspend fun setHomeVisible(id: String, visible: Boolean): Boolean {
        var accepted = true
        context.lingerDataStore.edit { prefs ->
            val hidden = prefs[Keys.HiddenHome].orEmpty().split(",")
                .filter { it.isNotBlank() }.toMutableSet()
            if (visible) hidden.remove(id) else hidden.add(id)
            val order = parseOrder(prefs[Keys.HomeOrder])
            if (order.none { it !in hidden }) {
                accepted = false
                return@edit
            }
            prefs[Keys.HiddenHome] = hidden.joinToString(",")
        }
        return accepted
    }

    suspend fun setPlayMode(mode: PlayMode) {
        context.lingerDataStore.edit { it[Keys.PlayMode] = mode.name }
    }

    suspend fun setListLoop(enabled: Boolean) {
        context.lingerDataStore.edit { it[Keys.ListLoop] = enabled }
    }

    suspend fun setListLoopBeforeRepeatOne(enabled: Boolean) {
        context.lingerDataStore.edit { it[Keys.ListLoopBeforeRepeatOne] = enabled }
    }

    suspend fun clearCredentials() {
        context.lingerDataStore.edit { prefs ->
            if (prefs.toSettings().isConfigured) prefs[Keys.CatalogueResetPending] = true
            prefs.remove(Keys.ServerName)
            prefs.remove(Keys.PrimaryUrl)
            prefs.remove(Keys.BackupUrl)
            prefs.remove(Keys.Username)
            prefs.remove(Keys.EncryptedPassword)
        }
        if (withTimeoutOrNull(3_000L) { settings.first { !it.isConfigured } } == null) {
            throw IOException("Cleared credentials were not loaded")
        }
    }

    private fun Preferences.toSettings(): LingerSettings {
        val order = parseOrder(this[Keys.HomeOrder])
        return LingerSettings(
            primaryUrl = this[Keys.PrimaryUrl].orEmpty(),
            backupUrl = this[Keys.BackupUrl].orEmpty(),
            username = this[Keys.Username].orEmpty(),
            encryptedPassword = this[Keys.EncryptedPassword].orEmpty(),
            paletteId = this[Keys.PaletteId] ?: "indigo",
            playQuality = decodeQuality(this[Keys.PlayQuality]).asStreaming(),
            downloadQuality = decodeQuality(this[Keys.DownloadQuality]).asDownload(),
            cacheQuality = decodeQuality(this[Keys.CacheQuality]).asStreaming(),
            cacheLimitMb = this[Keys.CacheLimitMb] ?: 1024,
            streamCacheEnabled = this[Keys.StreamCacheEnabled] ?: false,
            softListeningEnabled = this[Keys.SoftListeningEnabled] ?: false,
            homeOrder = order,
            hiddenHomeSections = this[Keys.HiddenHome].orEmpty().split(",")
                .filter { it.isNotBlank() }.toSet(),
            playMode = runCatching { PlayMode.valueOf(this[Keys.PlayMode] ?: "") }
                .getOrDefault(PlayMode.SEQUENTIAL),
            listLoop = this[Keys.ListLoop] ?: false,
            listLoopBeforeRepeatOne = this[Keys.ListLoopBeforeRepeatOne] ?: false,
            sortOrders = parseSortOrders(this[Keys.SortOrders]),
            interfaceLanguage = LingerLanguage.fromTag(this[Keys.InterfaceLanguage]),
            playerGestureGuideCompleted = this[Keys.PlayerGestureGuideCompleted] ?: false,
            catalogueResetPending = this[Keys.CatalogueResetPending] ?: false,
        )
    }

    private fun parseSortOrders(stored: String?): Map<String, String> =
        stored.orEmpty().split(";")
            .mapNotNull { entry ->
                val cut = entry.indexOf('=')
                if (cut <= 0) null else entry.substring(0, cut) to entry.substring(cut + 1)
            }
            .toMap()

    private fun parseOrder(stored: String?): List<String> {
        val parsed = stored.orEmpty().split(",").filter { HomeSections.byId(it) != null }
        if (parsed.isEmpty()) return HomeSections.defaultOrder
        val order = (parsed + HomeSections.defaultOrder.filter { it != HomeSections.Cached.id }).distinct().toMutableList()
        if (HomeSections.Cached.id !in order) {
            order.add(order.indexOf(HomeSections.Downloaded.id), HomeSections.Cached.id)
        }
        return order
    }

    private fun encodeQuality(quality: QualitySpec): String =
        "${quality.bitrate.name}|${quality.format.name}"

    private fun decodeQuality(value: String?): QualitySpec {
        if (value == null) return defaultQuality
        val parts = value.split("|")
        val bitrate = runCatching { BitrateOption.valueOf(parts.getOrNull(0).orEmpty()) }
            .getOrDefault(BitrateOption.ORIGINAL)
        val format = runCatching { FormatOption.valueOf(parts.getOrNull(1).orEmpty()) }
            .getOrDefault(FormatOption.ORIGINAL)
        return QualitySpec(bitrate, format)
    }

    private fun normalizeUrl(url: String): String {
        var trimmed = url.trim().trimEnd('/')
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            trimmed = "http://$trimmed"
        }
        return trimmed
    }

    private object Keys {
        val ServerName = stringPreferencesKey("server_name")
        val PrimaryUrl = stringPreferencesKey("primary_url")
        val BackupUrl = stringPreferencesKey("backup_url")
        val Username = stringPreferencesKey("username")
        val EncryptedPassword = stringPreferencesKey("encrypted_password")
        val CatalogueResetPending = booleanPreferencesKey("catalogue_reset_pending")
        val PaletteId = stringPreferencesKey("palette_id")
        val InterfaceLanguage = stringPreferencesKey("interface_language")
        val PlayerGestureGuideCompleted = booleanPreferencesKey("player_gesture_guide_completed")
        val PlayQuality = stringPreferencesKey("play_quality")
        val DownloadQuality = stringPreferencesKey("download_quality")
        val CacheQuality = stringPreferencesKey("cache_quality")
        val CacheLimitMb = intPreferencesKey("cache_limit_mb")
        val StreamCacheEnabled = booleanPreferencesKey("stream_cache_enabled")
        val SoftListeningEnabled = booleanPreferencesKey("soft_listening_enabled")
        val HomeOrder = stringPreferencesKey("home_order")
        val HiddenHome = stringPreferencesKey("hidden_home")
        val PlayMode = stringPreferencesKey("play_mode")
        val ListLoop = booleanPreferencesKey("list_loop")
        val ListLoopBeforeRepeatOne = booleanPreferencesKey("list_loop_before_repeat_one")
        val SortOrders = stringPreferencesKey("sort_orders")
    }
}
