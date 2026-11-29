package com.whitegame.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whitegame.app.i18n.Tr
import com.whitegame.app.i18n.hasPersian

/**
 * Design tokens shared with WhiteAesther (shadcn/ui values, green primary): near-black neutral
 * surfaces lit from the top, 15 % borders and a 10 px radius. Dark is the default theme.
 */
@Immutable
internal data class UiColors(
    val dark: Boolean,
    val background: Color,
    val foreground: Color,
    val card: Color,
    val cardTop: Color,
    val sidebar: Color,
    val sidebarFoot: Color,
    val popover: Color,
    val primary: Color,
    val primaryForeground: Color,
    val secondary: Color,
    val muted: Color,
    val mutedForeground: Color,
    val accent: Color,
    val destructive: Color,
    val warning: Color,
    val border: Color,
    val borderStrong: Color,
    val ring: Color,
) {
    companion object {
        val Dark = UiColors(
            dark = true,
            background = hsl(220f, 9f, 4f),
            foreground = hsl(0f, 0f, 95f),
            card = hsl(225f, 8f, 9f),
            cardTop = hsl(225f, 8f, 11f),
            sidebar = hsl(220f, 8f, 7f),
            sidebarFoot = hsl(220f, 9f, 4.5f),
            popover = hsl(0f, 0f, 9f),
            primary = hsl(142.1f, 70.6f, 45.3f),
            primaryForeground = hsl(144.9f, 80.4f, 10f),
            secondary = hsl(240f, 3.7f, 15.9f),
            muted = hsl(0f, 0f, 15f),
            mutedForeground = hsl(240f, 5f, 64.9f),
            accent = hsl(12f, 6.5f, 15.1f),
            destructive = hsl(0f, 62.8f, 45f),
            warning = hsl(38f, 92f, 50f),
            border = hsl(225f, 7f, 15f),
            borderStrong = hsl(225f, 7f, 19f),
            ring = hsl(142.4f, 71.8f, 29.2f),
        )
        val Light = UiColors(
            dark = false,
            background = hsl(0f, 0f, 100f),
            foreground = hsl(240f, 10f, 3.9f),
            card = hsl(0f, 0f, 100f),
            cardTop = hsl(0f, 0f, 100f),
            sidebar = hsl(240f, 4.8f, 98f),
            sidebarFoot = hsl(240f, 4.8f, 96f),
            popover = hsl(0f, 0f, 100f),
            primary = hsl(142.1f, 76.2f, 36.3f),
            primaryForeground = hsl(355.7f, 100f, 97.3f),
            secondary = hsl(240f, 4.8f, 95.9f),
            muted = hsl(240f, 4.8f, 95.9f),
            mutedForeground = hsl(240f, 3.8f, 46.1f),
            accent = hsl(240f, 4.8f, 95.9f),
            destructive = hsl(0f, 84.2f, 60.2f),
            warning = hsl(38f, 92f, 45f),
            border = hsl(240f, 5.9f, 90f),
            borderStrong = hsl(240f, 5.9f, 84f),
            ring = hsl(142.1f, 76.2f, 36.3f),
        )
    }
}

/** CSS hsl(): hue in degrees, saturation and lightness in percent. */
internal fun hsl(h: Float, s: Float, l: Float, alpha: Float = 1f): Color = Color.hsl(h, s / 100f, l / 100f, alpha)

internal object UiFonts {
    val inter = FontFamily(
        Font("font/inter_regular.ttf", FontWeight.Normal),
        Font("font/inter_medium.ttf", FontWeight.Medium),
        Font("font/inter_semibold.ttf", FontWeight.SemiBold),
        Font("font/inter_bold.ttf", FontWeight.Bold),
    )

    /** Persian reads best in Vazirmatn, which also carries Latin for mixed strings. */
    val vazirmatn = FontFamily(
        Font("font/vazirmatn_regular.ttf", FontWeight.Normal),
        Font("font/vazirmatn_medium.ttf", FontWeight.Medium),
        Font("font/vazirmatn_semibold.ttf", FontWeight.SemiBold),
        Font("font/vazirmatn_bold.ttf", FontWeight.Bold),
    )

    val mono = FontFamily(
        Font("font/plexmono_regular.ttf", FontWeight.Normal),
        Font("font/plexmono_medium.ttf", FontWeight.Medium),
    )

    /** The family that can actually draw [text]: Vazirmatn whenever it contains Persian letters. */
    fun forText(text: String, monospace: Boolean = false): FontFamily = when {
        hasPersian(text) -> vazirmatn
        monospace -> mono
        Tr.isRtl -> vazirmatn
        else -> inter
    }
}

/** Type ramp in WhiteAesther's pixel sizes (Tailwind text-xs/sm and its 11.5–15 px custom steps). */
internal object UiType {
    val pageTitle = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp, lineHeight = 28.sp)
    val cardTitle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp, lineHeight = 22.sp)
    val body = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp)
    val bodyStrong = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
    val small = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp)
    val caption = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 17.sp)
    val legend = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp, lineHeight = 14.sp)
    val button = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
    val buttonSmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp)
    val mono = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.Normal, lineHeight = 18.sp)
    val readout = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.6).sp, lineHeight = 40.sp)
}

internal object UiShape {
    val lg = 10.dp
    val md = 8.dp
    val sm = 6.dp
}

internal val LocalUiColors = staticCompositionLocalOf { UiColors.Dark }

@Composable
internal fun UiTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalUiColors provides if (dark) UiColors.Dark else UiColors.Light,
        LocalLayoutDirection provides if (Tr.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        content = content
    )
}

internal val ui: UiColors
    @Composable get() = LocalUiColors.current
