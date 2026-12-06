package com.linger.wear.core.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

object LingerToastBus {
    internal val messages = Channel<String>(capacity = Channel.UNLIMITED)

    fun post(message: String) {
        messages.trySend(message)
    }

    suspend fun show(message: String) {
        messages.send(message)
    }
}

@Composable
fun LingerToastHost(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        content()

        var message by remember { mutableStateOf<String?>(null) }
        val visibility = remember { Animatable(0f) }

        LaunchedEffect(Unit) {
            for (incoming in LingerToastBus.messages) {
                message = incoming
                visibility.animateTo(1f, tween(180))
                delay(2200)
                visibility.animateTo(0f, tween(220))
                message = null
            }
        }

        val shown = message
        if (shown != null) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val offsetPx = with(density) { 16.dp.toPx() }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 16.dp, end = 16.dp, bottom = 22.dp)
                    .widthIn(max = 300.dp)
                    .graphicsLayer {
                        alpha = visibility.value
                        translationY = (1f - visibility.value) * offsetPx
                    }
                    .clip(LingerShapes.pill())
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Text(
                    text = shown,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
