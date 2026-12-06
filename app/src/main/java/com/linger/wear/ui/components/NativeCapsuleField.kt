package com.linger.wear.ui.components

import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doOnTextChanged
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.core.design.LingerShapes

internal enum class CapsuleInput(val nativeType: Int) {
    Text(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT),
    Uri(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI),
    Password(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
}

@Composable
internal fun NativeCapsuleField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    input: CapsuleInput = CapsuleInput.Text,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val editorHeight = with(LocalDensity.current) { typography.bodyMedium.lineHeight.toDp() }
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val editorTextColor = colors.onSurface.toArgb()
    val currentEditorTextColor by rememberUpdatedState(editorTextColor)
    var fieldFocused by remember { mutableStateOf(false) }

    Box(
        modifier
            .fillMaxWidth()
            .background(colors.surfaceContainerLow, LingerShapes.rounded(16.dp))
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (value.isNotEmpty()) {
                Text(
                    text = label,
                    style = typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (value.isEmpty()) {
                    Text(
                        text = label,
                        style = typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                        textAlign = TextAlign.Center,
                    )
                } else if (!fieldFocused) {
                    val restingText = if (input == CapsuleInput.Password) {
                        remember(value) { "•".repeat(value.length) }
                    } else {
                        value
                    }
                    val valueStyle = typography.bodyMedium.copy(
                        color = colors.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    val valueModifier = Modifier.fillMaxWidth().clearAndSetSemantics {}
                    if (input == CapsuleInput.Uri) {
                        val fontSize = valueStyle.fontSize
                        val autoSize = remember(fontSize) {
                            TextAutoSize.StepBased(minFontSize = fontSize * 0.75f, maxFontSize = fontSize)
                        }
                        BasicText(
                            text = restingText,
                            style = valueStyle,
                            modifier = valueModifier,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.MiddleEllipsis,
                            autoSize = autoSize,
                        )
                    } else {
                        Text(
                            text = restingText,
                            style = valueStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Clip,
                            modifier = valueModifier,
                        )
                    }
                }
                AndroidView(
                    factory = { context ->
                        CapsuleEditText(context).apply {
                            background = null
                            setPadding(0, 0, 0, 0)
                            gravity = Gravity.CENTER
                            isSingleLine = true
                            inputType = input.nativeType
                            imeOptions = EditorInfo.IME_ACTION_DONE
                            setTextColor(Color.TRANSPARENT)
                            setHintTextColor(Color.TRANSPARENT)
                            setHighlightColor(colors.primary.copy(alpha = 0.35f).toArgb())
                            textCursorDrawable?.setTint(colors.primary.toArgb())
                            textSize = typography.bodyMedium.fontSize.value
                            letterSpacing = 0f
                            includeFontPadding = false
                            setLineSpacing(0f, 1f)
                            setOnFocusChangeListener { _, focused ->
                                setTextColor(if (focused) currentEditorTextColor else Color.TRANSPARENT)
                                fieldFocused = focused
                            }
                            doOnTextChanged { text, _, _, _ ->
                                if (!syncingValue) currentOnValueChange(text?.toString().orEmpty())
                                postInvalidateOnAnimation()
                            }
                            setOnEditorActionListener { field, actionId, _ ->
                                if (actionId == EditorInfo.IME_ACTION_DONE) {
                                    context.getSystemService(InputMethodManager::class.java)
                                        ?.hideSoftInputFromWindow(field.windowToken, 0)
                                    true
                                } else {
                                    false
                                }
                            }
                            addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                                val width = right - left
                                if (width > 0 && width != oldRight - oldLeft) {
                                    bringPointIntoView(selectionEnd.coerceAtLeast(0))
                                }
                            }
                        }
                    },
                    update = { field ->
                        if (field.isEnabled != enabled) field.isEnabled = enabled
                        if (!TextUtils.equals(field.hint, label)) field.hint = label
                        val textColor = if (field.hasFocus()) editorTextColor else Color.TRANSPARENT
                        if (field.currentTextColor != textColor) field.setTextColor(textColor)
                        field.syncValue(value)
                    },
                    modifier = Modifier.fillMaxWidth().height(editorHeight),
                )
            }
        }
    }
}

private class CapsuleEditText(context: Context) : EditText(context) {
    var syncingValue = false
        private set

    fun syncValue(value: String) {
        if (TextUtils.equals(text, value)) return
        syncingValue = true
        try {
            setText(value)
            val end = text.length
            setSelection(end)
            bringPointIntoView(end)
        } finally {
            syncingValue = false
        }
    }
}
