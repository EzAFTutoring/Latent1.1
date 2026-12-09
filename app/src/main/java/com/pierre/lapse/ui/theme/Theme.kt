package com.pierre.lapse.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Minimal monochrome palette: white on black, with red only for recording. */
val Accent = Color(0xFFF4F4F5)
val OnAccent = Color(0xFF000000)
val RecordRed = Color(0xFFFF453A)
val Ink = Color(0xFF000000)
val Panel = Color(0xFF0F0F11)
val PanelHigh = Color(0xFF1A1A1D)
val Hairline = Color(0xFF26262A)
val Muted = Color(0xFF8E8E93)

private val scheme = darkColorScheme(
    primary = Accent,
    onPrimary = OnAccent,
    secondary = Color(0xFFBDBDC2),
    onSecondary = OnAccent,
    tertiary = RecordRed,
    background = Ink,
    onBackground = Accent,
    surface = Panel,
    onSurface = Accent,
    surfaceVariant = PanelHigh,
    onSurfaceVariant = Muted,
    surfaceContainer = Panel,
    surfaceContainerHigh = PanelHigh,
    outline = Hairline,
    outlineVariant = Hairline,
)

private val base = Typography()
private val type = base.copy(
    displayLarge = base.displayLarge.copy(fontWeight = FontWeight.Thin),
    displayMedium = base.displayMedium.copy(fontWeight = FontWeight.Thin),
    displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Light),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Light, letterSpacing = (-0.5).sp),
    labelMedium = base.labelMedium.copy(letterSpacing = 1.2.sp),
)

/** Big thin clock digits with fixed-width numbers so they don't jiggle. */
val ClockStyle = TextStyle(fontWeight = FontWeight.Thin, fontFeatureSettings = "tnum", letterSpacing = (-2).sp)

@Composable
fun LapseTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = type, content = content)
}
