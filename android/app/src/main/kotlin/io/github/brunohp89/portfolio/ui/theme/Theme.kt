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
    surfaceContainer = GraphiteDark.surface,
    surfaceContainerHigh = GraphiteDark.surfaceHigh,
    outline = GraphiteDark.outline,
    outlineVariant = GraphiteDark.outline,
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
    surfaceContainer = GraphiteLight.surface,
    surfaceContainerHigh = GraphiteLight.surfaceHigh,
    outline = GraphiteLight.outline,
    outlineVariant = GraphiteLight.outline,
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
