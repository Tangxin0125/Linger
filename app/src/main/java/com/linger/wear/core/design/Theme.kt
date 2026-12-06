package com.linger.wear.core.design

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.MotionScheme
import com.linger.wear.R
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.MaterialDynamicColors
import com.google.android.material.color.utilities.SchemeTonalSpot

@Immutable
data class LingerPalettePreset(
    val id: String,
    @StringRes val titleRes: Int,
    val seed: Color,
)

object LingerPalettes {
    val Indigo = LingerPalettePreset("indigo", R.string.palette_indigo, Color(0xFF5B6CFF))
    val Teal = LingerPalettePreset("teal", R.string.palette_teal, Color(0xFF2EC4B6))
    val Rose = LingerPalettePreset("rose", R.string.palette_rose, Color(0xFFFF5C8A))
    val Amber = LingerPalettePreset("amber", R.string.palette_amber, Color(0xFFFFB020))
    val Violet = LingerPalettePreset("violet", R.string.palette_violet, Color(0xFF9B6BFF))
    val Forest = LingerPalettePreset("forest", R.string.palette_forest, Color(0xFF4CAF50))

    val Jasmine = LingerPalettePreset("jasmine", R.string.palette_jasmine, Color(0xFFFBFAF6))

    val presets: List<LingerPalettePreset> = listOf(Indigo, Teal, Rose, Amber, Violet, Forest, Jasmine)
    private val schemes = presets.associate { it.id to lazy { lingerColorScheme(it.seed) } }

    fun byId(id: String): LingerPalettePreset = presets.firstOrNull { it.id == id } ?: Indigo

    fun schemeFor(id: String): ColorScheme = (schemes[id] ?: schemes.getValue(Indigo.id)).value
}

private fun lingerColorScheme(seed: Color): ColorScheme {
    val scheme = SchemeTonalSpot(Hct.fromInt(seed.toArgbInt()), true, 0.0)
    val dynamicColors = MaterialDynamicColors()
    fun color(dynamic: com.google.android.material.color.utilities.DynamicColor): Color =
        Color(dynamic.getArgb(scheme))

    val jasmine = seed == LingerPalettes.Jasmine.seed
    val primary = if (jasmine) seed else color(dynamicColors.primary())
    val secondary = color(dynamicColors.secondary())
    val tertiary = color(dynamicColors.tertiary())
    val onSurface = color(dynamicColors.onSurface())

    return ColorScheme(
        primary = primary,
        primaryDim = color(dynamicColors.primaryContainer()),
        primaryContainer = color(dynamicColors.primaryContainer()),
        onPrimary = if (jasmine) Color(0xFF362D1F) else color(dynamicColors.onPrimary()),
        onPrimaryContainer = color(dynamicColors.onPrimaryContainer()),
        secondary = secondary,
        secondaryDim = color(dynamicColors.secondaryContainer()),
        secondaryContainer = color(dynamicColors.secondaryContainer()),
        onSecondary = color(dynamicColors.onSecondary()),
        onSecondaryContainer = color(dynamicColors.onSecondaryContainer()),
        tertiary = tertiary,
        tertiaryDim = color(dynamicColors.tertiaryContainer()),
        tertiaryContainer = color(dynamicColors.tertiaryContainer()),
        onTertiary = color(dynamicColors.onTertiary()),
        onTertiaryContainer = color(dynamicColors.onTertiaryContainer()),
        surfaceContainerLow = if (jasmine) Color(0xFF1B1B1A) else color(dynamicColors.surfaceContainerLow()),
        surfaceContainer = if (jasmine) Color(0xFF20201F) else color(dynamicColors.surfaceContainer()),
        surfaceContainerHigh = if (jasmine) Color(0xFF2A2A28) else color(dynamicColors.surfaceContainerHigh()),
        onSurface = onSurface,
        onSurfaceVariant = color(dynamicColors.onSurfaceVariant()),
        outline = color(dynamicColors.outline()),
        outlineVariant = color(dynamicColors.outlineVariant()),
        background = Color.Black,
        onBackground = onSurface,
        error = color(dynamicColors.error()),
        errorDim = color(dynamicColors.errorContainer()),
        errorContainer = color(dynamicColors.errorContainer()),
        onError = color(dynamicColors.onError()),
        onErrorContainer = color(dynamicColors.onErrorContainer()),
    )
}

@Composable
fun LingerTheme(
    colorScheme: ColorScheme,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = colorScheme,
        motionScheme = remember { MotionScheme.expressive() },
        content = content,
    )
}

private fun Color.toArgbInt(): Int =
    (alpha * 255).toInt().shl(24) or
        (red * 255).toInt().shl(16) or
        (green * 255).toInt().shl(8) or
        (blue * 255).toInt()
