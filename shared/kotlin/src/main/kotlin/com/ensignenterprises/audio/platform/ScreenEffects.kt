package com.ensignenterprises.audio.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import java.io.FileNotFoundException
import java.io.InputStream

internal val LocalBackHandler = staticCompositionLocalOf<@Composable (Boolean, () -> Unit) -> Unit> { { _, _ -> } }

/** Page Up and Page Down on a keyboard. True turns forward. */
internal val LocalPageKeys = staticCompositionLocalOf<@Composable ((Boolean) -> Unit) -> Unit> { {} }
internal val LocalOnStop = staticCompositionLocalOf<@Composable (() -> Unit) -> Unit> { {} }
internal val LocalOpenUri = staticCompositionLocalOf<(String) -> Unit> { {} }
internal val LocalNotice = staticCompositionLocalOf<(String) -> Unit> { {} }

/** Opens a file the app ships with, by its path among them. Throws an IOException when it's missing. */
internal val LocalAppFiles = staticCompositionLocalOf<(String) -> InputStream> { { throw FileNotFoundException(it) } }

/** Reads a picture file. Null when it isn't one. */
internal val LocalDecodeImage = staticCompositionLocalOf<(ByteArray) -> ImageBitmap?> { { null } }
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

@Composable
internal fun OnPageKeys(turn: (Boolean) -> Unit) {
    LocalPageKeys.current(turn)
}
