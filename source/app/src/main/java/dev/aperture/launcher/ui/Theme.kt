@file:OptIn(ExperimentalTextApi::class)

package dev.aperture.launcher.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.ProvideTextStyle
import androidx.tv.material3.darkColorScheme
import dev.aperture.launcher.R

/** A Aperture theme: background tint, accent colour, and the glyph shown on its bubble. */
data class ApertureThemeSpec(
    val id: String,
    val name: String,
    val bg: Color,
    val accent: Color,
    val glyph: () -> ImageVector,
)

object Themes {
    val all = listOf(
        ApertureThemeSpec("veil", "Aperture", Color(0xFF15171C), Color(0xFFD9FF6B)) { ApertureIcons.Aperture },
        ApertureThemeSpec("aurora", "Aurora", Color(0xFF0E1621), Color(0xFF5EF0C2)) { ApertureIcons.Wave },
        ApertureThemeSpec("ember", "Ember", Color(0xFF1B1411), Color(0xFFFFA45C)) { ApertureIcons.Flame },
        ApertureThemeSpec("haze", "Haze", Color(0xFF17131F), Color(0xFFC9B8FF)) { ApertureIcons.Moon },
        ApertureThemeSpec("glacier", "Glacier", Color(0xFF0F1820), Color(0xFF8FD3FF)) { ApertureIcons.Snowflake },
        ApertureThemeSpec("bloom", "Bloom", Color(0xFF1D1217), Color(0xFFFF8FB1)) { ApertureIcons.Heart },
        ApertureThemeSpec("mono", "Mono", Color(0xFF121212), Color(0xFFF4F5F7)) { ApertureIcons.HalfCircle },
        ApertureThemeSpec("gilded", "Gilded", Color(0xFF0F1116), Color(0xFFF2C94C)) { ApertureIcons.Star },
    )
    val default = all.first()
}

/** The active theme. Compose re-reads it, so changing it restyles everything live. */
object ThemeState {
    var current by mutableStateOf(Themes.default)
        private set

    fun load(context: Context) {
        val id = context.getSharedPreferences("veil", Context.MODE_PRIVATE).getString("theme", null)
        current = Themes.all.firstOrNull { it.id == id } ?: Themes.default
    }

    fun set(context: Context, theme: ApertureThemeSpec) {
        current = theme
        context.getSharedPreferences("veil", Context.MODE_PRIVATE).edit().putString("theme", theme.id).apply()
    }
}

/**
 * Design tokens. The Streamer draws its UI at 1920x1080 (density 2.0) and scales it to the 4K panel,
 * so 1dp = 2 UI px = 4 panel px. Lines are at least 1dp so nothing turns into a blurry hairline.
 * Bg and Accent follow the active theme.
 */
object Aperture {
    val Bg: Color get() = ThemeState.current.bg
    /** The theme's accent, or the focused artwork's colour when "Colours from artwork" is on. */
    val Accent: Color get() = ArtTint.accent ?: ThemeState.current.accent
    val Text = Color(0xFFF4F5F7)
    val Ink = Color(0xFF111318)
    /** Menus are frosted glass: slightly see-through over the blurred page behind them. */
    val Sheet: Color get() = lerp(ThemeState.current.bg, Color.White, 0.1f).copy(alpha = 0.93f)
    val Glass = Color.White.copy(alpha = 0.08f)
    val GlassStrong = Color.White.copy(alpha = 0.12f)
    val Line = Color.White.copy(alpha = 0.16f)
}

private fun manrope(weight: Int) = Font(
    R.font.manrope,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Manrope = FontFamily(manrope(400), manrope(500), manrope(600), manrope(700), manrope(800))

@Composable
fun ApertureTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Aperture.Bg,
            surface = Aperture.Bg,
            onSurface = Aperture.Text,
            onBackground = Aperture.Text,
            primary = Aperture.Text,
        ),
    ) {
        // Colour comes from LocalContentColor (not the text style), so text inside a focused pill can turn dark.
        CompositionLocalProvider(LocalContentColor provides Aperture.Text) {
            ProvideTextStyle(TextStyle(fontFamily = Manrope), content)
        }
    }
}
