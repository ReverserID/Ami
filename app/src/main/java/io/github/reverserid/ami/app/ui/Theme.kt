package io.github.reverserid.ami.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import io.github.reverserid.ami.proto.DxProto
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
 * Ami palette — modern calm. Soft sage-ivory paper, dark olive-sage accent used
 * sparingly on primary actions, status dots and small stat ink. White cards float on paper
 * without a pink wash.
 */
@Immutable
object DxColors {
    /** Primary sage accent — deep olive-sage, used sparingly on primary buttons and stat ink. */
    val BrandRed = Color(0xFF5D6B3F)
    val BrandRedDeep = Color(0xFF4E5B33)
    /** Paper & ink (light calm base). */
    val Paper = Color(0xFFF5F7EF)
    val Ink = Color(0xFF1B2015)
    val InkSoft = Color(0xFF6B7363)
    val Hairline = Color(0xFFE2E7D8)
    val Blush = Color(0xFFE6EFD7)
    /** Warm near-white used for elevated cards on the ivory paper. */
    val CardSurface = Color(0xFFFFFCF6)

    /** Muted semantic accents. */
    val SoftSage = Color(0xFF6B7D46)
    val WarmAmber = Color(0xFF8A9564)
    val MutedLavender = Color(0xFF7F8F79)
    val CalmBlue = Color(0xFF6A7A5C)
    val SoftError = Color(0xFFB85C5C)

    // Stable aliases used across existing components — all now semantically aligned with the sage palette.
    val HyperOsBlue = SoftSage
    val StatusGreen = SoftSage
    val StatusRed = SoftError
    val EvalPurple = MutedLavender
    val LogGreen = SoftSage
    val ErrorRed = SoftError
    val HookHitBlue = CalmBlue
    val WarningAmber = WarmAmber
    val BrandRose = SoftSage
    val SoftRoseContainer = Blush
}

/** Root MIUIX theme wrapper — Monet scheme seeded with sage on a NEUTRAL palette: soft paper surfaces, sage-leaning controls, no color wash. */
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
