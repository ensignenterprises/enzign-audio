package com.ensignenterprises.audio.theme

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

@Suppress("MagicNumber")
private val warmColors =
    darkColorScheme(
        primary = Color(0xFFD9A35B),
        onPrimary = Color(0xFF1A1208),
        background = Color(0xFF12100D),
        onBackground = Color(0xFFF1EBE1),
        surface = Color(0xFF1C1915),
        onSurface = Color(0xFFF1EBE1),
        surfaceVariant = Color(0xFF2E2923),
        onSurfaceVariant = Color(0xFFA59C8D),
        outline = Color(0xFF6E6557),
        error = Color(0xFFE58C7A),
    )

internal class Appearance(
    initial: Boolean,
    private val store: (Boolean) -> Unit,
) {
    var warm by mutableStateOf(initial)
        private set

    fun select(value: Boolean) {
        warm = value
        store(value)
    }
}

internal val LocalAppearance = compositionLocalOf<Appearance?> { null }

@Composable
internal fun ArchiveTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val appearance =
        remember(context) {
            val prefs = context.getSharedPreferences("appearance", 0)
            Appearance(prefs.getBoolean("warm", false)) { prefs.edit().putBoolean("warm", it).apply() }
        }
    val dark = isSystemInDarkTheme()
    val colors =
        when {
            appearance.warm -> warmColors
            dark -> darkColorScheme()
            else -> lightColorScheme()
        }
    CompositionLocalProvider(LocalAppearance provides appearance) {
        SystemBarContrast()
        MaterialTheme(colorScheme = colors, content = content)
    }
}

@Composable
internal fun SystemBarContrast() {
    val light = !isSystemInDarkTheme() && LocalAppearance.current?.warm != true
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: LocalActivity.current?.window
    SideEffect {
        if (window != null) {
            val controls = WindowCompat.getInsetsController(window, view)
            controls.isAppearanceLightStatusBars = light
            controls.isAppearanceLightNavigationBars = light
        }
    }
}
