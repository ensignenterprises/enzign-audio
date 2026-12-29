package com.ensignenterprises.audio.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import java.io.FileNotFoundException
import java.io.InputStream

internal val LocalBackHandler = staticCompositionLocalOf<@Composable (Boolean, () -> Unit) -> Unit> { { _, _ -> } }

/** Page Up and Page Down on a keyboard. True turns forward. */
internal val LocalPageKeys = staticCompositionLocalOf<@Composable ((Boolean) -> Unit) -> Unit> { {} }

/** Ctrl+F or Cmd+F on a keyboard. */
internal val LocalFindKey = staticCompositionLocalOf<@Composable (() -> Unit) -> Unit> { {} }
internal val LocalOnStop = staticCompositionLocalOf<@Composable (() -> Unit) -> Unit> { {} }
internal val LocalOpenUri = staticCompositionLocalOf<(String) -> Unit> { {} }
internal val LocalNotice = staticCompositionLocalOf<(String) -> Unit> { {} }

/** Opens a file the app ships with, by its path among them. Throws an IOException when it's missing. */
internal val LocalAppFiles = staticCompositionLocalOf<(String) -> InputStream> { { throw FileNotFoundException(it) } }

/** Reads a picture file. Null when it isn't one. */
internal val LocalDecodeImage = staticCompositionLocalOf<(ByteArray) -> ImageBitmap?> { { null } }
internal val LocalSystemBars = staticCompositionLocalOf<@Composable (Boolean) -> Unit> { {} }

/** The light of the device's own screen, from 0 to 1 as it looks to the eye. */
internal interface ScreenLight {
    fun current(): Float

    /** Null gives it back to the device. */
    fun set(value: Float?)
}

/** Null where an app can't light the screen, such as on a computer. */
internal val LocalScreenLight = staticCompositionLocalOf<ScreenLight?> { null }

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

@Composable
internal fun OnPageKeys(turn: (Boolean) -> Unit) {
    LocalPageKeys.current(turn)
}

@Composable
internal fun OnFindKey(find: () -> Unit) {
    LocalFindKey.current(find)
}
