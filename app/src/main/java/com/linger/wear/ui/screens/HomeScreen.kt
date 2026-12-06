package com.linger.wear.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.core.model.HomeSections
import com.linger.wear.data.AppContainer
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.ui.components.ClockScreenScaffold
import com.linger.wear.ui.components.CoverAnchor
import com.linger.wear.ui.components.CoverBackdropOpaqueAt
import com.linger.wear.ui.components.NowPlayingArtwork
import com.linger.wear.ui.components.NowPlayingCoverImage
import com.linger.wear.ui.components.coverBackdropBlur
import com.linger.wear.ui.components.PaletteBackground
import com.linger.wear.ui.components.StatusPill
import com.linger.wear.ui.components.roundScrollPadding
import androidx.compose.ui.draw.drawWithCache
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun HomeScreen(
    container: AppContainer,
    connection: ConnectionState,
    onNavigateSection: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlayer: () -> Unit,
    coverAnchor: CoverAnchor,
    coverEntry: State<PlaybackEntry?>,
    coverArtwork: State<NowPlayingArtwork>,
    homeVisible: State<Boolean>,
    listState: TransformingLazyColumnState,
    playerReveal: () -> Float = { 1f },
    modifier: Modifier = Modifier,
) {
    val connectionPlayer = container.playerConnection
    val sectionsFlow = remember(container) {
        container.settingsRepository.settings.map { it.visibleHomeOrder }.distinctUntilChanged()
    }
    val sectionIds by sectionsFlow.collectAsStateWithLifecycle(
        initialValue = container.settingsRepository.settings.value.visibleHomeOrder,
    )
    val sections = remember(sectionIds) { sectionIds.mapNotNull(HomeSections::byId) }
    val online = connection is ConnectionState.Online
    val hasQueue by remember(coverEntry) { derivedStateOf { coverEntry.value?.song != null } }

    val pullDistance = with(LocalDensity.current) { 88.dp.toPx() }
    val liveOpenPlayer = rememberUpdatedState(onOpenPlayer)
    val liveHasQueue = rememberUpdatedState(hasQueue)
    val livePull = rememberUpdatedState(pullDistance)
    val pullDownToPlayer = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            private var pulled = 0f
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource,
            ): Offset {
                if (source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.Drag ||
                    !liveHasQueue.value
                ) {
                    return Offset.Zero
                }
                if (available.y > 0f) {
                    pulled += available.y
                    if (pulled > livePull.value) {
                        pulled = 0f
                        liveOpenPlayer.value()
                    }
                } else if (available.y < 0f) {
                    pulled = 0f
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                pulled = 0f
                return Velocity.Zero
            }
        }
    }
    Box(modifier.fillMaxSize().nestedScroll(pullDownToPlayer)) {
        HomePalette(coverArtwork, container.paletteRepository, homeVisible)
        ClockScreenScaffold(scrollState = listState) { padding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(top = 8.dp),
                modifier = Modifier.fillMaxSize().coverBackdropBlur(enabled = hasQueue, progress = playerReveal),
            ) {
                item(key = "cover", contentType = "cover") {
                    val current = coverEntry.value?.song
                    if (current != null) {
                        val title = if (current.hasGeneratedTitle || current.title.isBlank()) {
                            stringResource(R.string.library_unknown_song)
                        } else {
                            current.title
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Box(
                                    Modifier
                                        .size(82.dp)
                                        .onPlaced { coverAnchor.coordinates = it }
                                        .clip(CircleShape)
                                        .clickable(indication = null, interactionSource = null, onClick = onOpenPlayer)
                                        .background(Color.Black),
                                ) {
                                    NowPlayingCoverImage(
                                        coverArtwork.value, Modifier.fillMaxSize(), title,
                                        drawArtwork = { homeVisible.value },
                                    )
                                }
                                HomeProgressRing(connectionPlayer, playerReveal)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = current.artist,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                items(
                    count = sections.size,
                    key = { index -> "section-${sections[index].id}" },
                    contentType = { "pill" },
                ) { index ->
                    val section = sections[index]
                    Button(
                        onClick = { onNavigateSection(section.id) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = LingerShapes.pill(),
                        colors = ButtonDefaults.filledTonalButtonColors(),
                    ) {
                        Icon(
                            painter = painterResource(iconForSection(section.id)),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(section.titleRes))
                    }
                }

                item(key = "search", contentType = "pill") {
                    Button(
                        onClick = onOpenSearch,
                        modifier = Modifier.fillMaxWidth(),
                        shape = LingerShapes.pill(),
                        colors = ButtonDefaults.filledTonalButtonColors(),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.sym_search),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.library_search))
                    }
                }

                item(key = "settings", contentType = "pill") {
                    Button(
                        onClick = onOpenSettings,
                        modifier = Modifier.fillMaxWidth(),
                        shape = LingerShapes.pill(),
                        colors = ButtonDefaults.filledTonalButtonColors(),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.sym_settings),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.library_settings))
                    }
                }

                if (!online && connection !is ConnectionState.Checking) {
                    item(key = "offline", contentType = "status") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            StatusPill(
                                stringResource(R.string.library_home_offline)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomePalette(
    artwork: State<NowPlayingArtwork>,
    repository: com.linger.wear.data.image.PaletteRepository,
    visibility: State<Boolean>,
) {
    val visible = visibility.value
    PaletteBackground(if (visible) artwork.value.bitmap else null, repository, visible = visible)
}

@Composable
private fun HomeProgressRing(connection: com.linger.wear.playback.PlayerConnection, reveal: () -> Float) {
    val currentReveal = rememberUpdatedState(reveal)
    val visible by remember {
        derivedStateOf(structuralEqualityPolicy()) { currentReveal.value() < CoverBackdropOpaqueAt }
    }
    if (!visible) {
        Spacer(Modifier.size(100.dp))
        return
    }
    val progress = connection.progress.collectAsStateWithLifecycle()
    val durationFlow = remember(connection) { connection.state.map { it.durationMs }.distinctUntilChanged() }
    val duration = durationFlow.collectAsStateWithLifecycle(initialValue = connection.state.value.durationMs)
    val accent = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f)
    Spacer(
        Modifier.size(100.dp).graphicsLayer { alpha = (1f - reveal()).coerceIn(0f, 1f) }
            .drawWithCache {
                val strokeWidth = 3.dp.toPx()
                val diameter = size.minDimension - strokeWidth - 2.dp.toPx()
                val origin = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
                val arc = androidx.compose.ui.geometry.Size(diameter, diameter)
                val stroke = androidx.compose.ui.graphics.drawscope.Stroke(strokeWidth, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                onDrawBehind {
                    val fraction = (progress.value.positionMs.toFloat() / maxOf(duration.value, 1L)).coerceIn(0f, 1f)
                    drawArc(track, -90f, 360f, false, origin, arc, style = stroke)
                    if (fraction > 0.002f) drawArc(accent, -90f, 360f * fraction, false, origin, arc, style = stroke)
                }
            },
    )
}

private fun iconForSection(id: String): Int = when (id) {
    HomeSections.Favorites.id -> R.drawable.sym_favorite
    HomeSections.Playlists.id -> R.drawable.sym_playlist_play
    HomeSections.Cached.id -> R.drawable.sym_cached
    HomeSections.Downloaded.id -> R.drawable.sym_download
    HomeSections.Songs.id -> R.drawable.sym_music_note
    HomeSections.Albums.id -> R.drawable.sym_album
    HomeSections.Artists.id -> R.drawable.sym_artist
    HomeSections.Genres.id -> R.drawable.sym_library_music
    else -> R.drawable.sym_arrow_right_alt
}
