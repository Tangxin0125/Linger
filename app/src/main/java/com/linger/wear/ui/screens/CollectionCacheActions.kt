package com.linger.wear.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Dialog
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.ConfirmDialog
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.data.download.CacheCollection
import com.linger.wear.data.download.CollectionCache
import com.linger.wear.data.download.CollectionCacheStatus
import com.linger.wear.ui.components.IconPillButton

private enum class CacheAction(val titleRes: Int) {
    CHOOSE(R.string.library_collection_cache_partial),
    DOWNLOAD(R.string.library_collection_download_title),
    PAUSE(R.string.library_collection_cache_pause_title),
    DELETE(R.string.library_collection_cache_delete_title),
}

@Composable
internal fun CollectionCacheActions(
    cache: CollectionCache,
    snapshot: CacheCollection,
    online: Boolean,
    orderLabel: String,
    onSort: () -> Unit,
) {
    val statusFlow = remember(cache, snapshot) { cache.status(snapshot) }
    val status by key(statusFlow) { statusFlow.collectAsStateWithLifecycle(initialValue = null) }
    var action by remember(snapshot.key) { mutableStateOf(CacheAction.DOWNLOAD) }
    var actionVisible by remember(snapshot.key, online) { mutableStateOf(false) }
    val canDownload = online && snapshot.songs.isNotEmpty()

    com.linger.wear.ui.components.SortBarButton(label = orderLabel, onClick = onSort, leading = {
        val running = status == CollectionCacheStatus.RUNNING
        val complete = status == CollectionCacheStatus.COMPLETE
        val offset = if (online && running) downloadScroll() else Modifier
        val description = when (status) {
            CollectionCacheStatus.RUNNING -> R.string.library_collection_cache_running
            CollectionCacheStatus.COMPLETE -> R.string.library_collection_cache_complete
            CollectionCacheStatus.PARTIAL -> R.string.library_collection_cache_partial
            else -> R.string.library_collection_download
        }
        val label = stringResource(description)
        val tonalColors = IconButtonDefaults.filledTonalIconButtonColors()
        val pendingColors = remember(tonalColors) {
            tonalColors.copy(
                disabledContainerColor = tonalColors.containerColor,
                disabledContentColor = tonalColors.contentColor,
            )
        }
        IconPillButton(
            iconRes = if (complete) R.drawable.sym_check else R.drawable.sym_arrow_downward,
            contentDescription = stringResource(R.string.library_collection_download),
            modifier = Modifier.clipToBounds().semantics { stateDescription = label },
            iconModifier = offset,
            enabled = online && status != null && (status != CollectionCacheStatus.EMPTY || canDownload),
            colors = if (online) pendingColors else tonalColors,
            onClick = {
                action = when (status) {
                    CollectionCacheStatus.RUNNING -> CacheAction.PAUSE
                    CollectionCacheStatus.COMPLETE -> CacheAction.DELETE
                    CollectionCacheStatus.PARTIAL -> CacheAction.CHOOSE
                    CollectionCacheStatus.EMPTY -> CacheAction.DOWNLOAD
                    null -> return@IconPillButton
                }
                actionVisible = true
            },
        )
    })

    Dialog(visible = actionVisible && action == CacheAction.CHOOSE, onDismissRequest = { actionVisible = false }) {
        Column(
            Modifier.fillMaxSize().background(Color.Black).verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp).padding(top = 30.dp, bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(CacheAction.CHOOSE.titleRes), style = MaterialTheme.typography.titleSmall)
            Button(
                enabled = canDownload,
                onClick = { action = CacheAction.DOWNLOAD },
                modifier = Modifier.fillMaxWidth(),
                shape = LingerShapes.pill(),
            ) {
                Text(stringResource(R.string.library_collection_cache_continue), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            Button(onClick = { action = CacheAction.DELETE }, modifier = Modifier.fillMaxWidth(), shape = LingerShapes.pill()) {
                Text(stringResource(R.string.library_collection_cache_delete), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
    }
    ConfirmDialog(
        visible = actionVisible && action != CacheAction.CHOOSE,
        title = stringResource(action.titleRes),
        message = null,
        titleMaxLines = if (action == CacheAction.DOWNLOAD) 3 else 2,
        onConfirm = {
            if (online && actionVisible) {
                actionVisible = false
                when (action) {
                    CacheAction.DOWNLOAD -> if (status != CollectionCacheStatus.COMPLETE && status != CollectionCacheStatus.RUNNING) {
                        cache.start(snapshot)
                    }
                    CacheAction.PAUSE -> cache.pause(snapshot.key)
                    CacheAction.DELETE -> cache.delete(snapshot)
                    CacheAction.CHOOSE -> Unit
                }
            }
        },
        onDismissRequest = { actionVisible = false },
    )
}

@Composable
private fun downloadScroll(): Modifier {
    val offset = remember { Animatable(-1f) }
    LaunchedEffect(offset) {
        while (true) {
            offset.snapTo(-1f)
            offset.animateTo(1f, tween(durationMillis = 1050, easing = LinearEasing))
        }
    }
    return Modifier.graphicsLayer { translationY = offset.value * (size.height + 10.dp.toPx()) }
}
