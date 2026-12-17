package com.ensignenterprises.audio.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalBackHandler = staticCompositionLocalOf<@Composable (Boolean, () -> Unit) -> Unit> { { _, _ -> } }
internal val LocalOnStop = staticCompositionLocalOf<@Composable (() -> Unit) -> Unit> { {} }
internal val LocalOpenUri = staticCompositionLocalOf<(String) -> Unit> { {} }
internal val LocalNotice = staticCompositionLocalOf<(String) -> Unit> { {} }
internal val LocalSystemBars = staticCompositionLocalOf<@Composable (Boolean) -> Unit> { {} }

@Composable
internal fun BackHandler(
    enabled: Boolean = true,
    onBack: () -> Unit,
) {
    LocalBackHandler.current(enabled, onBack)
}

@Composable
internal fun OnStop(action: () -> Unit) {
    LocalOnStop.current(action)
}
