package com.ensignenterprises.audio.playback

import android.text.format.DateUtils
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.ensignenterprises.audio.R
import java.util.concurrent.TimeUnit.MILLISECONDS

@Composable
internal fun NowPlayingBar(player: Player) {
    val progress by rememberPlaybackProgress(player)
    val title = progress.title ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                PlayPauseButton(player, progress)
            }
            if (progress.failed) Text(stringResource(R.string.playback_failed), color = MaterialTheme.colorScheme.error)
            SeekBar(player, progress)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayPauseButton(
    player: Player,
    progress: PlaybackProgress,
) {
    FilledIconButton(onClick = { Util.handlePlayPauseButtonAction(player) }) {
        if (progress.showPlay) {
            Icon(Icons.Filled.PlayArrow, stringResource(R.string.play))
        } else {
            Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause))
        }
    }
}

@Composable
private fun SeekBar(
    player: Player,
    progress: PlaybackProgress,
) {
    var dragPosition by remember(player, progress.mediaId) { mutableStateOf<Float?>(null) }
    val end = progress.durationMs.coerceAtLeast(1).toFloat()
    val position = (dragPosition ?: progress.positionMs.toFloat()).coerceIn(0f, end)
    val slider = remember(end) { SliderState(position, trackRange = 0f..end) }
    SideEffect { slider.value = position }
    val seek = stringResource(R.string.seek)
    Slider(
        state = slider,
        onValueChange = { dragPosition = it },
        onValueChangeFinished = {
            dragPosition?.let { player.seekTo(it.toLong()) }
            dragPosition = null
        },
        enabled = progress.seekable && progress.durationMs > 0,
        modifier = Modifier.semantics { contentDescription = seek },
        colors =
            SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.onSurface,
                activeTrackColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            DateUtils.formatElapsedTime(MILLISECONDS.toSeconds(position.toLong())),
            style = MaterialTheme.typography.labelMedium,
        )
        Text(
            DateUtils.formatElapsedTime(MILLISECONDS.toSeconds(progress.durationMs)),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}
