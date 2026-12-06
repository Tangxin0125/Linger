package com.linger.wear.ui.screens

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.Text
import com.linger.wear.R
import com.linger.wear.core.design.LingerShapes
import com.linger.wear.core.i18n.LingerLanguage
import com.linger.wear.data.settings.SettingsRepository
import com.linger.wear.ui.components.ClockScreenScaffold
import com.linger.wear.ui.components.ScreenHeader
import com.linger.wear.ui.components.roundScrollPadding
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun currentLanguageName(): String {
    val resources = LocalResources.current
    val locale = resources.configuration.locales[0] ?: java.util.Locale.ENGLISH
    return remember(locale) { LingerLanguage.fromResolvedLocale(locale).nativeName }
}

@Composable
fun LanguageSettingsScreen(settings: SettingsRepository) {
    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    val language by remember(settings) {
        settings.settings.map { it.interfaceLanguage }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = settings.settings.value.interfaceLanguage)
    val languages = LingerLanguage.entries

    ClockScreenScaffold(scrollState = listState) { padding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = padding.roundScrollPadding(),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "header", contentType = "header") {
                ScreenHeader(stringResource(R.string.language_title))
            }
            items(
                count = languages.size,
                key = { languages[it].tag },
                contentType = { "language" },
            ) { index ->
                val option = languages[index]
                RadioButton(
                    selected = option == language,
                    onSelect = {
                        if (option != language) scope.launch { settings.setInterfaceLanguage(option) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = LingerShapes.pill(),
                ) {
                    Text(
                        text = if (option == LingerLanguage.SYSTEM) {
                            stringResource(R.string.language_system)
                        } else {
                            option.nativeName
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
