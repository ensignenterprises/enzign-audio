package com.ensignenterprises.audio.playback

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.library.LibraryText

@Composable
internal fun PlaybackSeekBar(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    wave: SongWave? = null,
) {
    var dragPosition by remember(player, progress.itemIndex, progress.item?.id) { mutableStateOf<Float?>(null) }
    val end = progress.durationMs.coerceAtLeast(1).toFloat()
    val position = (dragPosition ?: progress.positionMs.toFloat()).coerceIn(0f, end)
    val slider = remember(end) { SliderState(position, trackRange = 0f..end) }
    SideEffect { slider.value = position }
    val seek = LibraryText.SEEK
    val enabled = progress.canSeek && progress.durationMs > 0
    Slider(
        state = slider,
        onValueChange = { dragPosition = it },
        onValueChangeFinished = {
            dragPosition?.let { player.seekTo(it.toLong()) }
            dragPosition = null
        },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = seek },
        thumb = {
            // The wave marks the place itself.
            if (wave == null) {
                val color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                Box(Modifier.size(10.dp).background(color, CircleShape))
            }
        },
        track = {
            if (wave == null) {
                SeekTicks(it.value / end, enabled)
            } else {
                SongWaveBars(wave, progress, it.value / end, dragPosition != null)
            }
        },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(playbackTime(dragPosition?.toLong() ?: progress.positionMs), style = MaterialTheme.typography.labelMedium)
        Text(
            if (progress.durationMs > 0) "−${playbackTime(progress.trackRemainingMs(position.toLong()))}" else "—:—",
            style = MaterialTheme.typography.labelMedium,
        )
    }
    PlaybackNote(progress, dragging = dragPosition != null)
}

/** Always one line, even when empty: the full player sizes its cover by what is below, and must not jump. */
@Composable
private fun PlaybackNote(
    progress: PlaybackProgress,
    dragging: Boolean,
) {
    val left = progress.queueRemainingMs
    when {
        progress.failed || progress.buffering -> PlaybackStatus(progress)
        dragging || left <= 0 ->
            Text("", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium)
        else -> Text("${playbackTime(left)} left in queue", style = MaterialTheme.typography.labelMedium)
    }
}

// Each equal-height mark is a tick on the time scale.
@Composable
private fun SeekTicks(
    position: Float,
    enabled: Boolean,
) {
    val played = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val remaining = MaterialTheme.colorScheme.outlineVariant
    val reverse = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.fillMaxWidth().height(28.dp)) {
        val count = (size.width / 5.dp.toPx()).toInt().coerceAtLeast(1)
        for (tick in 0 until count) {
            val fraction = (tick + TICK_CENTER_OFFSET) / count
            val x = size.width * if (reverse) 1f - fraction else fraction
            drawLine(
                color = if (fraction <= position) played else remaining,
                start = Offset(x, 4.dp.toPx()),
                end = Offset(x, size.height - 4.dp.toPx()),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

private const val TICK_CENTER_OFFSET = 0.5f
