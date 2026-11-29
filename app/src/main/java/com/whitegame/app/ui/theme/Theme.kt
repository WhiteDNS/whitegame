package com.whitegame.app.ui.theme

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import com.whitegame.app.R
import com.whitegame.app.i18n.Language
import com.whitegame.app.i18n.Tr
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.unit.LayoutDirection
import android.provider.Settings
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * WhiteVPN palette: green-tinted neutrals with one emerald accent and amber/red for status.
 *
 * Status colours always sit next to a text label, and good/caution/bad also differ in
 * lightness, so meaning never rests on hue alone.
 */
private class Palette(
    val ink: Color, val panel: Color, val inset: Color, val line: Color, val lineSoft: Color,
    val trace: Color, val trace2: Color, val trace3: Color, val bevel: Color,
    val accent: Color, val accentEnd: Color, val onAccent: Color, val accentSoft: Color,
    val warn: Color, val warnSoft: Color, val bad: Color, val badSoft: Color,
    val glassTop: Color, val glassBottom: Color, val glassEdge: Color, val glow: Color
)

private val DarkPalette = Palette(
    ink = Color(0xFF050E09), panel = Color(0xFF0F1B16), inset = Color(0xFF15231D),
    line = Color(0xFF273730), lineSoft = Color(0xFF1B2A23),
    trace = Color(0xFFE4EEE9), trace2 = Color(0xFF9BA8A2), trace3 = Color(0xFF7E8C86),
    bevel = Color(0x38FFFFFF),
    accent = Color(0xFF3FBE90), accentEnd = Color(0xFF71CDA7), onAccent = Color(0xFF02130C),
    accentSoft = Color(0xFF09251A),
    warn = Color(0xFFE8AA4E), warnSoft = Color(0xFF3F2903), bad = Color(0xFFF07F77), badSoft = Color(0xFF442321),
    glassTop = Color(0x29E4EEE9), glassBottom = Color(0x0AE4EEE9), glassEdge = Color(0x2EE4EEE9),
    glow = Color(0x473FBE90)
)

private val LightPalette = Palette(
    ink = Color(0xFFF1F9F5), panel = Color(0xFFF8FDFB), inset = Color(0xFFECF6F1),
    line = Color(0xFFB9C8C1), lineSoft = Color(0xFFD3E2DB),
    trace = Color(0xFF0A1410), trace2 = Color(0xFF495650), trace3 = Color(0xFF5C6964),
    bevel = Color(0xFFFFFFFF),
    accent = Color(0xFF007E50), accentEnd = Color(0xFF4BAE87), onAccent = Color(0xFFF4FAF7),
    accentSoft = Color(0xFFD6EFE3),
    warn = Color(0xFF7A5200), warnSoft = Color(0xFFFCE4C4), bad = Color(0xFFA92F2F), badSoft = Color(0xFFFFDEDB),
    glassTop = Color(0xDBFFFFFF), glassBottom = Color(0x8CFFFFFF), glassEdge = Color(0xF2FFFFFF),
    glow = Color(0x384BAE87)
)

/** Day / night choice. Unset follows the system; a tap on the header toggle pins it. */
object ThemeMode {
    var dark by mutableStateOf(true)
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    fun load(context: Context) {
        val night = context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        dark = when (prefs(context).getString("theme", null)) {
            "light" -> false
            "dark" -> true
            else -> night
        }
    }

    fun toggle(context: Context) {
        dark = !dark
        prefs(context).edit().putString("theme", if (dark) "dark" else "light").apply()
    }
}

/** Interface language. Unset follows the device; the header switch pins it and restarts the screen. */
object LanguageMode {
    private fun prefs(context: Context) = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    fun load(context: Context) {
        Tr.language = Language.fromTag(prefs(context).getString("language", null)) ?: Language.system()
    }

    fun toggle(activity: Activity) {
        val next = if (Tr.language == Language.PERSIAN) Language.ENGLISH else Language.PERSIAN
        prefs(activity).edit().putString("language", next.tag).apply()
        Tr.language = next
        activity.recreate()
    }
}

private val palette: Palette get() = if (ThemeMode.dark) DarkPalette else LightPalette

// Getters, not values: every read goes through ThemeMode's state, so a toggle recomposes.
val Ink: Color get() = palette.ink
val Panel: Color get() = palette.panel
val Inset: Color get() = palette.inset
val Line: Color get() = palette.line
val LineSoft: Color get() = palette.lineSoft
val Trace: Color get() = palette.trace
val Trace2: Color get() = palette.trace2
val Trace3: Color get() = palette.trace3

/** 1px top highlight that reads as a bevelled panel edge. Replaces drop shadows. */
val Bevel: Color get() = palette.bevel

val Accent: Color get() = palette.accent
val AccentEnd: Color get() = palette.accentEnd
val OnAccent: Color get() = palette.onAccent
val AccentSoft: Color get() = palette.accentSoft
val Warn: Color get() = palette.warn
val WarnSoft: Color get() = palette.warnSoft
val Bad: Color get() = palette.bad
val BadSoft: Color get() = palette.badSoft

/** Emerald fill for the one primary action and the selected item. */
val AccentBrush: Brush get() = Brush.linearGradient(listOf(Accent, AccentEnd))

/** Glass: a translucent fill brightest at the top, a light rim and a top highlight. */
val GlassBrush: Brush get() = Brush.verticalGradient(listOf(palette.glassTop, palette.glassBottom))
val GlassEdge: Color get() = palette.glassEdge

/** Light the glass refracts: a soft emerald glow behind the top of every screen. */
val Glow: Color get() = palette.glow

// Kept so older call sites keep compiling while screens are migrated.
val BwBg get() = Ink
val BwBlack get() = Ink
val BwSurface get() = Panel
val BwSurface2 get() = Inset
val BwSurface3 get() = Line
val BwWhite get() = Trace
val BwTextP get() = Trace
val BwTextS get() = Trace2
val BwTextM get() = Trace3
val BwStroke get() = Line

/**
 * Two materials that are deliberately not interchangeable:
 * instruments read out (square, bracketed); controls get pressed (rounded, filled).
 */
object Shapes {
    val instrument = RoundedCornerShape(28.dp)
    val panel = RoundedCornerShape(22.dp)
    val control = RoundedCornerShape(50)
    val inset = RoundedCornerShape(14.dp)
    val chip = RoundedCornerShape(50)
}

/** 4dp rhythm used for every gap in the app. */
object Space {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    /** Screen side margin. */
    val edge = 18.dp
}

private val Mono = FontFamily.Monospace

private val Vazirmatn = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal),
    Font(R.font.vazirmatn_medium, FontWeight.Medium),
    Font(R.font.vazirmatn_semibold, FontWeight.SemiBold),
    Font(R.font.vazirmatn_bold, FontWeight.Bold),
    Font(R.font.vazirmatn_bold, FontWeight.ExtraBold),
    Font(R.font.vazirmatn_bold, FontWeight.Black)
)

/** Persian text uses Vazirmatn; Latin keeps the system face. */
private val Sans: FontFamily get() = if (Tr.isRtl) Vazirmatn else FontFamily.Default

/** Arabic-script letters join, so tracking that suits Latin caps would break Persian words apart. */
private fun track(latin: Float) = if (Tr.isRtl) 0.sp else latin.sp

/**
 * Personality comes from treatment: extreme weights, extreme tracking (Latin only), and a
 * strict split between mono (measured numbers) and sans (everything else). Getters, so a
 * language switch picks up the matching face.
 */
object Type {
    /** The hero number. Tabular so it does not jitter as digits change. */
    val readout get() = TextStyle(
        fontFamily = Mono, fontWeight = FontWeight.Black,
        fontSize = 46.sp, letterSpacing = (-2).sp, lineHeight = 48.sp
    )
    val readoutSm get() = TextStyle(
        fontFamily = Mono, fontWeight = FontWeight.Bold,
        fontSize = 26.sp, letterSpacing = (-1).sp, lineHeight = 28.sp
    )
    val display get() = TextStyle(
        fontFamily = Sans, fontWeight = FontWeight.ExtraBold, fontSize = 28.sp,
        letterSpacing = track(-0.8f), lineHeight = 36.sp
    )
    val title get() = TextStyle(
        fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 19.sp,
        letterSpacing = track(-0.3f), lineHeight = 26.sp
    )
    val subtitle get() = TextStyle(
        fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 22.sp
    )
    val body get() = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 22.sp)
    val small get() = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 12.5.sp, lineHeight = 19.sp)

    /** The signature label. Panel legends on real instruments are engraved in caps. */
    val legend get() = TextStyle(
        fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = if (Tr.isRtl) 11.5.sp else 10.5.sp,
        letterSpacing = track(1.4f), lineHeight = 16.sp
    )
    val mono get() = TextStyle(
        fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp
    )
    val monoSm get() = TextStyle(
        fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp
    )
    val button get() = TextStyle(
        fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = track(0.2f)
    )
}

/**
 * False when the device has animations turned off (developer options or a battery/accessibility
 * setting). Ambient loops check this so the app does not animate against the user's wishes.
 */
val LocalAnimationsEnabled: ProvidableCompositionLocal<Boolean> = compositionLocalOf { true }

private fun scheme() = (if (ThemeMode.dark) darkColorScheme() else lightColorScheme()).copy(
    primary = Accent,
    onPrimary = OnAccent,
    secondary = Warn,
    onSecondary = Ink,
    background = Ink,
    onBackground = Trace,
    surface = Panel,
    onSurface = Trace,
    surfaceVariant = Inset,
    onSurfaceVariant = Trace2,
    outline = Line,
    error = Bad,
    onError = Ink
)

private fun m3Typography() = Typography(
    headlineLarge = Type.display,
    titleLarge = Type.title,
    titleMedium = Type.subtitle,
    bodyLarge = Type.body,
    bodyMedium = Type.small,
    labelLarge = Type.button,
    labelMedium = Type.legend
)

@Composable
fun WhiteGameTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val animate = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }.getOrDefault(true)
    }
    CompositionLocalProvider(
        LocalAnimationsEnabled provides animate,
        LocalLayoutDirection provides if (Tr.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    ) {
        MaterialTheme(colorScheme = scheme(), typography = m3Typography(), content = content)
    }
}
