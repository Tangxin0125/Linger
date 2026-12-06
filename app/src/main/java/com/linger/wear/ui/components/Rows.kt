package com.linger.wear.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.CardDefaults
import androidx.wear.compose.material3.ripple
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.model.Album
import com.linger.wear.core.model.Artist
import com.linger.wear.core.model.Genre
import com.linger.wear.core.model.LocalAudio
import com.linger.wear.core.model.Playlist
import com.linger.wear.core.model.Song
import com.linger.wear.data.image.ArtworkRepository
import com.linger.wear.data.image.ArtworkSource

internal const val ROW_PROGRESS_FINISH_MS = 480

private val listRowShape = LingerShapes.rounded(20.dp)
private val listCoverShape = LingerShapes.rounded(12.dp)
private val rowOutlineTween = tween<Color>(220)

@Composable
fun LingerListRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    iconRes: Int? = null,
    coverArtId: String? = null,
    coverSource: ArtworkSource? = null,
    artwork: ArtworkRepository? = null,
    trailingText: String? = null,
    trailingIconRes: Int? = null,
    trailingAlpha: (() -> Float)? = null,
    accent: Color = MaterialTheme.colorScheme.onSurface,
    progress: (@Composable () -> Float?)? = null,
    playing: Boolean? = null,
    downloadCompleted: Boolean = false,
    playingState: State<Boolean>? = null,
) {
    val fill = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.94f)
    val interactions = remember { MutableInteractionSource() }
    val insets = CardDefaults.ContentPadding
    Box(modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 54.dp)
                .background(fill, listRowShape)
                .combinedClickable(interactionSource = interactions, indication = null,
                    onClick = onClick, onLongClick = onLongClick),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(insets)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    artwork != null && (coverSource != null || coverArtId != null) -> CoverImage(
                        source = coverSource ?: artwork.remote(coverArtId),
                        repository = artwork,
                        size = 38.dp,
                        shape = listCoverShape,
                        modifier = Modifier,
                    )
                    iconRes != null -> Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        modifier = Modifier.size(34.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (trailingText != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = trailingText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.then(if (trailingAlpha == null) Modifier else Modifier.graphicsLayer { alpha = trailingAlpha() }),
                    )
                }
                if (trailingIconRes != null) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        painter = painterResource(trailingIconRes),
                        contentDescription = null,
                        modifier = Modifier
                            .size(18.dp)
                            .then(if (trailingAlpha == null) Modifier else Modifier.graphicsLayer { alpha = trailingAlpha() }),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box(Modifier.matchParentSize().clip(listRowShape).indication(interactions, ripple()))
        }
        RowTransferIndicator(progress, downloadCompleted, Modifier.matchParentSize())
        if (playing != null || playingState != null) {
            RowPlayingOutline(playing == true, playingState, Modifier.matchParentSize())
        }
    }
}

@Composable
private fun RowPlayingOutline(playing: Boolean, playingState: State<Boolean>?, modifier: Modifier) {
    val isPlaying = playingState?.value ?: playing
    val outline by animateColorAsState(
        targetValue = if (isPlaying) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = rowOutlineTween,
        label = "row-playing-outline",
    )
    if (isPlaying || outline.alpha > 0.01f) {
        Box(modifier.border(1.5.dp, outline, listRowShape))
    }
}

@Composable
private fun RowTransferIndicator(
    progressContent: (@Composable () -> Float?)?,
    downloadCompleted: Boolean,
    modifier: Modifier,
) {
    val progress = progressContent?.invoke()
    var keepForExit by remember { mutableStateOf(false) }
    if (progress == null && !keepForExit) return

    val fill = remember { Animatable(progress ?: 1f) }
    val opacity = remember { Animatable(1f) }
    LaunchedEffect(progress, downloadCompleted) {
        if (progress == null) {
            if (fill.value < 1f) fill.animateTo(1f, tween(ROW_PROGRESS_FINISH_MS))
            opacity.animateTo(0f, tween(300))
            keepForExit = false
        } else {
            keepForExit = downloadCompleted
            opacity.snapTo(1f)
            if (progress != fill.value) {
                fill.animateTo(
                    progress,
                    tween(if (progress == 1f) ROW_PROGRESS_FINISH_MS else 400, easing = FastOutSlowInEasing),
                )
            }
        }
    }
    val semantics = if (progress == null) Modifier else Modifier.semantics {
        progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
    }
    val color = MaterialTheme.colorScheme.primary
    val ring = remember(fill, opacity, color) {
        Modifier.rowProgressRing(
            progress = { fill.value },
            color = color,
            opacity = { opacity.value },
        )
    }
    Box(modifier.then(semantics).then(ring))
}

@Composable
fun SongRow(
    song: Song,
    artwork: ArtworkRepository,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    local: LocalAudio? = null,
    modifier: Modifier = Modifier,
    showCover: Boolean = true,
    coverSource: ArtworkSource? = null,
    album: Album? = null,
    subtitleOverride: String? = null,
    progress: (@Composable () -> Float?)? = null,
    playingKey: State<String?>? = null,
    rowPlayingKey: String? = song.id,
    downloadCompleted: Boolean = false,
) {
    val playingState = if (playingKey == null) null else {
        remember(playingKey, rowPlayingKey) {
            derivedStateOf(structuralEqualityPolicy()) {
                rowPlayingKey != null && playingKey.value == rowPlayingKey
            }
        }
    }
    val subtitle = remember(song.artist, song.album) {
        when {
            song.artist.isBlank() -> song.album.takeUnless { it.isBlank() }.orEmpty()
            song.album.isBlank() -> song.artist
            else -> "${song.artist} · ${song.album}"
        }
    }
    val duration = remember(song.durationMs) { formatDuration(song.durationMs) }
    val cover = if (!showCover) null else coverSource ?: run {
        val session = LocalArtworkSession.current
        remember(artwork, session, song, album) { artwork.song(song, album) }
    }
    LingerListRow(
        title = song.displayTitle(),
        subtitle = subtitleOverride ?: subtitle.ifBlank { duration },
        onClick = onClick,
        onLongClick = onLongClick,
        coverSource = cover,
        artwork = artwork,
        iconRes = if (!showCover) R.drawable.sym_music_note else null,
        trailingText = duration,
        modifier = modifier,
        progress = progress,
        downloadCompleted = downloadCompleted,
        playingState = playingState,
    )
}

@Composable
internal fun Song.displayTitle(): String =
    if (hasGeneratedTitle || title.isBlank()) stringResource(R.string.player_unknown_track) else title

@Composable
fun AlbumRow(
    album: Album,
    artwork: ArtworkRepository,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val session = LocalArtworkSession.current
    LingerListRow(
        title = if (album.hasGeneratedName || album.name.isBlank()) {
            stringResource(R.string.player_unknown_album)
        } else album.name,
        subtitle = remember(album.artist, album.year) {
            listOf(album.artist, album.year?.toString().orEmpty())
                .filter { it.isNotBlank() }
                .joinToString(" · ")
        },
        onClick = onClick,
        onLongClick = onLongClick,
        coverSource = remember(artwork, session, album) { artwork.album(album) },
        artwork = artwork,
        trailingText = if (album.songCount > 0) {
            pluralStringResource(R.plurals.player_track_count, album.songCount, album.songCount)
        } else null,
        modifier = modifier,
    )
}

@Composable
fun ArtistRow(
    artist: Artist,
    artwork: ArtworkRepository,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val session = LocalArtworkSession.current
    LingerListRow(
        title = if (artist.hasGeneratedName || artist.name.isBlank()) {
            stringResource(R.string.player_unknown_artist)
        } else artist.name,
        subtitle = if (artist.albumCount > 0) {
            pluralStringResource(R.plurals.player_album_count, artist.albumCount, artist.albumCount)
        } else stringResource(R.string.player_artist),
        onClick = onClick,
        onLongClick = onLongClick,
        coverSource = remember(artwork, session, artist) { artwork.artist(artist) },
        artwork = artwork,
        iconRes = if (artist.coverArt == null) R.drawable.sym_artist else null,
        modifier = modifier,
    )
}

@Composable
fun GenreRow(
    genre: Genre,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LingerListRow(
        title = genre.name,
        subtitle = listOfNotNull(
            if (genre.songCount > 0) {
                pluralStringResource(R.plurals.player_track_count, genre.songCount, genre.songCount)
            } else null,
            if (genre.albumCount > 0) {
                pluralStringResource(R.plurals.player_album_count, genre.albumCount, genre.albumCount)
            } else null,
        ).joinToString(" · "),
        onClick = onClick,
        iconRes = R.drawable.sym_library_music,
        modifier = modifier,
    )
}

@Composable
fun PlaylistRow(
    playlist: Playlist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LingerListRow(
        title = if (playlist.hasGeneratedName || playlist.name.isBlank()) {
            stringResource(R.string.player_untitled_playlist)
        } else playlist.name,
        subtitle = listOfNotNull(
            if (playlist.songCount > 0) {
                pluralStringResource(R.plurals.player_track_count, playlist.songCount, playlist.songCount)
            } else null,
            playlist.owner?.takeIf { it.isNotBlank() },
        ).joinToString(" · "),
        onClick = onClick,
        iconRes = R.drawable.sym_playlist_play,
        trailingText = playlist.durationSeconds
            .takeIf { it > 0 }
            ?.let { formatTotalDuration(it * 1000L) },
        modifier = modifier,
    )
}
