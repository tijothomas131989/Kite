package app.kite.probe.ui

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import app.kite.probe.core.DashPalettes
import app.kite.probe.core.FontKind
import app.kite.probe.core.Palette
import app.kite.probe.log.AppLog

/** The palette of the theme being drawn. Gauges and cards read it. */
val LocalPalette = staticCompositionLocalOf { DashPalettes.default }

fun Long.c(): Color = Color(this.toInt())

/** The chosen theme, saved on the device (D38). */
object ThemeStore {
    private const val PREFS = "ui"
    private const val KEY = "theme"

    var current: Palette by mutableStateOf(DashPalettes.default)
        private set

    fun load(context: Context) {
        current = DashPalettes.byId(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))
    }

    fun choose(context: Context, p: Palette) {
        current = p
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, p.id).apply()
        AppLog.i("ui", "Theme: ${p.name}")
    }
}

private fun FontKind.family(): FontFamily = when (this) {
    FontKind.DEFAULT -> FontFamily.Default
    FontKind.SANS -> FontFamily.SansSerif
    FontKind.SERIF -> FontFamily.Serif
    FontKind.MONO -> FontFamily.Monospace
}

private fun typography(f: FontFamily): Typography {
    val b = Typography()
    fun TextStyle.f() = copy(fontFamily = f)
    return Typography(
        displayLarge = b.displayLarge.f(), displayMedium = b.displayMedium.f(), displaySmall = b.displaySmall.f(),
        headlineLarge = b.headlineLarge.f(), headlineMedium = b.headlineMedium.f(), headlineSmall = b.headlineSmall.f(),
        titleLarge = b.titleLarge.f(), titleMedium = b.titleMedium.f(), titleSmall = b.titleSmall.f(),
        bodyLarge = b.bodyLarge.f(), bodyMedium = b.bodyMedium.f(), bodySmall = b.bodySmall.f(),
        labelLarge = b.labelLarge.f(), labelMedium = b.labelMedium.f(), labelSmall = b.labelSmall.f(),
    )
}

internal fun onColour(bg: Long): Color =
    if (DashPalettes.contrast(bg, 0xFF000000) >= DashPalettes.contrast(bg, 0xFFFFFFFF)) Color.Black else Color.White

private fun scheme(p: Palette): ColorScheme {
    val accent = p.accent.c()
    val onAccent = onColour(p.accent)
    val bg = p.background.c()
    val card = p.card.c()
    val text = p.text.c()
    val muted = p.muted.c()
    val track = p.track.c()
    val outline = (p.border ?: p.muted).c()
    val bad = p.bad.c()
    // Selected chips, indicators and filled containers are a wash of the accent on the card:
    // left unset, Material paints them its own purple whatever the theme.
    val wash = accent.copy(alpha = 0.28f).compositeOver(card)
    val base = if (p.dark) {
        darkColorScheme(
            primary = accent, onPrimary = onAccent, secondary = accent, onSecondary = onAccent,
            background = bg, onBackground = text, surface = bg, onSurface = text,
            surfaceVariant = track, onSurfaceVariant = muted,
            surfaceContainerLowest = card, surfaceContainerLow = card, surfaceContainer = card,
            surfaceContainerHigh = card, surfaceContainerHighest = card,
            outline = outline, error = bad,
        )
    } else {
        lightColorScheme(
            primary = accent, onPrimary = onAccent, secondary = accent, onSecondary = onAccent,
            background = bg, onBackground = text, surface = bg, onSurface = text,
            surfaceVariant = track, onSurfaceVariant = muted,
            surfaceContainerLowest = card, surfaceContainerLow = card, surfaceContainer = card,
            surfaceContainerHigh = card, surfaceContainerHighest = card,
            outline = outline, error = bad,
        )
    }
    return base.copy(
        primaryContainer = wash, onPrimaryContainer = text,
        secondaryContainer = wash, onSecondaryContainer = text,
        tertiary = accent, onTertiary = onAccent, tertiaryContainer = wash, onTertiaryContainer = text,
        errorContainer = bad.copy(alpha = 0.28f).compositeOver(card), onErrorContainer = text,
        surfaceTint = accent, surfaceBright = card, surfaceDim = bg, outlineVariant = track,
        inverseSurface = text, inverseOnSurface = bg, inversePrimary = accent,
    )
}

/** Draws [content] in palette [p]: Material colours, fonts and the dashboard palette. */
@Composable
fun ProvidePalette(p: Palette, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme(p), typography = typography(p.font.family())) {
        // Text without its own colour follows the theme, also on transparent containers
        // (it was black on dark themes in the Papers, Expenses and Health tabs).
        CompositionLocalProvider(LocalPalette provides p, LocalContentColor provides p.text.c(), content = content)
    }
}

/** The whole app in the chosen theme. */
@Composable
fun KiteTheme(content: @Composable () -> Unit) = ProvidePalette(ThemeStore.current, content)
