package com.example.ui.theme

import android.provider.Settings
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val FluxDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = ObsidianDeep,
    primaryContainer = ElectricCyanDim,
    onPrimaryContainer = ElectricCyan,
    secondary = NeonIris,
    onSecondary = TextPrimary,
    secondaryContainer = NeonIrisDim,
    onSecondaryContainer = TextPrimary,
    tertiary = MintSignal,
    onTertiary = ObsidianDeep,
    tertiaryContainer = MintSignalDim,
    onTertiaryContainer = MintSignal,
    background = ObsidianVoid,
    onBackground = TextPrimary,
    surface = SlateGlass,
    onSurface = TextPrimary,
    surfaceVariant = SlateElevated,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = ObsidianDeep,
    surfaceContainerLow = ObsidianVoid,
    surfaceContainer = SlateGlass,
    surfaceContainerHigh = SlateElevated,
    surfaceContainerHighest = SlatePressed,
    outline = FrostHairlineStrong,
    outlineVariant = FrostHairline,
    error = CrimsonAlert,
    onError = TextPrimary,
    errorContainer = CrimsonAlertDim,
    onErrorContainer = CrimsonAlert
)

private val FluxShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Immutable
data class FluxVisualPrefs(
    val signatureRgbGlass: Boolean = false,
    val reducedMotion: Boolean = false
)

val LocalFluxVisualPrefs = compositionLocalOf { FluxVisualPrefs() }

@Composable
fun FluxFetchTheme(
    signatureRgbGlass: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemReducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }

    val visualPrefs = FluxVisualPrefs(
        signatureRgbGlass = signatureRgbGlass && !systemReducedMotion,
        reducedMotion = systemReducedMotion
    )

    CompositionLocalProvider(LocalFluxVisualPrefs provides visualPrefs) {
        MaterialTheme(
            colorScheme = FluxDarkColorScheme,
            typography = FluxTypography,
            shapes = FluxShapes,
            content = content
        )
    }
}
