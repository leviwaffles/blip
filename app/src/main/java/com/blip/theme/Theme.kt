package com.blip.theme

import android.app.Activity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.blip.R
import com.blip.data.ThemeMode

const val DefaultAccent: Int = 0xFF051436.toInt()

/** Selectable accents. Add a new ARGB value here to offer it in Settings. */
val AccentChoices: List<Int> = listOf(
    DefaultAccent,
    0xFFC77398.toInt(),
    0xFF6C8EBF.toInt(),
    0xFF4F9A94.toInt(),
    0xFF9A86C2.toInt(),
    0xFFD9826B.toInt(),
    0xFFB8923F.toInt(),
    0xFF6B7A8F.toInt(),
    0xFF8A4F7D.toInt(),
    0xFF36454F.toInt(),
    0xFF333333.toInt(),
    0xFF2F4A3A.toInt(),
)

private val Paper = Color(0xFFFCFBF4)
private val Ink = Color(0xFF000000)
private val PaperDark = Color(0xFF121210)
private val InkDark = Color(0xFFEDEBE3)
private val CardDark = Color(0xFF1C1C19)

val PlexMono = FontFamily(
    Font(R.font.ibmplexmono_light, FontWeight.Light),
    Font(R.font.ibmplexmono_regular, FontWeight.Normal),
    Font(R.font.ibmplexmono_medium, FontWeight.Medium),
    Font(R.font.ibmplexmono_semibold, FontWeight.SemiBold),
    Font(R.font.ibmplexmono_bold, FontWeight.Bold),
)

@Immutable
data class BlipColors(
    val isDark: Boolean,
    val background: Color,
    val onBackground: Color,
    val muted: Color,
    val card: Color,
    val divider: Color,
    val accent: Color,
    val onAccent: Color,
)

val LocalBlipColors = staticCompositionLocalOf {
    blipColors(dark = false, accent = Color(DefaultAccent))
}

object Blip {
    val colors: BlipColors
        @Composable @ReadOnlyComposable get() = LocalBlipColors.current
}

/** Lifts a very dark accent toward the text color in dark mode so navy stays visible. */
fun visibleAccent(accent: Color, dark: Boolean): Color {
    if (!dark) return accent
    var amount = 0f
    var color = accent
    while (color.luminance() < 0.18f && amount < 0.9f) {
        amount += 0.05f
        color = lerp(accent, InkDark, amount)
    }
    return color
}

fun blipColors(dark: Boolean, accent: Color): BlipColors {
    val background = if (dark) PaperDark else Paper
    val text = if (dark) InkDark else Ink
    val visible = visibleAccent(accent, dark)
    return BlipColors(
        isDark = dark,
        background = background,
        onBackground = text,
        muted = lerp(text, background, 0.42f),
        card = if (dark) CardDark else Color.White,
        divider = text.copy(alpha = 0.09f),
        accent = visible,
        onAccent = if (visible.luminance() > 0.45f) Color.Black else Color.White,
    )
}

private fun Typography.withFont(font: FontFamily) = Typography(
    displayLarge = displayLarge.copy(fontFamily = font),
    displayMedium = displayMedium.copy(fontFamily = font),
    displaySmall = displaySmall.copy(fontFamily = font),
    headlineLarge = headlineLarge.copy(fontFamily = font),
    headlineMedium = headlineMedium.copy(fontFamily = font),
    headlineSmall = headlineSmall.copy(fontFamily = font),
    titleLarge = titleLarge.copy(fontFamily = font),
    titleMedium = titleMedium.copy(fontFamily = font),
    titleSmall = titleSmall.copy(fontFamily = font),
    bodyLarge = bodyLarge.copy(fontFamily = font),
    bodyMedium = bodyMedium.copy(fontFamily = font),
    bodySmall = bodySmall.copy(fontFamily = font),
    labelLarge = labelLarge.copy(fontFamily = font),
    labelMedium = labelMedium.copy(fontFamily = font),
    labelSmall = labelSmall.copy(fontFamily = font),
)

@Composable
fun BlipTheme(mode: ThemeMode, accent: Color, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val animatedAccent by animateColorAsState(accent, tween(350), label = "accent")
    val colors = blipColors(dark, animatedAccent)
    val typography = remember { Typography().withFont(PlexMono) }
    val shapes = remember {
        val eight = RoundedCornerShape(8.dp)
        Shapes(extraSmall = eight, small = eight, medium = eight, large = eight, extraLarge = eight)
    }
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.accent, onPrimary = colors.onAccent,
            secondary = colors.accent, onSecondary = colors.onAccent,
            background = colors.background, onBackground = colors.onBackground,
            surface = colors.background, onSurface = colors.onBackground,
            surfaceVariant = colors.card, onSurfaceVariant = colors.muted,
            surfaceContainer = colors.card, surfaceContainerHigh = colors.card,
            surfaceContainerHighest = lerp(colors.card, colors.onBackground, 0.1f),
            outline = colors.muted, outlineVariant = colors.divider,
        )
    } else {
        lightColorScheme(
            primary = colors.accent, onPrimary = colors.onAccent,
            secondary = colors.accent, onSecondary = colors.onAccent,
            background = colors.background, onBackground = colors.onBackground,
            surface = colors.background, onSurface = colors.onBackground,
            surfaceVariant = colors.card, onSurfaceVariant = colors.muted,
            surfaceContainer = colors.card, surfaceContainerHigh = colors.card,
            surfaceContainerHighest = lerp(colors.card, colors.onBackground, 0.1f),
            outline = colors.muted, outlineVariant = colors.divider,
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }

    CompositionLocalProvider(LocalBlipColors provides colors) {
        MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes) {
            // Screens draw straight on the background, so text and icons need its color by default.
            CompositionLocalProvider(LocalContentColor provides colors.onBackground, content = content)
        }
    }
}
