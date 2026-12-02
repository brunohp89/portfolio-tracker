package io.github.brunohp89.portfolio.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable

private val DarkScheme = darkColorScheme(
    primary = GraphiteDark.accent,
    onPrimary = GraphiteDark.onAccent,
    primaryContainer = GraphiteDark.accent.copy(alpha = 0.14f),
    onPrimaryContainer = GraphiteDark.accent,
    secondaryContainer = GraphiteDark.accent.copy(alpha = 0.14f),
    onSecondaryContainer = GraphiteDark.accent,
    background = GraphiteDark.background,
    onBackground = GraphiteDark.onSurface,
    surface = GraphiteDark.background,
    onSurface = GraphiteDark.onSurface,
    surfaceVariant = GraphiteDark.surfaceHigh,
    onSurfaceVariant = GraphiteDark.onSurfaceMuted,
    surfaceContainerLowest = GraphiteDark.background,
    surfaceContainerLow = GraphiteDark.surface,
    surfaceContainer = GraphiteDark.surface,
    surfaceContainerHigh = GraphiteDark.surfaceHigh,
    surfaceContainerHighest = GraphiteDark.surfaceHigh,
    surfaceBright = GraphiteDark.surfaceHigh,
    surfaceDim = GraphiteDark.background,
    surfaceTint = GraphiteDark.accent,
    secondary = GraphiteDark.accent,
    onSecondary = GraphiteDark.onAccent,
    tertiary = GraphiteDark.accent,
    onTertiary = GraphiteDark.onAccent,
    tertiaryContainer = GraphiteDark.surfaceHigh,
    onTertiaryContainer = GraphiteDark.onSurface,
    inverseSurface = GraphiteDark.onSurface,
    inverseOnSurface = GraphiteDark.background,
    inversePrimary = GraphiteDark.accent,
    // outline: borders that must be seen (fields, controls); outlineVariant: quiet dividers.
    outline = GraphiteDark.outlineStrong,
    outlineVariant = GraphiteDark.outline,
    onError = GraphiteDark.background,
    errorContainer = GraphiteDark.surfaceHigh,
    onErrorContainer = GraphiteDark.down,
    error = GraphiteDark.down,
)

private val LightScheme = lightColorScheme(
    primary = GraphiteLight.accent,
    onPrimary = GraphiteLight.onAccent,
    primaryContainer = GraphiteLight.accent.copy(alpha = 0.10f),
    onPrimaryContainer = GraphiteLight.accent,
    secondaryContainer = GraphiteLight.accent.copy(alpha = 0.10f),
    onSecondaryContainer = GraphiteLight.accent,
    background = GraphiteLight.background,
    onBackground = GraphiteLight.onSurface,
    surface = GraphiteLight.background,
    onSurface = GraphiteLight.onSurface,
    surfaceVariant = GraphiteLight.surfaceHigh,
    onSurfaceVariant = GraphiteLight.onSurfaceMuted,
    surfaceContainerLowest = GraphiteLight.background,
    surfaceContainerLow = GraphiteLight.surface,
    surfaceContainer = GraphiteLight.surface,
    surfaceContainerHigh = GraphiteLight.surfaceHigh,
    surfaceContainerHighest = GraphiteLight.surfaceHigh,
    surfaceBright = GraphiteLight.surfaceHigh,
    surfaceDim = GraphiteLight.background,
    surfaceTint = GraphiteLight.accent,
    secondary = GraphiteLight.accent,
    onSecondary = GraphiteLight.onAccent,
    tertiary = GraphiteLight.accent,
    onTertiary = GraphiteLight.onAccent,
    tertiaryContainer = GraphiteLight.surfaceHigh,
    onTertiaryContainer = GraphiteLight.onSurface,
    inverseSurface = GraphiteLight.onSurface,
    inverseOnSurface = GraphiteLight.background,
    inversePrimary = GraphiteLight.accent,
    // outline: borders that must be seen (fields, controls); outlineVariant: quiet dividers.
    outline = GraphiteLight.outlineStrong,
    outlineVariant = GraphiteLight.outline,
    onError = GraphiteLight.background,
    errorContainer = GraphiteLight.surfaceHigh,
    onErrorContainer = GraphiteLight.down,
    error = GraphiteLight.down,
)

/**
 * App theme. Android's dynamic color is deliberately not used: gains and losses
 * must always have the same colors.
 */
@Composable
fun PortfolioTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMarketColors provides if (darkTheme) DarkMarketColors else LightMarketColors) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            typography = Typography,
            content = content,
        )
    }
}

object PortfolioThemeExtras {
    val market: MarketColors
        @Composable @ReadOnlyComposable
        get() = LocalMarketColors.current
}
