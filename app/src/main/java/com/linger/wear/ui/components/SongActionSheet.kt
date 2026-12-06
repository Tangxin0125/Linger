package com.linger.wear.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Dialog
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.ConfirmDialog
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.model.LocalAudio
import com.linger.wear.core.model.Song
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class SongSheetMode { NORMAL, LOCAL_ONLY }

private enum class PendingDelete { FILE, DOWNLOAD, CACHE }

@Composable
fun SongActionSheet(
    visible: Boolean,
    song: Song?,
    download: LocalAudio?,
    cache: LocalAudio?,
    isFavorite: Boolean,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDownload: () -> Unit,
    onCache: () -> Unit,
    onDetail: () -> Unit,
    canTransfer: Boolean,
    mode: SongSheetMode = SongSheetMode.NORMAL,
    onDelete: (() -> Unit)? = null,
    onDeleteDownload: (() -> Unit)? = null,
    onDeleteCache: (() -> Unit)? = null,
) {
    if (song == null) return
    val scope = rememberCoroutineScope()
    var shown by remember(song.id) { mutableStateOf(false) }
    var confirmingDelete by remember(song.id) { mutableStateOf<PendingDelete?>(null) }
    LaunchedEffect(song.id) { shown = true }

    fun closeThen(action: () -> Unit) {
        if (!shown) return
        shown = false
        scope.launch {
            delay(170)
            action()
        }
    }

    Dialog(visible = visible, onDismissRequest = { closeThen(onDismiss) }) {
        AnimatedVisibility(
            visible = shown,
            enter = fadeIn(tween(durationMillis = 150)) +
                scaleIn(tween(durationMillis = 170), initialScale = 0.92f),
            exit = fadeOut(tween(durationMillis = 150)) +
                scaleOut(tween(durationMillis = 160), targetScale = 1.08f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp)
                    .padding(top = 30.dp, bottom = 44.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(Modifier.width(120.dp)) {
                    BouncingLine(
                        text = song.displayTitle(),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    BouncingLine(
                        text = remember(song.artist, song.album) {
                            listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · ")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                SheetAction(stringResource(R.string.player_play), { closeThen(onPlay) }, primary = true)
                SheetAction(stringResource(R.string.player_play_next), { closeThen(onPlayNext) })
                if (mode == SongSheetMode.NORMAL) {
                    SheetAction(
                        stringResource(
                            if (isFavorite) R.string.player_remove_favorite else R.string.player_add_favorite,
                        ),
                        { closeThen(onToggleFavorite) },
                    )
                    if (download != null && onDeleteDownload != null) {
                        SheetAction(stringResource(R.string.player_remove_download), { confirmingDelete = PendingDelete.DOWNLOAD })
                    } else {
                        SheetAction(
                            text = stringResource(R.string.player_save_offline),
                            onClick = {
                                if (shown) {
                                    closeThen(onDismiss)
                                    onDownload()
                                }
                            },
                            enabled = canTransfer,
                        )
                    }
                    if (cache != null && onDeleteCache != null) {
                        SheetAction(stringResource(R.string.player_remove_cache), { confirmingDelete = PendingDelete.CACHE })
                    } else {
                        SheetAction(stringResource(R.string.player_cache), { closeThen(onCache) }, enabled = canTransfer)
                    }
                }
                SheetAction(stringResource(R.string.player_track_details), { closeThen(onDetail) })
                if (mode == SongSheetMode.LOCAL_ONLY && onDelete != null) {
                    SheetAction(stringResource(R.string.player_remove_download), { confirmingDelete = PendingDelete.FILE })
                }
                SheetAction(stringResource(R.string.player_cancel), { closeThen(onDismiss) })
            }
        }
    }
    val pendingDelete = confirmingDelete
    if (pendingDelete != null) {
        ConfirmDialog(
            visible = true,
            title = stringResource(
                if (pendingDelete == PendingDelete.CACHE) R.string.player_confirm_remove_cache
                else R.string.player_confirm_remove_download,
            ),
            message = stringResource(
                if (pendingDelete == PendingDelete.CACHE) R.string.player_remove_cache_message
                else R.string.player_remove_download_message,
            ),
            onConfirm = {
                val action = pendingDelete
                confirmingDelete = null
                when (action) {
                    PendingDelete.FILE -> onDelete?.let { closeThen(it) }
                    PendingDelete.DOWNLOAD -> closeThen { onDeleteDownload?.invoke() }
                    PendingDelete.CACHE -> closeThen { onDeleteCache?.invoke() }
                }
            },
            onDismissRequest = { confirmingDelete = null },
        )
    }
}

@Composable
private fun SheetAction(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
        shape = LingerShapes.pill(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = if (primary) {
            ButtonDefaults.buttonColors()
        } else {
            ButtonDefaults.filledTonalButtonColors()
        },
    ) {
        Text(text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
