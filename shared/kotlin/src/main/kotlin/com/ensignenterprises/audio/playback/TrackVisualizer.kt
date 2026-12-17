@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.playback

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.TrackWaveform
import com.ensignenterprises.audio.library.loadLibrary

private const val WINDOW_MS = 60_000L
private const val SIDE_BARS = 24

/** Draw only measured samples. Older servers and busy decoders leave the player unchanged. */
@Composable
internal fun TrackVisualizer(
    api: LibraryApi,
    progress: PlaybackProgress,
) {
    val id = progress.item?.id ?: return
    val start = progress.positionMs / WINDOW_MS * WINDOW_MS
    var wave by remember(id) { mutableStateOf<TrackWaveform?>(null) }
    LaunchedEffect(id, start) {
        wave = loadLibrary { api.getTrackWaveform(id, start) }
    }
    val samples = wave?.takeIf { it.intervalMs == 50 && it.levels.size in 1..1280 && it.startMs >= 0 } ?: return
    var elapsed by remember(id, progress.positionMs, progress.showPlay) { mutableStateOf(0L) }
    LaunchedEffect(id, progress.positionMs, progress.showPlay) {
        if (!progress.showPlay) {
            val began = withFrameMillis { it }
            while (elapsed < 250L) {
                elapsed = withFrameMillis { (it - began).coerceIn(0L, 250L) }
            }
        }
    }
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.fillMaxWidth().height(46.dp)) {
        val at = progress.positionMs + (elapsed * progress.speed).toLong()
        val step = size.width / (SIDE_BARS * 2 + 1)
        for (delta in -SIDE_BARS..SIDE_BARS) {
            val level = samples.levelAt(at + delta * samples.intervalMs.toLong())
            val height = (size.height * level / 2f).coerceAtLeast(1f)
            val x = center.x + delta * step
            drawLine(
                if (delta <= 0) accent else muted.copy(alpha = 0.45f),
                Offset(x, center.y - height),
                Offset(x, center.y + height),
                strokeWidth = step * 0.55f,
                cap = StrokeCap.Round,
            )
        }
    }
}

internal fun TrackWaveform.levelAt(at: Long): Float {
    val index = if (at >= startMs && intervalMs > 0) (at - startMs) / intervalMs else -1L
    if (index !in 0L until levels.size.toLong()) return 0f
    val sample = levels[index.toInt()]
    val next = levels.getOrNull(index.toInt() + 1) ?: sample
    val fraction = ((at - startMs) % intervalMs).toFloat() / intervalMs
    return ((sample + (next - sample) * fraction) / 255f).coerceIn(0f, 1f)
}
