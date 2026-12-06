package com.linger.wear.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.model.AuthFailureReason
import com.linger.wear.core.model.ConnectionState
import com.linger.wear.data.AppContainer
import com.linger.wear.data.network.ConnectionManager
import com.linger.wear.data.settings.LingerSettings
import com.linger.wear.ui.components.CapsuleInput
import com.linger.wear.ui.components.ClockScreenScaffold
import com.linger.wear.ui.components.NativeCapsuleField
import com.linger.wear.ui.components.roundScrollPadding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LoginScreen(
    container: AppContainer,
    state: ConnectionState,
    modifier: Modifier = Modifier,
    onConnected: (() -> Unit)? = null,
    handoffOnSuccess: Boolean = false,
    onHandoffStart: () -> Unit = {},
    onHandoffExitStart: () -> Unit = {},
    onHandoffFinished: (() -> Unit)? = null,
) {
    val exit = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var primary by remember { mutableStateOf("") }
    var backup by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    val authError = when ((state as? ConnectionState.AuthFailed)?.reason) {
        AuthFailureReason.CREDENTIALS_UNAVAILABLE -> R.string.backend_auth_unavailable
        AuthFailureReason.INVALID_CREDENTIALS -> R.string.backend_auth_invalid
        null -> null
    }
    var dismissAuthError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var succeeded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val current: LingerSettings = container.settingsRepository.current()
        val savedPassword = withContext(Dispatchers.IO) {
            container.settingsRepository.decryptPassword().orEmpty()
        }
        primary = current.primaryUrl
        backup = current.backupUrl
        username = current.username
        password = savedPassword
        loaded = true
    }

    fun submit() {
        if (busy || succeeded) return
        val cleanPrimary = primary.trim()
        val cleanUser = username.trim()
        val submittedPassword = password
        if (cleanPrimary.isBlank() || cleanUser.isBlank() || submittedPassword.isBlank()) {
            error = R.string.backend_login_required
            return
        }
        dismissAuthError = true
        busy = true
        failed = false
        error = null
        scope.launch {
            val result = container.connectionManager.testCredentials(
                primaryUrl = cleanPrimary,
                backupUrl = backup,
                username = cleanUser,
                password = submittedPassword,
            )
            when (result) {
                is ConnectionManager.TestResult.Ok -> {
                    if (handoffOnSuccess) {
                        succeeded = true
                        delay(520)
                        onHandoffStart()
                    }
                    try {
                        container.connectionManager.saveTestedServer(result)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (handoffOnSuccess) onHandoffFinished?.invoke()
                        busy = false
                        succeeded = false
                        failed = true
                        error = R.string.backend_login_save_failed
                        return@launch
                    }
                    busy = false
                    if (handoffOnSuccess) {
                        onHandoffExitStart()
                        exit.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(520, easing = FastOutSlowInEasing),
                        )
                        onHandoffFinished?.invoke()
                    } else {
                        succeeded = true
                        delay(800)
                        onConnected?.invoke()
                    }
                }

                ConnectionManager.TestResult.AuthFailed -> {
                    busy = false
                    failed = true
                    error = R.string.backend_auth_invalid
                }

                ConnectionManager.TestResult.Unreachable -> {
                    busy = false
                    failed = true
                    error = R.string.backend_login_unreachable
                }
            }
        }
    }

    if (!handoffOnSuccess && !loaded) return

    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer {
                val shown = 1f - exit.value.coerceIn(0f, 1f)
                alpha = shown
                val scale = 1f + 0.14f * (1f - shown)
                scaleX = scale
                scaleY = scale
                val blurPx = 7.dp.toPx() * (1f - shown)
                renderEffect = if (blurPx > 0.5f) {
                    BlurEffect(blurPx, blurPx, TileMode.Clamp)
                } else {
                    null
                }
            },
    ) {
        ServerFormList(firstRun = handoffOnSuccess) { item ->
            item("title", "header") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.backend_login_title),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val editable = loaded && !busy && !succeeded
            item("primary", "field") {
                NativeCapsuleField(
                    label = stringResource(R.string.backend_login_server),
                    value = primary,
                    onValueChange = { primary = it; error = null; dismissAuthError = true },
                    enabled = editable,
                    input = CapsuleInput.Uri,
                )
            }
            item("backup", "field") {
                NativeCapsuleField(
                    label = stringResource(R.string.backend_login_backup),
                    value = backup,
                    onValueChange = { backup = it; error = null; dismissAuthError = true },
                    enabled = editable,
                    input = CapsuleInput.Uri,
                )
            }
            item("username", "field") {
                NativeCapsuleField(
                    label = stringResource(R.string.backend_login_username),
                    value = username,
                    onValueChange = { username = it; error = null; dismissAuthError = true },
                    enabled = editable,
                )
            }
            item("password", "field") {
                NativeCapsuleField(
                    label = stringResource(R.string.backend_login_password),
                    value = password,
                    onValueChange = { password = it; error = null; dismissAuthError = true },
                    enabled = editable,
                    input = CapsuleInput.Password,
                )
            }
            val message = error ?: authError.takeUnless { dismissAuthError }
            if (message != null) {
                item("error", "status") {
                    Text(
                        text = stringResource(message),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            item("connect", "button") {
                Button(
                    onClick = ::submit,
                    enabled = loaded && !busy && !succeeded,
                    shape = LingerShapes.pill(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (succeeded) {
                            Icon(
                                painter = painterResource(R.drawable.sym_check),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            stringResource(when {
                                succeeded -> R.string.backend_login_connected
                                busy -> R.string.backend_login_connecting
                                failed -> R.string.backend_login_failed
                                else -> R.string.backend_login_connect
                            }),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

private typealias ServerFormItem = (key: String, type: String, content: @Composable () -> Unit) -> Unit

@Composable
private fun ServerFormList(firstRun: Boolean, content: (ServerFormItem) -> Unit) {
    if (firstRun) {
        val listState = rememberTransformingLazyColumnState()
        ClockScreenScaffold(scrollState = listState) { padding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(top = 16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                content { key, type, row -> item(key, type) { row() } }
            }
        }
    } else {
        val listState = remember { LazyListState() }
        val focusRequester = remember { FocusRequester() }
        val rotary = RotaryScrollableDefaults.behavior(listState)
        ClockScreenScaffold(scrollState = listState) { padding ->
            LazyColumn(
                state = listState,
                contentPadding = padding.roundScrollPadding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                overscrollEffect = null,
                modifier = Modifier
                    .fillMaxSize()
                    .requestFocusOnHierarchyActive()
                    .rotaryScrollable(rotary, focusRequester),
            ) {
                content { key, type, row -> item(key, type) { row() } }
            }
        }
    }
}
