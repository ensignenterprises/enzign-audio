@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.playback

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.library.loadLibrary

/** The playing song's wave, which fills in while the player is open. Null when a plain seek bar should show. */
@Composable
internal fun rememberSongWave(
    waves: SongWaves?,
    library: LibraryApi?,
    progress: PlaybackProgress,
): SongWave? {
    val track = progress.item?.id
    val duration = progress.durationMs
    val wave =
        remember(waves, track, duration) {
            if (track == null || progress.isBook || duration <= 0) null else waves?.of(track, duration)
        }
    LaunchedEffect(wave, duration) {
        if (library == null || track == null) return@LaunchedEffect
        wave?.load(duration, progress.positionMs) { start -> loadLibrary { library.getTrackWaveform(track, start) } }
    }
    return wave?.takeUnless { it.unavailable }
}

/** The whole song as bars. The one being heard moves with the music. */
@Composable
internal fun SongWaveBars(
    wave: SongWave,
    progress: PlaybackProgress,
    position: Float,
    dragging: Boolean,
) {
    val bars by remember(wave, progress.durationMs) { derivedStateOf { wave.bars(progress.durationMs) } }
    val live = !progress.showPlay && !progress.buffering && !dragging
    var elapsed by remember(progress.positionMs, live) { mutableStateOf(0L) }
    LaunchedEffect(progress.positionMs, live) {
        if (live) {
            val began = withFrameMillis { it }
            while (elapsed < 250L) elapsed = withFrameMillis { (it - began).coerceIn(0L, 250L) }
        }
    }
    val played = MaterialTheme.colorScheme.primary
    val here = MaterialTheme.colorScheme.onSurface
    val ahead = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val reverse = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.fillMaxWidth().height(64.dp)) {
        val step = size.width / bars.size
        val current = (position * bars.size).toInt().coerceIn(0, bars.lastIndex)
        val pulse = if (live) wave.pulse(progress.positionMs + (elapsed * progress.speed).toLong()) else 0f
        bars.forEachIndexed { index, level ->
            val swell = if (index == current) 1f + 0.35f * pulse else 1f
            val width = step * 0.58f
            // Round caps add the width of the bar to its height.
            val half = (((0.1f + 0.9f * (level ?: 0f)) * swell).coerceAtMost(1f) * size.height - width) / 2f
            val x = step * (0.5f + if (reverse) bars.lastIndex - index else index)
            val color =
                when {
                    index < current -> played
                    index == current -> here
                    else -> ahead
                }
            drawLine(
                color = color,
                start = Offset(x, center.y - half.coerceAtLeast(0f)),
                end = Offset(x, center.y + half.coerceAtLeast(0f)),
                strokeWidth = width,
                cap = StrokeCap.Round,
            )
        }
    }
}
