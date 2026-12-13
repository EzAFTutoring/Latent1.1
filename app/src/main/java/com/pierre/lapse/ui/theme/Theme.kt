package com.pierre.lapse.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.pierre.lapse.R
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

/** Soft serif for times and headings, typewriter mono for small labels. */
val Serif = FontFamily(Font(R.font.instrument_serif_regular))
val Mono = FontFamily(Font(R.font.plex_mono_regular, FontWeight.Normal), Font(R.font.plex_mono_medium, FontWeight.Medium))

private val base = Typography()
private val type = base.copy(
    displayLarge = base.displayLarge.copy(fontFamily = Serif, fontWeight = FontWeight.Normal),
    displayMedium = base.displayMedium.copy(fontFamily = Serif, fontWeight = FontWeight.Normal),
    displaySmall = base.displaySmall.copy(fontFamily = Serif, fontWeight = FontWeight.Normal),
    headlineMedium = base.headlineMedium.copy(fontFamily = Serif, fontWeight = FontWeight.Normal),
    labelMedium = base.labelMedium.copy(fontFamily = Mono, fontWeight = FontWeight.Medium, letterSpacing = 2.sp),
    labelSmall = base.labelSmall.copy(fontFamily = Mono, letterSpacing = 1.5.sp),
)

/** Big thin clock digits with fixed-width numbers so they don't jiggle. */
val ClockStyle = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum", letterSpacing = (-1).sp)

@Composable
fun LapseTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = type, content = content)
}
