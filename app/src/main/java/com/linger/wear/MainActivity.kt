package com.linger.wear

import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.linger.wear.core.design.LingerPalettes
import com.linger.wear.core.design.LingerTheme
import com.linger.wear.core.design.LingerToastHost
import com.linger.wear.core.i18n.resourcesFor
import com.linger.wear.playback.PlaybackService
import com.linger.wear.ui.LingerRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {

    @Volatile
    private var firstFrameReady = false

    private var openPlayerRequest by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        val splash = installSplashScreen()
        splash.setKeepOnScreenCondition { !firstFrameReady }
        super.onCreate(savedInstanceState)
        val container = (application as LingerApp).container
        container.onActivityStarting()
        enableEdgeToEdge()
        openPlayerRequest = intent?.action == PlaybackService.ACTION_OPEN_PLAYER

        setContent {
            val settingsRepository = container.settingsRepository
            val configuration = LocalConfiguration.current
            val presentation by remember(settingsRepository, configuration) {
                flow {
                    settingsRepository.current()
                    emitAll(settingsRepository.settings)
                }.map { it.paletteId to it.interfaceLanguage }
                    .distinctUntilChanged()
                    .map { (palette, language) ->
                        val locale = language.resolve(configuration.locales[0] ?: java.util.Locale.ENGLISH)
                        LingerPalettes.schemeFor(palette) to resourcesFor(configuration, locale)
                    }
                    .flowOn(Dispatchers.Default)
            }.collectAsStateWithLifecycle(initialValue = null, minActiveState = Lifecycle.State.CREATED)
            var queueReady by remember { mutableStateOf(false) }
            LaunchedEffect(container) {
                if (settingsRepository.current().isConfigured) container.playerConnection.awaitInitialQueue()
                queueReady = true
            }
            val (scheme, interfaceResources) = presentation ?: return@setContent
            LingerTheme(colorScheme = scheme) {
                LaunchedEffect(queueReady) {
                    if (!queueReady) return@LaunchedEffect
                    firstFrameReady = true
                    androidx.compose.runtime.withFrameNanos { }
                    androidx.compose.runtime.withFrameNanos { }
                    com.linger.wear.ui.startupGate.value = true
                    container.onFirstUiFrame()
                }
                CompositionLocalProvider(
                    LocalResources provides interfaceResources,
                    LocalLayoutDirection provides LayoutDirection.Ltr,
                ) {
                    LingerToastHost {
                        if (queueReady) LingerRoot(
                            container = container,
                            openPlayerRequest = openPlayerRequest,
                            onOpenPlayerHandled = { openPlayerRequest = false },
                        )
                    }
                }
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        (application as LingerApp).container.noteUserInteraction()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            (application as LingerApp).container.noteUserInteraction()
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == PlaybackService.ACTION_OPEN_PLAYER) {
            openPlayerRequest = true
        }
    }
}
