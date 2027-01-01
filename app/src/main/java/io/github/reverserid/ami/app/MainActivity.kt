package io.github.reverserid.ami.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowInsetsControllerCompat
import io.github.reverserid.ami.app.ui.DxTheme
import io.github.reverserid.ami.app.ui.MainScreen
import io.github.reverserid.ami.app.ui.ThemeMode
import io.github.reverserid.ami.proto.DxProto

class MainActivity : ComponentActivity() {

    private var themeMode by mutableStateOf(ThemeMode.LIGHT)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        themeMode = readSavedThemeMode()
        configureSystemBars(themeMode.isDark(isSystemDark()))

        setContent {
            val systemDark = isSystemInDarkTheme()
            val isDark = themeMode.isDark(systemDark)

            LaunchedEffect(isDark) {
                configureSystemBars(isDark)
            }

            DxTheme(themeMode = themeMode) {
                MainScreen(
                    themeMode = themeMode,
                    onThemeModeChange = { nextMode ->
                        if (themeMode != nextMode) {
                            themeMode = nextMode
                            saveThemeMode(nextMode)
                        }
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        configureSystemBars(themeMode.isDark(isSystemDark()))
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            configureSystemBars(themeMode.isDark(isSystemDark()))
        }
    }

    private fun isSystemDark(): Boolean {
        val nightMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return nightMask == Configuration.UI_MODE_NIGHT_YES
    }

    private fun readSavedThemeMode(): ThemeMode {
        val prefs = getSharedPreferences(DxProto.LOCAL_PREFS, Context.MODE_PRIVATE)
        return ThemeMode.fromPref(prefs.getString(DxProto.KEY_THEME, ThemeMode.LIGHT.prefValue))
    }

    private fun saveThemeMode(mode: ThemeMode) {
        val prefs = getSharedPreferences(DxProto.LOCAL_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(DxProto.KEY_THEME, mode.prefValue).apply()
    }

    private fun configureSystemBars(isDark: Boolean) {
        val barStyle = if (isDark) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        enableEdgeToEdge(
            statusBarStyle = barStyle,
            navigationBarStyle = barStyle,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }
}
