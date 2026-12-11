package com.ensignenterprises.audio.playback

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class PlaybackProgress(
    val mediaId: String?,
    val title: String?,
    val positionMs: Long,
    val durationMs: Long,
    val seekable: Boolean,
    val showPlay: Boolean,
    val failed: Boolean,
)

@Composable
internal fun rememberPlaybackProgress(player: Player): State<PlaybackProgress> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val progress = remember(player) { mutableStateOf(player.progress()) }
    LaunchedEffect(lifecycle, player) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                progress.value = player.progress()
                delay(PROGRESS_REFRESH_MS)
            }
        }
    }
    return progress
}

@OptIn(UnstableApi::class)
private fun Player.progress(): PlaybackProgress =
    PlaybackProgress(
        mediaId = currentMediaItem?.mediaId,
        title = mediaMetadata.title?.toString(),
        positionMs = currentPosition.coerceAtLeast(0),
        durationMs = duration.coerceAtLeast(0),
        seekable = isCurrentMediaItemSeekable,
        showPlay = Util.shouldShowPlayButton(this),
        failed = playerError != null,
    )

private const val PROGRESS_REFRESH_MS = 200L
