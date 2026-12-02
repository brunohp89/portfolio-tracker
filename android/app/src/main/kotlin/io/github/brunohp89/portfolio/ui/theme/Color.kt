package io.github.brunohp89.portfolio.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Graphite palette. Material 3 covers surfaces, text and the accent; the market
 * colors (up, down, warn) live in [MarketColors] because Material has no slot for them.
 * Every text color passes WCAG AA (4.5:1) on its surface in both themes.
 */
internal object GraphiteDark {
    val background = Color(0xFF0F1115)
    val surface = Color(0xFF171A20)
    val surfaceHigh = Color(0xFF1E222A)
    val outline = Color(0xFF2A2F38)
    /** Borders that must be seen (fields, unchecked controls). */
    val outlineStrong = Color(0xFF4A515E)
    val onSurface = Color(0xFFE8EAEE)
    val onSurfaceMuted = Color(0xFF9BA2AE)
    val accent = Color(0xFF8FB0EA)
    val onAccent = Color(0xFF0F1115)
    val up = Color(0xFF5CC197)
    val down = Color(0xFFEE8A78)
    val warn = Color(0xFFE3B65E)
}

internal object GraphiteLight {
    val background = Color(0xFFF5F6F8)
    val surface = Color(0xFFFFFFFF)
    val surfaceHigh = Color(0xFFEEF0F3)
    val outline = Color(0xFFE1E4E9)
    val outlineStrong = Color(0xFFB3B9C3)
    val onSurface = Color(0xFF15181D)
    val onSurfaceMuted = Color(0xFF5B6270)
    val accent = Color(0xFF2D5BB5)
    val onAccent = Color(0xFFFFFFFF)
    val up = Color(0xFF18794E)
    val down = Color(0xFFC0392B)
    val warn = Color(0xFF8A5A00)
}

@Immutable
data class MarketColors(
    val up: Color,
    val down: Color,
    val warn: Color,
    val upSoft: Color,
    val downSoft: Color,
    val warnSoft: Color,
)

internal val DarkMarketColors = MarketColors(
    up = GraphiteDark.up,
    down = GraphiteDark.down,
    warn = GraphiteDark.warn,
    upSoft = GraphiteDark.up.copy(alpha = 0.13f),
    downSoft = GraphiteDark.down.copy(alpha = 0.13f),
    warnSoft = GraphiteDark.warn.copy(alpha = 0.13f),
)

internal val LightMarketColors = MarketColors(
    up = GraphiteLight.up,
    down = GraphiteLight.down,
    warn = GraphiteLight.warn,
    upSoft = GraphiteLight.up.copy(alpha = 0.10f),
    downSoft = GraphiteLight.down.copy(alpha = 0.09f),
    warnSoft = GraphiteLight.warn.copy(alpha = 0.12f),
)

val LocalMarketColors = staticCompositionLocalOf { DarkMarketColors }
