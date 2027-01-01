package com.dynamicxposed.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.dynamicxposed.proto.DxProto
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/** User-selectable theme preference persisted in SharedPreferences [DxProto.LOCAL_PREFS] under [DxProto.KEY_THEME]. */
enum class ThemeMode(val prefValue: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark"),
    ;

    fun toColorSchemeMode(): ColorSchemeMode = when (this) {
        SYSTEM -> ColorSchemeMode.System
        LIGHT -> ColorSchemeMode.Light
        DARK -> ColorSchemeMode.Dark
    }

    fun isDark(systemInDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemInDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun fromPref(value: String?): ThemeMode =
            entries.firstOrNull { it.prefValue.equals(value, ignoreCase = true) } ?: LIGHT
    }
}

/**
 * Yuki (雪) palette — editorial calm. Neutral paper/ink base; the Reverser.ID brand red appears
 * only as a deliberate accent (logo, rules, keylines), never as a wash.
 */
@Immutable
object DxColors {
    /** Reverser.ID brand red, used sparingly. */
    val BrandRed = Color(0xFFD64552)
    val BrandRedDeep = Color(0xFFB04A52)
    /** Paper & ink (light editorial base). */
    val Paper = Color(0xFFFAF7F2)
    val Ink = Color(0xFF2B2529)
    val InkSoft = Color(0xFF8A7E84)
    val Hairline = Color(0xFFE8E0D8)
    val Blush = Color(0xFFF7E9E6)

    /** Muted semantic accents. */
    val SoftSage = Color(0xFF6FA98F)
    val WarmAmber = Color(0xFFC9975A)
    val MutedLavender = Color(0xFF9B8EC7)
    val CalmBlue = Color(0xFF7A9CC6)
    val SoftError = Color(0xFFD9707A)

    // Stable aliases used across existing components.
    val HyperOsBlue = CalmBlue
    val StatusGreen = SoftSage
    val StatusRed = SoftError
    val EvalPurple = MutedLavender
    val LogGreen = SoftSage
    val ErrorRed = SoftError
    val HookHitBlue = CalmBlue
    val WarningAmber = WarmAmber
    val BrandRose = BrandRedDeep
    val SoftRoseContainer = Blush
}

/** Root MIUIX theme wrapper — Monet scheme seeded with brand red on a NEUTRAL palette: near-paper surfaces, red-leaning controls, no pink wash. */
@Composable
fun DxTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit,
) {
    val colorSchemeMode = when (themeMode) {
        ThemeMode.SYSTEM -> ColorSchemeMode.MonetSystem
        ThemeMode.LIGHT -> ColorSchemeMode.MonetLight
        ThemeMode.DARK -> ColorSchemeMode.MonetDark
    }
    val controller = androidx.compose.runtime.remember(colorSchemeMode) {
        ThemeController(
            colorSchemeMode = colorSchemeMode,
            keyColor = DxColors.BrandRed,
            paletteStyle = top.yukonga.miuix.kmp.theme.ThemePaletteStyle.Neutral,
        )
    }
    MiuixTheme(controller = controller, content = content)
}
