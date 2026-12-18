package com.ensignenterprises.audio.playback

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.library.ArchiveIcons
import com.ensignenterprises.audio.library.LibraryText
import java.text.NumberFormat

@Composable
internal fun PlayPauseButton(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    prominent: Boolean = false,
) {
    val enabled = progress.commands.contains(PlaybackCommand.PLAY_PAUSE)
    val action: () -> Unit = { player.togglePlayback() }
    if (prominent) {
        FilledIconButton(onClick = action, enabled = enabled, modifier = Modifier.size(72.dp)) {
            PlayPauseIcon(progress.showPlay, Modifier.size(36.dp))
        }
    } else {
        IconButton(onClick = action, enabled = enabled) {
            PlayPauseIcon(progress.showPlay)
        }
    }
}

@Composable
private fun PlayPauseIcon(
    showPlay: Boolean,
    modifier: Modifier = Modifier,
) {
    if (showPlay) {
        Icon(Icons.Filled.PlayArrow, LibraryText.PLAY, modifier)
    } else {
        Icon(ArchiveIcons.pause, LibraryText.PAUSE, modifier)
    }
}

@Composable
internal fun PlaybackSkipButton(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    cue: PlaybackCue?,
    forward: Boolean,
    modifier: Modifier = Modifier,
) {
    val enabled =
        when {
            progress.isBook -> cue?.canSeek(progress) == true
            forward ->
                progress.commands.contains(PlaybackCommand.NEXT) && progress.hasNext
            else ->
                progress.commands.contains(PlaybackCommand.PREVIOUS) && progress.hasPrevious
        }
    IconButton(
        enabled = enabled,
        modifier = modifier,
        onClick = {
            when {
                progress.isBook -> cue?.let { player.seekToCue(it, progress.itemIndex) }
                forward -> player.seekToNextMediaItem()
                else -> player.seekToPreviousMediaItem()
            }
        },
    ) {
        val direction = if (forward) "Next" else "Previous"
        val item = if (progress.isBook) "chapter" else "track"
        Icon(if (forward) SkipNextIcon else SkipPreviousIcon, "$direction $item")
    }
}

@Composable
internal fun PlaybackJumpButton(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    forward: Boolean,
    modifier: Modifier = Modifier,
) {
    val description = if (forward) "Forward 30 seconds" else "Back 15 seconds"
    val offset = if (forward) FORWARD_MS else -REWIND_MS
    TextButton(
        onClick = { player.seekTo((player.currentProgress().positionMs + offset).coerceIn(0L, progress.durationMs)) },
        enabled = progress.canSeek && progress.durationMs > 0,
        modifier = modifier.semantics { contentDescription = description },
    ) {
        Text(if (forward) "+30s" else "−15s")
    }
}

@Composable
internal fun PlaybackSpeedMenu(
    player: PlaybackEngine,
    progress: PlaybackProgress,
) {
    var expanded by remember { mutableStateOf(false) }
    val formatter = remember { NumberFormat.getNumberInstance() }
    val currentSpeed = "${formatter.format(progress.speed)}×"
    Box {
        TextButton(
            onClick = { expanded = true },
            enabled = progress.commands.contains(PlaybackCommand.SPEED),
            modifier = Modifier.semantics { contentDescription = "Playback speed, $currentSpeed" },
        ) {
            Text(currentSpeed)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            playbackSpeeds.forEach { speed ->
                DropdownMenuItem(
                    text = { Text("${formatter.format(speed)}×") },
                    onClick = {
                        player.setPlaybackSpeed(speed)
                        expanded = false
                    },
                    trailingIcon = {
                        if (speed == progress.speed) Icon(Icons.Filled.Check, "Selected")
                    },
                )
            }
        }
    }
}

internal fun PlaybackCue.canSeek(progress: PlaybackProgress): Boolean =
    if (mediaItemIndex == progress.itemIndex) {
        progress.canSeek
    } else {
        progress.commands.contains(PlaybackCommand.SEEK_ITEM)
    }

internal fun PlaybackEngine.seekToCue(
    cue: PlaybackCue,
    itemIndex: Int,
) {
    if (cue.mediaItemIndex == itemIndex) {
        seekTo(cue.positionMs)
    } else {
        seekTo(cue.mediaItemIndex, cue.positionMs)
    }
}

@Suppress("MagicNumber")
private val playbackSpeeds = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private const val REWIND_MS = 15_000L
private const val FORWARD_MS = 30_000L
