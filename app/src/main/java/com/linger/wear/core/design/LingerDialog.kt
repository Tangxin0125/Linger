package com.linger.wear.core.design

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.linger.wear.R

@Composable
fun ConfirmDialog(
    visible: Boolean,
    title: String,
    message: String?,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
    showDismissButton: Boolean = true,
    confirmButtonModifier: Modifier = Modifier,
    titleMaxLines: Int = 2,
) {
    val text: (@Composable () -> Unit)? = message?.takeIf { it.isNotBlank() }?.let { body ->
        { Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    val dismiss: (@Composable RowScope.() -> Unit) = if (showDismissButton) {
        {
            CircleAction(icon = R.drawable.sym_close, description = stringResource(R.string.action_cancel), primary = false) {
                onDismissRequest()
            }
        }
    } else {
        {}
    }
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = titleMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = text,
        confirmButton = {
            CircleAction(
                icon = R.drawable.sym_check,
                description = stringResource(R.string.action_confirm),
                primary = true,
                modifier = confirmButtonModifier,
                onClick = onConfirm,
            )
        },
        dismissButton = dismiss,
    )
}

@Composable
private fun RowScope.CircleAction(
    icon: Int,
    description: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val buttonModifier = modifier.size(54.dp)
    val shapes = IconButtonDefaults.shapes(shape = CircleShape)
    if (primary) {
        FilledIconButton(onClick = onClick, modifier = buttonModifier, shapes = shapes) {
            Icon(painterResource(icon), contentDescription = description, modifier = Modifier.size(26.dp))
        }
    } else {
        FilledTonalIconButton(onClick = onClick, modifier = buttonModifier, shapes = shapes) {
            Icon(painterResource(icon), contentDescription = description, modifier = Modifier.size(26.dp))
        }
    }
}
