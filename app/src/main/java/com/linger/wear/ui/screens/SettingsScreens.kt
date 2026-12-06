package com.linger.wear.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.ConfirmDialog
import com.linger.wear.core.design.LingerPalettes
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.design.LingerToastBus
import com.linger.wear.core.model.BitrateOption
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.core.model.FormatOption
import com.linger.wear.core.model.HomeSection
import com.linger.wear.core.model.HomeSections
import com.linger.wear.core.model.LibraryStats
import com.linger.wear.core.model.QualitySpec
import com.linger.wear.data.AppContainer
import com.linger.wear.data.cache.CacheClearStatus
import com.linger.wear.data.cache.CacheKind
import com.linger.wear.data.cache.CacheUsage
import com.linger.wear.data.settings.QualityTarget
import com.linger.wear.ui.components.ClockScreenScaffold
import com.linger.wear.ui.components.LingerListRow
import com.linger.wear.ui.components.ReorderState
import com.linger.wear.ui.components.SortPillButton
import com.linger.wear.ui.components.reorderItem
import com.linger.wear.ui.components.roundScrollPadding
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun SettingsHomeScreen(
    container: AppContainer,
    connection: ConnectionState,
    onOpenServer: () -> Unit,
    onOpenPalette: () -> Unit,
    onOpenQuality: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenCache: () -> Unit,
    onOpenHome: () -> Unit,
    onOpenLanguage: () -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settings
        .collectAsStateWithLifecycle()

    Box(Modifier.fillMaxSize()) {
        ClockScreenScaffold(scrollState = listState) { padding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "top", contentType = "top") {
                    ListTopBar(stringResource(R.string.settings_title))
                }
                item(key = "server", contentType = "row") {
                    LingerListRow(
                        title = stringResource(R.string.settings_server),
                        subtitle = stringResource(
                            when (connection) {
                                is ConnectionState.Online -> if (connection.usingBackup) {
                                    R.string.settings_connected_backup
                                } else {
                                    R.string.settings_connected_primary
                                }
                                ConnectionState.Checking -> R.string.settings_connecting
                                else -> R.string.settings_offline
                            },
                        ),
                        onClick = onOpenServer,
                        iconRes = R.drawable.sym_storage,
                    )
                }
                item(key = "palette", contentType = "row") {
                    LingerListRow(
                        title = stringResource(R.string.settings_palette),
                        subtitle = stringResource(LingerPalettes.byId(settings.paletteId).titleRes),
                        onClick = onOpenPalette,
                        iconRes = R.drawable.sym_palette,
                    )
                }
                item(key = "quality", contentType = "row") {
                    LingerListRow(
                        title = stringResource(R.string.settings_quality),
                        subtitle = stringResource(R.string.settings_quality_subtitle),
                        onClick = onOpenQuality,
                        iconRes = R.drawable.sym_graphic_eq,
                    )
                }
                item(key = "player", contentType = "row") {
                    LingerListRow(
                        title = stringResource(R.string.settings_player),
                        subtitle = stringResource(R.string.settings_player_subtitle),
                        onClick = onOpenPlayer,
                        iconRes = R.drawable.sym_play_arrow,
                    )
                }
                item(key = "cache", contentType = "row") {
                    LingerListRow(
                        title = stringResource(R.string.settings_cache),
                        subtitle = stringResource(
                            R.string.settings_cache_limit_summary,
                            cacheLimitLabel(settings.cacheLimitMb),
                        ),
                        onClick = onOpenCache,
                        iconRes = R.drawable.sym_cached,
                    )
                }
                item(key = "home", contentType = "row") {
                    val count = settings.visibleHomeOrder.size
                    LingerListRow(
                        title = stringResource(R.string.settings_home),
                        subtitle = pluralStringResource(R.plurals.settings_home_section_count, count, count),
                        onClick = onOpenHome,
                        iconRes = R.drawable.sym_home_app_logo,
                    )
                }
                item(key = "language", contentType = "row") {
                    LingerListRow(
                        title = stringResource(R.string.language_title),
                        subtitle = currentLanguageName(),
                        onClick = onOpenLanguage,
                        iconRes = R.drawable.sym_language,
                    )
                }
            }
        }
    }
}

@Composable
fun PlayerSettingsScreen(
    container: AppContainer,
) {
    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settings.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        ClockScreenScaffold(scrollState = listState) { padding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "top", contentType = "top") {
                    ListTopBar(stringResource(R.string.settings_player))
                }
                item(key = "soft-listening", contentType = "row") {
                    SwitchButton(
                        checked = settings.softListeningEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch { container.settingsRepository.setSoftListeningEnabled(enabled) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = LingerShapes.pill(),
                    ) { Text(stringResource(R.string.settings_soft_listening)) }
                }
                item(key = "soft-listening-description", contentType = "status") {
                    Text(
                        stringResource(R.string.settings_soft_listening_description),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun ServerSettingsScreen(
    container: AppContainer,
    connection: ConnectionState,
    onEditServer: () -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    var showLogout by remember { mutableStateOf(false) }
    val settings by container.settingsRepository.settings
        .collectAsStateWithLifecycle()
    val refreshing by container.connectionManager.refreshing.collectAsStateWithLifecycle()
    val connecting = refreshing || connection == ConnectionState.Checking
    val online = connection as? ConnectionState.Online
    var stats by remember(online) { mutableStateOf<LibraryStats?>(null) }
    LaunchedEffect(online) {
        if (online != null) {
            stats = runCatching { container.musicApi.stats() }.getOrNull()
        }
    }
    Box(Modifier.fillMaxSize()) {
        ClockScreenScaffold(scrollState = listState) { padding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "top", contentType = "top") {
                    ListTopBar(stringResource(R.string.settings_server))
                }
                item(key = "info", contentType = "status") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                        InfoLine(stringResource(R.string.settings_primary_address), settings.primaryUrl)
                        InfoLine(
                            stringResource(R.string.settings_backup_address),
                            settings.backupUrl.ifBlank { stringResource(R.string.settings_not_set) },
                        )
                        InfoLine(stringResource(R.string.settings_user), settings.username)
                        InfoLine(
                            stringResource(R.string.settings_status),
                            stringResource(
                                when {
                                    connecting -> R.string.settings_connecting
                                    online == null -> R.string.settings_offline
                                    online.usingBackup -> R.string.settings_backup_address
                                    else -> R.string.settings_primary_address
                                },
                            ),
                        )
                        if (online != null) {
                            InfoLine(
                                stringResource(R.string.settings_latency),
                                stringResource(R.string.settings_milliseconds, online.latencyMs),
                            )
                            InfoLine(
                                stringResource(R.string.settings_server_version),
                                online.serverVersion ?: stringResource(R.string.settings_unknown),
                            )
                            InfoLine(
                                stringResource(R.string.settings_admin),
                                stringResource(if (online.isAdmin) R.string.settings_yes else R.string.settings_no),
                            )
                        }
                        stats?.let { library ->
                            InfoLine(
                                stringResource(R.string.settings_library),
                                stringResource(
                                    R.string.settings_library_counts,
                                    pluralStringResource(R.plurals.settings_songs, library.songs, library.songs),
                                    pluralStringResource(R.plurals.settings_albums, library.albums, library.albums),
                                    pluralStringResource(R.plurals.settings_artists, library.artists, library.artists),
                                ),
                                valueMaxLines = 6,
                            )
                        }
                    }
                }
                item(key = "reconnect", contentType = "button") {
                    val rechecked = stringResource(R.string.settings_rechecked)
                    Button(
                        onClick = {
                            container.applicationScope.launch {
                                if (container.connectionManager.reconnect()) {
                                    LingerToastBus.post(rechecked)
                                }
                            }
                        },
                        enabled = !connecting,
                        shape = LingerShapes.pill(),
                        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    ) {
                        Text(
                            stringResource(if (connecting) R.string.settings_connecting else R.string.settings_reconnect),
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                item(key = "edit", contentType = "button") {
                    Button(
                        onClick = onEditServer,
                        shape = LingerShapes.pill(),
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(R.string.settings_edit_server),
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                if (online?.isAdmin == true) {
                    item(key = "scan", contentType = "button") {
                        val quickSent = stringResource(R.string.settings_quick_scan_sent)
                        val fullSent = stringResource(R.string.settings_full_scan_sent)
                        val scanFailed = stringResource(R.string.settings_scan_failed)
                        fun startScan(full: Boolean) {
                            scope.launch {
                                val status = runCatching {
                                    container.musicApi.scan(full)
                                }.getOrNull()
                                LingerToastBus.post(
                                    if (status != null) {
                                        if (full) fullSent else quickSent
                                    } else {
                                        scanFailed
                                    }
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Button(
                                onClick = { startScan(false) },
                                shape = LingerShapes.pill(),
                                contentPadding = PaddingValues(horizontal = 5.dp, vertical = 6.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    stringResource(R.string.settings_quick_scan),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center,
                                )
                            }
                            Button(
                                onClick = { startScan(true) },
                                shape = LingerShapes.pill(),
                                contentPadding = PaddingValues(horizontal = 5.dp, vertical = 6.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    stringResource(R.string.settings_full_scan),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
                item(key = "logout", contentType = "button") {
                    Button(
                        onClick = { showLogout = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = LingerShapes.pill(),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    ) {
                        Text(
                            stringResource(R.string.settings_logout),
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        ConfirmDialog(
            visible = showLogout,
            title = stringResource(R.string.settings_logout_title),
            message = stringResource(R.string.settings_logout_message),
            onConfirm = {
                showLogout = false
                container.logOut()
            },
            onDismissRequest = { showLogout = false },
        )
    }
}

@Composable
fun PaletteSettingsScreen(
    container: AppContainer,
) {
    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settings
        .collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        ClockScreenScaffold(scrollState = listState) { padding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "top", contentType = "top") { ListTopBar(stringResource(R.string.settings_palette)) }
                items(
                    count = LingerPalettes.presets.size,
                    key = { index -> LingerPalettes.presets[index].id },
                    contentType = { "radio" },
                ) { index ->
                    val preset = LingerPalettes.presets[index]
                    RadioButton(
                        selected = preset.id == settings.paletteId,
                        onSelect = {
                            scope.launch { container.settingsRepository.setPalette(preset.id) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = LingerShapes.pill(),
                    ) {
                        Text(stringResource(preset.titleRes))
                    }
                }
            }
        }
    }
}

@Composable
fun QualitySettingsScreen(
    container: AppContainer,
) {
    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val settings by container.settingsRepository.settings
        .collectAsStateWithLifecycle()
    var target by remember { mutableStateOf(QualityTarget.PLAY) }
    var pendingQuality by remember { mutableStateOf<Pair<QualityTarget, QualitySpec>?>(null) }
    val quality = when (target) {
        QualityTarget.PLAY -> settings.playQuality
        QualityTarget.DOWNLOAD -> settings.downloadQuality
        QualityTarget.CACHE -> settings.cacheQuality
    }
    fun update(new: QualitySpec) {
        val selectedTarget = target
        val normalized = if (selectedTarget == QualityTarget.DOWNLOAD) new.asDownload() else new.asStreaming()
        if (normalized == quality) return
        val otherQuality = when (selectedTarget) {
            QualityTarget.PLAY -> settings.cacheQuality
            QualityTarget.CACHE -> settings.playQuality
            QualityTarget.DOWNLOAD -> null
        }
        if (settings.streamCacheEnabled && otherQuality != null && normalized != otherQuality) {
            pendingQuality = selectedTarget to normalized
        } else {
            scope.launch { container.settingsRepository.setQuality(selectedTarget, normalized) }
        }
    }

    val formatOptions = if (quality.bitrate == BitrateOption.ORIGINAL) {
        listOf(FormatOption.ORIGINAL)
    } else {
        FormatOption.entries.filter { it != FormatOption.ORIGINAL }
    }
    var formatNotice by remember { mutableStateOf<FormatOption?>(null) }

    Box(Modifier.fillMaxSize()) {
        ClockScreenScaffold(scrollState = listState) { padding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "top", contentType = "top") { ListTopBar(stringResource(R.string.settings_quality)) }
                item(key = "target", contentType = "buttons") {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        QualityTarget.entries.forEach { entry ->
                            Button(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    target = entry
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 30.dp),
                                shape = LingerShapes.pill(),
                                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 3.dp),
                                colors = if (entry == target) {
                                    ButtonDefaults.buttonColors()
                                } else {
                                    ButtonDefaults.filledTonalButtonColors()
                                },
                            ) {
                                Box(
                                    Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        stringResource(
                                            when (entry) {
                                                QualityTarget.PLAY -> R.string.settings_target_play
                                                QualityTarget.DOWNLOAD -> R.string.settings_target_download
                                                QualityTarget.CACHE -> R.string.settings_cache
                                            },
                                        ),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                }
                item(key = "bitrate-title", contentType = "subheader") {
                    Text(
                        stringResource(R.string.settings_bitrate),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(
                    count = BitrateOption.entries.size,
                    key = { index -> "bitrate-${BitrateOption.entries[index].name}" },
                    contentType = { "radio" },
                ) { index ->
                    val option = BitrateOption.entries[index]
                    RadioButton(
                        selected = option == quality.bitrate,
                        onSelect = { update(quality.copy(bitrate = option)) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = LingerShapes.pill(),
                    ) { Text(stringResource(option.titleRes)) }
                }
                if (target == QualityTarget.DOWNLOAD) {
                    item(key = "format-title", contentType = "subheader") {
                        Text(
                            stringResource(R.string.settings_format),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(
                        count = formatOptions.size,
                        key = { index -> "format-${formatOptions[index].name}" },
                        contentType = { "radio" },
                    ) { index ->
                        val option = formatOptions[index]
                        RadioButton(
                            selected = option == quality.format,
                            onSelect = {
                                if (target == QualityTarget.DOWNLOAD &&
                                    (option == FormatOption.OGG || option == FormatOption.OPUS)
                                ) {
                                    formatNotice = option
                                } else {
                                    update(quality.copy(format = option))
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = LingerShapes.pill(),
                        ) { Text(stringResource(option.titleRes)) }
                    }
                }
                if (target == QualityTarget.DOWNLOAD) {
                    item(key = "note", contentType = "status") {
                        Text(
                            stringResource(R.string.settings_download_note, "Music/Linger"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    ConfirmDialog(
        visible = pendingQuality != null,
        title = stringResource(R.string.settings_quality),
        message = stringResource(R.string.settings_quality_mismatch_warning),
        onConfirm = {
            pendingQuality?.let { (selectedTarget, selectedQuality) ->
                pendingQuality = null
                scope.launch { container.settingsRepository.setQuality(selectedTarget, selectedQuality) }
            }
        },
        onDismissRequest = { pendingQuality = null },
    )
    ConfirmDialog(
        visible = formatNotice != null,
        title = stringResource(R.string.settings_no_embedded_cover),
        message = null,
        onConfirm = {
            val picked = formatNotice
            formatNotice = null
            if (picked != null) update(quality.copy(format = picked))
        },
        onDismissRequest = {},
        showDismissButton = false,
    )
}

@Composable
internal fun CacheSettingsScreen(
    container: AppContainer,
    lifecycleOwner: LifecycleOwner,
    onOpenClear: (actionY: Int) -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settings.collectAsStateWithLifecycle()
    val cache = container.cacheManager
    val hasCleanup by remember(cache) {
        cache.clearStatus.map { it != CacheClearStatus.Idle }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = cache.clearStatus.value != CacheClearStatus.Idle)
    var usage by remember { mutableStateOf(CacheUsage()) }
    var confirmKind by remember { mutableStateOf<CacheKind?>(null) }
    val confirmAnchor = remember { arrayOfNulls<LayoutCoordinates>(1) }
    var lastActionY by rememberSaveable { mutableIntStateOf(-1) }
    LaunchedEffect(cache, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            cache.clearStatus.map { it is CacheClearStatus.Running }.distinctUntilChanged()
                .collectLatest { cleaning ->
                    if (!cleaning) {
                        while (true) {
                            usage = cache.usage()
                            delay(2_000)
                        }
                    }
                }
        }
    }
    val limits = listOf(128, 256, 512, 1024, 2048, 4096, 8192)
    Box(Modifier.fillMaxSize()) {
        ClockScreenScaffold(scrollState = listState) { padding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "top", contentType = "top") { ListTopBar(stringResource(R.string.settings_cache)) }
                item(key = "usage", contentType = "status") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                        InfoLine(stringResource(R.string.settings_audio_cache), formatBytes(usage.audio))
                        InfoLine(stringResource(R.string.settings_artwork_cache), formatBytes(usage.artwork))
                        InfoLine(stringResource(R.string.settings_total_cache), formatBytes(usage.total))
                    }
                }
                item(key = "stream-cache", contentType = "row") {
                    SwitchButton(
                        checked = settings.streamCacheEnabled,
                        onCheckedChange = {
                            scope.launch { container.settingsRepository.setStreamCacheEnabled(it) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = LingerShapes.pill(),
                    ) { Text(stringResource(R.string.settings_cache_streams)) }
                }
                item(key = "limit-title", contentType = "subheader") {
                    Text(
                        stringResource(R.string.settings_cache_limit),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(
                    count = limits.size,
                    key = { index -> "limit-${limits[index]}" },
                    contentType = { "radio" },
                ) { index ->
                    val limit = limits[index]
                    RadioButton(
                        selected = limit == settings.cacheLimitMb,
                        onSelect = {
                            scope.launch { container.settingsRepository.setCacheLimitMb(limit) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = LingerShapes.pill(),
                    ) { Text(cacheLimitLabel(limit)) }
                }
                if (hasCleanup) {
                    item(key = "cleanup-status", contentType = "button") {
                        Button(
                            onClick = { onOpenClear(lastActionY) },
                            shape = LingerShapes.pill(),
                            colors = ButtonDefaults.filledTonalButtonColors(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.settings_view_cleanup)) }
                    }
                } else {
                    item(key = "clear-audio", contentType = "button") {
                        Button(
                            onClick = { confirmKind = CacheKind.AUDIO },
                            shape = LingerShapes.pill(),
                            colors = ButtonDefaults.filledTonalButtonColors(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.settings_clear_audio)) }
                    }
                    item(key = "clear-art", contentType = "button") {
                        Button(
                            onClick = { confirmKind = CacheKind.ARTWORK },
                            shape = LingerShapes.pill(),
                            colors = ButtonDefaults.filledTonalButtonColors(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.settings_clear_artwork)) }
                    }
                }
            }
        }
        var lastKind by remember { mutableStateOf(CacheKind.AUDIO) }
        val kind = confirmKind ?: lastKind
        ConfirmDialog(
            visible = confirmKind != null,
            title = stringResource(
                if (kind == CacheKind.AUDIO) R.string.settings_clear_audio_title else R.string.settings_clear_artwork_title,
            ),
            message = if (kind == CacheKind.AUDIO) stringResource(R.string.settings_clear_audio_message) else null,
            onConfirm = {
                val anchor = confirmAnchor[0]?.takeIf { it.isAttached }
                val actionY = anchor?.localToScreen(Offset(anchor.size.width / 2f, anchor.size.height / 2f))?.y
                lastActionY = if (actionY != null && actionY.isFinite()) actionY.roundToInt() else -1
                lastKind = kind
                confirmKind = null
                cache.startClear(kind)
                onOpenClear(lastActionY)
            },
            onDismissRequest = {
                lastKind = kind
                confirmKind = null
            },
            confirmButtonModifier = Modifier.onGloballyPositioned { confirmAnchor[0] = it },
        )
    }
}

@Composable
internal fun CacheClearScreen(
    container: AppContainer,
    actionCenterOnScreen: Int,
    onDone: () -> Unit,
) {
    val cache = container.cacheManager
    val status by cache.clearStatus.collectAsStateWithLifecycle()
    val progress = remember { Animatable(0f) }
    var showResult by remember { mutableStateOf(false) }
    LaunchedEffect(status) {
        when (val current = status) {
            is CacheClearStatus.Running -> progress.animateTo(
                current.progress, tween(240, easing = FastOutSlowInEasing),
            )
            is CacheClearStatus.Finished -> {
                if (current.success) progress.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
                showResult = true
            }
            CacheClearStatus.Idle -> showResult = true
        }
    }
    ScreenScaffold(overscrollEffect = null) {
        var screenTop by remember { mutableIntStateOf(0) }
        val result = status as? CacheClearStatus.Finished
        Box(
            Modifier.fillMaxSize().then(
                if (showResult && actionCenterOnScreen >= 0) Modifier.onGloballyPositioned { coordinates ->
                    val y = coordinates.localToScreen(Offset.Zero).y
                    if (y.isFinite()) screenTop = y.roundToInt()
                } else Modifier,
            ),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 30.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(
                        when {
                            !showResult -> R.string.settings_cleanup_running
                            result?.success == true -> R.string.settings_cleanup_success
                            result != null -> R.string.settings_cleanup_failed
                            else -> R.string.settings_cleanup_idle
                        },
                    ),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                if (showResult) {
                    Spacer(Modifier.height(54.dp))  
                } else {
                    val fill = MaterialTheme.colorScheme.primary
                    val track = MaterialTheme.colorScheme.surfaceContainerHigh
                    val target = (status as? CacheClearStatus.Running)?.progress
                        ?: if (result?.success == true) 1f else 0f
                    Canvas(
                        Modifier.width(112.dp).height(6.dp).semantics {
                            progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f)
                        },
                    ) {
                        val radius = CornerRadius(size.height / 2f)
                        drawRoundRect(track, cornerRadius = radius)
                        val width = size.width * progress.value
                        if (width > 0f) {
                            drawRoundRect(
                                fill, size = Size(width, size.height),
                                cornerRadius = CornerRadius(minOf(radius.x, width / 2f)),
                            )
                        }
                    }
                }
            }
            if (showResult) {
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    val buttonSize = 54.dp
                    val center = if (actionCenterOnScreen >= 0) {
                        with(LocalDensity.current) { (actionCenterOnScreen - screenTop).toDp() }
                    } else {
                        maxHeight * 0.72f
                    }
                    val top = (center - buttonSize / 2).coerceIn(0.dp, (maxHeight - buttonSize).coerceAtLeast(0.dp))
                    FilledIconButton(
                        onClick = {
                            if (result != null) cache.acknowledgeClear()
                            onDone()
                        },
                        modifier = Modifier.padding(top = top).size(buttonSize),
                        shapes = IconButtonDefaults.shapes(shape = CircleShape),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.sym_check),
                            contentDescription = stringResource(R.string.settings_back_to_cache),
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun HomeSettingsScreen(
    container: AppContainer,
) {
    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settings
        .collectAsStateWithLifecycle()
    val stored = settings.homeOrder.mapNotNull { HomeSections.byId(it) }
    val keepOne = stringResource(R.string.settings_home_keep_one_toast)

    var editing by remember { mutableStateOf(false) }
    val reorder = remember { ReorderState() }
    val sections = remember {
        mutableStateListOf<HomeSection>().apply { addAll(stored) }
    }
    LaunchedEffect(stored) {
        if (!editing && sections.map { it.id } != stored.map { it.id }) {
            sections.clear()
            sections.addAll(stored)
        }
    }

    fun persistOrder() {
        val ids = sections.map { it.id }
        if (ids != settings.homeOrder) {
            scope.launch { container.settingsRepository.setHomeOrder(ids) }
        }
    }

    Box(Modifier.fillMaxSize()) {
        ClockScreenScaffold(scrollState = listState) { padding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "top", contentType = "top") {
                    ListTopBar(
                        stringResource(R.string.settings_home_sections),
                        stringResource(R.string.settings_home_keep_one),
                    )
                }
                item(key = "sort", contentType = "top") {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        SortPillButton(
                            editing = editing,
                            onClick = {
                                if (editing) persistOrder()
                                editing = !editing
                            },
                        )
                    }
                }
                items(
                    count = sections.size,
                    key = { index -> "home-${sections[index].id}" },
                    contentType = { "row" },
                ) { index ->
                    val section = sections[index]
                    val sectionTitle = stringResource(section.titleRes)
                    val switchAlpha by animateFloatAsState(
                        targetValue = if (editing) 0f else 1f,
                        animationSpec = tween(180),
                        label = "home-switch-alpha",
                    )
                    val handleAlpha by animateFloatAsState(
                        targetValue = if (editing) 1f else 0f,
                        animationSpec = tween(180),
                        label = "home-handle-alpha",
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .reorderItem(
                                key = "home-${section.id}",
                                index = index,
                                state = reorder,
                                listState = listState,
                                leadingItems = 2,
                                itemCount = { sections.size },
                                enabled = editing,
                                onCommit = { from, to ->
                                    if (from in sections.indices && to in sections.indices) {
                                        sections.add(to, sections.removeAt(from))
                                    }
                                },
                            )
                    ) {
                        SwitchButton(
                            checked = section.id !in settings.hiddenHomeSections,
                            onCheckedChange = { visible ->
                                scope.launch {
                                    val accepted = container.settingsRepository
                                        .setHomeVisible(section.id, visible)
                                    if (!accepted) {
                                        LingerToastBus.post(keepOne)
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer { alpha = switchAlpha },
                            enabled = !editing,
                            shape = LingerShapes.pill(),
                        ) { Text(sectionTitle) }
                        Row(
                            Modifier
                                .matchParentSize()
                                .graphicsLayer { alpha = handleAlpha }
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = sectionTitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Box(
                                Modifier.size(34.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.sym_drag_handle),
                                    contentDescription = stringResource(R.string.settings_drag_to_reorder),
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String, valueMaxLines: Int = 2) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.42f),
        )
        Text(
            value,
            maxLines = valueMaxLines,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.58f),
        )
    }
}

@Composable
private fun cacheLimitLabel(limitMb: Int): String = if (limitMb >= 1024 && limitMb % 1024 == 0) {
    stringResource(R.string.settings_size_gb, limitMb / 1024)
} else {
    stringResource(R.string.settings_size_mb, limitMb)
}

@Composable
fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L ->
        stringResource(R.string.settings_size_gb_decimal, bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> stringResource(R.string.settings_size_mb_decimal, bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> stringResource(R.string.settings_size_kb, bytes / 1024.0)
    else -> stringResource(R.string.settings_size_bytes, bytes)
}
