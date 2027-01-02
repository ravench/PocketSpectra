// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.pocketspectra.i18n.N

/**
 * Themes. The same styles as the other Pocket apps (Kontrast, Feuilleton, Magazin, Terminal), each
 * light and dark, plus the original dark look of Pocket Spectra ("Standard", the default).
 *
 * Every colour of the app is one of the getters below (Accent, Bg, TextDim, …). They read the
 * current [Palette] from snapshot state, so composables and Canvas drawing follow a theme change
 * without any change in the screens; only colours and shapes change, never layout or behaviour.
 */
enum class ThemeStyle(val label: String) {
    STANDARD(N("Standard||Theme")), KONTRAST(N("Kontrast")), FEUILLETON(N("Feuilleton")), MAGAZIN(N("Magazin")), TERMINAL(N("Terminal"));
    val title: String get() = app.pocketspectra.i18n.tr(label)
}

enum class ThemeMode(val label: String) {
    SYSTEM(N("System||Theme")), LIGHT(N("Hell")), DARK(N("Dunkel"));
    val title: String get() = app.pocketspectra.i18n.tr(label)
}

/** All colours and shape sizes of one style in one brightness. */
class Palette(
    val dark: Boolean,
    val accent: Color, val onAccent: Color,
    val accentDim: Color, val onAccentDim: Color,   // filled buttons / containers
    val secondary: Color, val secondaryContainer: Color, val onSecondaryContainer: Color,
    val bg: Color, val surface1: Color, val surface2: Color, val surfaceVariant: Color, val surface3: Color,
    val text: Color, val textDim: Color,
    val outline: Color, val outlineVariant: Color,
    val good: Color, val warn: Color, val bad: Color,
    val canvas: Color,                     // spectrum, waterfall, radar, decoder text
    val radiusS: Dp, val radiusM: Dp, val radiusL: Dp,
    val font: FontFamily = FontFamily.Default, val headlineFont: FontFamily = font,
    selected: Color? = null,
) {
    // background of selected rows: a touch of the accent on the card colour
    val selected: Color = selected ?: lerp(surface1, accent, if (dark) 0.14f else 0.12f)
}

// signal colours that read on dark and on light surfaces
private val GoodD = Color(0xFF5BD67C); private val WarnD = Color(0xFFF2B33D); private val BadD = Color(0xFFEF6461)
private val GoodL = Color(0xFF1B7A36); private val WarnL = Color(0xFF8F5600); private val BadL = Color(0xFFB3261E)

private val StandardDark = Palette(
    dark = true,
    accent = Color(0xFF4FD1C5), onAccent = Color(0xFF00201D),
    accentDim = Color(0xFF29726C), onAccentDim = Color.White,
    secondary = Color(0xFF9CC9FF), secondaryContainer = Color(0xFF243447), onSecondaryContainer = Color(0xFFD6E6FF),
    bg = Color(0xFF0E1116), surface1 = Color(0xFF161B22), surface2 = Color(0xFF1E252E),
    surfaceVariant = Color(0xFF1F262F), surface3 = Color(0xFF26303B),
    text = Color(0xFFE6EDF3), textDim = Color(0xFF8B96A3),
    outline = Color(0xFF3A4552), outlineVariant = Color(0xFF2A333E),
    good = GoodD, warn = WarnD, bad = BadD,
    canvas = Color(0xFF080A0E),
    radiusS = 8.dp, radiusM = 12.dp, radiusL = 16.dp,
    selected = Color(0xFF17332F),
)
private val StandardLight = Palette(
    dark = false,
    accent = Color(0xFF00696B), onAccent = Color.White,
    accentDim = Color(0xFF00696B), onAccentDim = Color.White,
    secondary = Color(0xFF2F5F8F), secondaryContainer = Color(0xFFD6E6F7), onSecondaryContainer = Color(0xFF0B2236),
    bg = Color(0xFFF2F5F7), surface1 = Color(0xFFFFFFFF), surface2 = Color(0xFFE7ECF0),
    surfaceVariant = Color(0xFFE2E8EC), surface3 = Color(0xFFDCE3E8),
    text = Color(0xFF111A22), textDim = Color(0xFF4F5D69),
    outline = Color(0xFF8A99A6), outlineVariant = Color(0xFFC9D3DB),
    good = GoodL, warn = WarnL, bad = BadL,
    canvas = Color(0xFFFFFFFF),
    radiusS = 8.dp, radiusM = 12.dp, radiusL = 16.dp,
)

/**
 * Hacker: phosphor green on black, monospace headings, square corners. Body text keeps the normal
 * font: monospace is about a fifth wider and would cut off labels on a phone.
 */
private val TerminalDark = Palette(
    dark = true,
    accent = Color(0xFF39FF88), onAccent = Color(0xFF00210E),
    accentDim = Color(0xFF0E5C30), onAccentDim = Color(0xFFDFFFEA),
    secondary = Color(0xFFFFC23D), secondaryContainer = Color(0xFF1B2A12), onSecondaryContainer = Color(0xFFE6F5C8),
    bg = Color(0xFF050806), surface1 = Color(0xFF08100B), surface2 = Color(0xFF0F1A13),
    surfaceVariant = Color(0xFF0E1611), surface3 = Color(0xFF15231A),
    text = Color(0xFFC8F5D6), textDim = Color(0xFF6FA583),
    outline = Color(0xFF1F5A35), outlineVariant = Color(0xFF15361F),
    good = Color(0xFF39FF88), warn = Color(0xFFFFC23D), bad = Color(0xFFFF6B6B),
    canvas = Color(0xFF000000),
    radiusS = 0.dp, radiusM = 0.dp, radiusL = 0.dp, headlineFont = FontFamily.Monospace,
)
private val TerminalLight = Palette(
    dark = false,
    accent = Color(0xFF0B7A3B), onAccent = Color.White,
    accentDim = Color(0xFF0B7A3B), onAccentDim = Color.White,
    secondary = Color(0xFF9A6A00), secondaryContainer = Color(0xFFD9E8D2), onSecondaryContainer = Color(0xFF0D2416),
    bg = Color(0xFFEFF3EC), surface1 = Color(0xFFF7FAF5), surface2 = Color(0xFFE3EBDF),
    surfaceVariant = Color(0xFFE0E8DC), surface3 = Color(0xFFD7E2D2),
    text = Color(0xFF0D2416), textDim = Color(0xFF46604F),
    outline = Color(0xFF8DB09A), outlineVariant = Color(0xFFC4D6C9),
    good = GoodL, warn = WarnL, bad = BadL,
    canvas = Color(0xFFF7FAF5),
    radiusS = 0.dp, radiusM = 0.dp, radiusL = 0.dp, headlineFont = FontFamily.Monospace,
)

/** Editorial: paper white, dark red accent, serif headings, nearly square corners. */
private val FeuilletonLight = Palette(
    dark = false,
    accent = Color(0xFF8C1C13), onAccent = Color.White,
    accentDim = Color(0xFF8C1C13), onAccentDim = Color.White,
    secondary = Color(0xFF8C1C13), secondaryContainer = Color(0xFFF1E3E0), onSecondaryContainer = Color(0xFF141414),
    bg = Color(0xFFFCFBF8), surface1 = Color(0xFFF6F4EF), surface2 = Color(0xFFECE9E2),
    surfaceVariant = Color(0xFFF0EEE8), surface3 = Color(0xFFE4E1D9),
    text = Color(0xFF141414), textDim = Color(0xFF5E5E5E),
    outline = Color(0xFFBDBAB2), outlineVariant = Color(0xFFE2DFD8),
    good = GoodL, warn = WarnL, bad = BadL,
    canvas = Color(0xFFFFFFFF),
    radiusS = 2.dp, radiusM = 2.dp, radiusL = 2.dp, headlineFont = FontFamily.Serif,
)
private val FeuilletonDark = Palette(
    dark = true,
    accent = Color(0xFFE8A598), onAccent = Color(0xFF2A0804),
    accentDim = Color(0xFF7A2A20), onAccentDim = Color(0xFFFFECE8),
    secondary = Color(0xFFE8A598), secondaryContainer = Color(0xFF3A2522), onSecondaryContainer = Color(0xFFECE9E2),
    bg = Color(0xFF121212), surface1 = Color(0xFF1A1A1A), surface2 = Color(0xFF242424),
    surfaceVariant = Color(0xFF1E1E1E), surface3 = Color(0xFF2C2C2C),
    text = Color(0xFFECE9E2), textDim = Color(0xFF9C9890),
    outline = Color(0xFF4A4843), outlineVariant = Color(0xFF2C2B28),
    good = GoodD, warn = WarnD, bad = Color(0xFFFF7A70),
    canvas = Color(0xFF0A0A0A),
    radiusS = 2.dp, radiusM = 2.dp, radiusL = 2.dp, headlineFont = FontFamily.Serif,
)

/** Bold: strong blue, white cards on grey, small radius. */
private val KontrastLight = Palette(
    dark = false,
    accent = Color(0xFF1739C9), onAccent = Color.White,
    accentDim = Color(0xFF1739C9), onAccentDim = Color.White,
    secondary = Color(0xFFC2410C), secondaryContainer = Color(0xFFDCE2F7), onSecondaryContainer = Color(0xFF0B0F1A),
    bg = Color(0xFFE9ECF2), surface1 = Color(0xFFFFFFFF), surface2 = Color(0xFFE1E5EE),
    surfaceVariant = Color(0xFFDDE1EA), surface3 = Color(0xFFD5DAE5),
    text = Color(0xFF0B0F1A), textDim = Color(0xFF4A5162),
    outline = Color(0xFFA9B0BF), outlineVariant = Color(0xFFD3D8E2),
    good = GoodL, warn = WarnL, bad = BadL,
    canvas = Color(0xFFFFFFFF),
    radiusS = 4.dp, radiusM = 4.dp, radiusL = 6.dp,
)
private val KontrastDark = Palette(
    dark = true,
    accent = Color(0xFF7D93FF), onAccent = Color(0xFF00105C),
    accentDim = Color(0xFF3D5CFF), onAccentDim = Color.White,
    secondary = Color(0xFFFF7A45), secondaryContainer = Color(0xFF232A45), onSecondaryContainer = Color(0xFFF1F3F9),
    bg = Color(0xFF0B0D14), surface1 = Color(0xFF151927), surface2 = Color(0xFF1C2131),
    surfaceVariant = Color(0xFF191D2A), surface3 = Color(0xFF242A3D),
    text = Color(0xFFF1F3F9), textDim = Color(0xFFA0A7BA),
    outline = Color(0xFF353C52), outlineVariant = Color(0xFF242A3B),
    good = GoodD, warn = WarnD, bad = BadD,
    canvas = Color(0xFF05060A),
    radiusS = 4.dp, radiusM = 4.dp, radiusL = 6.dp,
)

/** Magazine: warm paper, coral accent, big round corners. */
private val MagazinLight = Palette(
    dark = false,
    accent = Color(0xFFB83A14), onAccent = Color.White,
    accentDim = Color(0xFFB83A14), onAccentDim = Color.White,
    secondary = Color(0xFF1F6B78), secondaryContainer = Color(0xFFF6DED3), onSecondaryContainer = Color(0xFF2B211B),
    bg = Color(0xFFFBF6EF), surface1 = Color(0xFFFFFFFF), surface2 = Color(0xFFF3ECE2),
    surfaceVariant = Color(0xFFF1E9DE), surface3 = Color(0xFFEBE2D6),
    text = Color(0xFF2B211B), textDim = Color(0xFF6B5D53),
    outline = Color(0xFFCDBFAF), outlineVariant = Color(0xFFE8DED1),
    good = GoodL, warn = WarnL, bad = BadL,
    canvas = Color(0xFFFFFFFF),
    radiusS = 10.dp, radiusM = 18.dp, radiusL = 24.dp,
)
private val MagazinDark = Palette(
    dark = true,
    accent = Color(0xFFFF8A65), onAccent = Color(0xFF3A0D00),
    accentDim = Color(0xFF9C3A1C), onAccentDim = Color(0xFFFFF1EC),
    secondary = Color(0xFF6CC5D4), secondaryContainer = Color(0xFF3A2A22), onSecondaryContainer = Color(0xFFF4EBE3),
    bg = Color(0xFF1A1512), surface1 = Color(0xFF241D19), surface2 = Color(0xFF2E2621),
    surfaceVariant = Color(0xFF2A221D), surface3 = Color(0xFF382E28),
    text = Color(0xFFF4EBE3), textDim = Color(0xFFB8A89B),
    outline = Color(0xFF52463E), outlineVariant = Color(0xFF3A312B),
    good = GoodD, warn = WarnD, bad = BadD,
    canvas = Color(0xFF110D0B),
    radiusS = 10.dp, radiusM = 18.dp, radiusL = 24.dp,
)

/** Current theme. [systemDark] is set by the activity from the system setting. */
object AppTheme {
    var style by mutableStateOf(ThemeStyle.STANDARD)
    var mode by mutableStateOf(ThemeMode.DARK)
    var systemDark by mutableStateOf(true)

    val isDark: Boolean get() = when (mode) { ThemeMode.SYSTEM -> systemDark; ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    val palette: Palette get() = palette(style, isDark)

    fun load(prefs: app.pocketspectra.data.Prefs) {
        style = ThemeStyle.entries.firstOrNull { it.name == prefs.themeStyle } ?: ThemeStyle.STANDARD
        mode = ThemeMode.entries.firstOrNull { it.name == prefs.themeMode } ?: ThemeMode.DARK
    }

    fun set(prefs: app.pocketspectra.data.Prefs, style: ThemeStyle = this.style, mode: ThemeMode = this.mode) {
        this.style = style; this.mode = mode
        prefs.themeStyle = style.name; prefs.themeMode = mode.name
    }

    fun palette(style: ThemeStyle, dark: Boolean): Palette = when (style) {
        ThemeStyle.STANDARD -> if (dark) StandardDark else StandardLight
        ThemeStyle.KONTRAST -> if (dark) KontrastDark else KontrastLight
        ThemeStyle.FEUILLETON -> if (dark) FeuilletonDark else FeuilletonLight
        ThemeStyle.MAGAZIN -> if (dark) MagazinDark else MagazinLight
        ThemeStyle.TERMINAL -> if (dark) TerminalDark else TerminalLight
    }
}

private val P: Palette get() = AppTheme.palette

// App colours (read the current theme)
val Accent: Color get() = P.accent
val AccentDim: Color get() = P.accentDim  // filled buttons / containers
// background of selected or highlighted rows and cards; dimmed text on it still reaches 4.5:1
val Selected: Color get() = P.selected

/** Thin accent frame that marks the selected row/card (the background alone is close to Surface2). */
fun selectedBorder(selected: Boolean): androidx.compose.foundation.BorderStroke? =
    if (selected) androidx.compose.foundation.BorderStroke(1.dp, Accent.copy(alpha = 0.6f)) else null
val Bg: Color get() = P.bg
val Surface1: Color get() = P.surface1
val Surface2: Color get() = P.surface2
val TextDim: Color get() = P.textDim
val TextMain: Color get() = P.text
val Good: Color get() = P.good
val Warn: Color get() = P.warn
val Bad: Color get() = P.bad

// Drawing colours of the spectrum, waterfall, radar and sky plot
val CanvasBg: Color get() = P.canvas
val GridLine: Color get() = P.text.copy(alpha = 0.13f)            // spectrum grid
val GridLineDim: Color get() = P.outline.copy(alpha = if (P.dark) 0.6f else 0.8f)  // radar / sky plot rings and axes
val ScaleText: Color get() = P.textDim                            // frequency scale
val BandText: Color get() = P.text                                // band plan stripe labels
val ChannelMarker: Color get() = P.text.copy(alpha = 0.2f)        // filter width around the tuned frequency
val TuneLine: Color get() = if (P.dark) Color(0xFFFF5A5A) else Color(0xFFD32F2F)  // tuned frequency
val IsDarkTheme: Boolean get() = P.dark

/**
 * Aircraft colour by altitude, the same hues on the radar and on the map: below 5000 ft orange,
 * below 20000 ft green, below 32000 ft blue, above violet. [onLight] gives darker shades for a
 * light background (street map, light themes), otherwise brighter ones for the dark radar.
 */
fun altitudeColor(ft: Int?, onLight: Boolean): Color = when {
    ft == null -> if (onLight) Color(0xFF7A838E) else Color(0xFF8B96A3)
    ft < 5000 -> if (onLight) Color(0xFFCC6A10) else Color(0xFFF2A65A)
    ft < 20000 -> if (onLight) Color(0xFF3E9442) else Color(0xFF8BD17C)
    ft < 32000 -> if (onLight) Color(0xFF1A8BC2) else Color(0xFF6FB8FF)
    else -> if (onLight) Color(0xFF5E5CE6) else Color(0xFFA99BFF)
}

/** Type scale (sp). Every text in the app uses one of these sizes. */
object Type {
    val Tiny = 10.sp      // only for labels drawn on maps, spectrum and radar (12 sp is the smallest text otherwise)
    val Hint = 12.sp      // explanations under controls
    val Caption = 12.sp   // secondary lines, meta data
    val Label = 13.sp     // control labels, compact rows
    val Body = 14.sp
    val Lead = 15.sp      // list item titles
    val Title = 16.sp     // card and section titles
    val Large = 18.sp     // panel titles, callsigns
    val Heading = 20.sp
    val Sheet = 22.sp     // bottom sheet titles
    val Hero = 24.sp      // onboarding page titles, keypad digits
    val Display = 26.sp   // large values (app name, big readouts)
    val Keypad = 32.sp    // frequency in the keypad dialog
}

/** Corner radii (dp); S, M and L follow the theme (square in Terminal, round in Magazin). */
object Corner {
    val XS = 4.dp         // thin bars and indicators
    val S: Dp get() = P.radiusS   // badges, small overlays
    val M: Dp get() = P.radiusM   // cards, list rows, buttons
    val L: Dp get() = P.radiusL   // panels, sheets, canvases
}

private fun scheme(p: Palette): ColorScheme {
    val base = if (p.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = p.accent, onPrimary = p.onAccent,
        primaryContainer = p.accentDim, onPrimaryContainer = p.onAccentDim,
        secondary = p.secondary, secondaryContainer = p.secondaryContainer, onSecondaryContainer = p.onSecondaryContainer,
        tertiary = p.secondary,
        background = p.bg, onBackground = p.text,
        surface = p.bg, onSurface = p.text,
        surfaceVariant = p.surfaceVariant,  // not equal to Surface2, so text on Surface2 keeps its colour
        onSurfaceVariant = p.textDim,
        surfaceContainerLowest = p.surface1, surfaceContainer = p.surface1, surfaceContainerLow = p.surface1,
        surfaceContainerHigh = p.surface2, surfaceContainerHighest = p.surface3,
        surfaceBright = p.surface2, surfaceDim = p.bg, surfaceTint = p.accent,
        outline = p.outline, outlineVariant = p.outlineVariant,
        error = p.bad, onError = if (p.dark) Color(0xFF2A0000) else Color.White,
        inverseSurface = p.text, inverseOnSurface = p.bg, inversePrimary = p.accentDim,
    )
}

/** One type scale for the whole app (sizes in sp, German texts tend to be long); font from the theme.
 * Body line heights are relative (em): a Text with a smaller fontSize keeps tight lines instead of the fixed 24 sp. */
private fun typography(p: Palette) = androidx.compose.material3.Typography().let { t ->
    fun TextStyle.f(ff: FontFamily) = copy(fontFamily = ff)
    val b = p.font; val h = p.headlineFont
    t.copy(
        displayLarge = t.displayLarge.f(h), displayMedium = t.displayMedium.f(h), displaySmall = t.displaySmall.f(h),
        headlineLarge = t.headlineLarge.f(h), headlineMedium = t.headlineMedium.f(h), headlineSmall = t.headlineSmall.f(h),
        titleLarge = t.titleLarge.copy(fontSize = Type.Heading, fontWeight = FontWeight.Bold, fontFamily = h),
        titleMedium = t.titleMedium.copy(fontSize = Type.Title, fontWeight = FontWeight.SemiBold, fontFamily = h),
        titleSmall = t.titleSmall.f(b),
        bodyLarge = t.bodyLarge.copy(fontSize = Type.Lead, lineHeight = 1.4.em, fontFamily = b),
        bodyMedium = t.bodyMedium.copy(fontSize = Type.Body, lineHeight = 1.4.em, fontFamily = b),
        bodySmall = t.bodySmall.copy(fontSize = Type.Caption, lineHeight = 1.35.em, fontFamily = b),
        labelLarge = t.labelLarge.copy(fontSize = Type.Body, fontWeight = FontWeight.SemiBold, fontFamily = b),
        labelMedium = t.labelMedium.f(b), labelSmall = t.labelSmall.f(b),
    )
}

/** Material 3 theme with the colours, shapes and type scale of the current [AppTheme]. */
@Composable
fun PocketSpectraTheme(content: @Composable () -> Unit) {
    val p = AppTheme.palette
    val r = p.radiusM
    MaterialTheme(
        colorScheme = scheme(p),
        typography = typography(p),
        shapes = androidx.compose.material3.Shapes(
            extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(minOf(r, 4.dp)),
            small = androidx.compose.foundation.shape.RoundedCornerShape(p.radiusS),
            medium = androidx.compose.foundation.shape.RoundedCornerShape(r),
            large = androidx.compose.foundation.shape.RoundedCornerShape(p.radiusL),
            extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(p.radiusL + 12.dp),
        ),
    ) {
        // the theme's text colour everywhere, also where no Surface/Scaffold sets a content colour
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides p.text,
            LocalDialogBars provides dialogBars(),
            content = content,
        )
    }
}

/** WCAG contrast ratio of two opaque colours. */
fun contrast(a: Color, b: Color): Double {
    val la = a.luminance() + 0.05
    val lb = b.luminance() + 0.05
    return maxOf(la, lb) / minOf(la, lb).toDouble()
}

/**
 * [c] made darker (light background) or lighter (dark background) in small steps, hue kept,
 * until [ok] holds; for colours chosen for one look (the band plan) used in every theme.
 */
private fun adjusted(c: Color, darkBg: Boolean, ok: (Color) -> Boolean): Color {
    var x = c
    repeat(30) {
        if (ok(x)) return x
        x = lerp(x, if (darkBg) Color.White else Color.Black, 0.06f)
    }
    return x
}

/** A colour as the text of a [Badge] (15 % of itself under it) on [bg], by default [p]'s Surface2: 4.5:1. */
fun badgeColor(c: Color, p: Palette = AppTheme.palette, bg: Color = p.surface2): Color =
    adjusted(c, p.dark) { x -> contrast(x, x.copy(alpha = 0.15f).compositeOver(bg)) >= 4.5 }

/** A colour as a dot or bar (a graphic object) on [bg], by default [p]'s Surface1: 3:1. */
fun markColor(c: Color, p: Palette = AppTheme.palette, bg: Color = p.surface1): Color =
    adjusted(c, p.dark) { x -> contrast(x, bg) >= 3.0 }

