package com.ensignenterprises.audio.playback

import android.text.format.DateUtils
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.concurrent.TimeUnit.MILLISECONDS

@Suppress("LongParameterList")
internal data class PlaybackProgress(
    val item: MediaItem?,
    val itemIndex: Int,
    val timeline: Timeline,
    val positionMs: Long,
    val durationMs: Long,
    val seekable: Boolean,
    val showPlay: Boolean,
    val failed: Boolean,
    val commands: Player.Commands,
    val shuffle: Boolean,
    val repeat: Int,
    val speed: Float,
) {
    val isBook: Boolean
        get() = item?.mediaMetadata?.mediaType == MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER

    val artworkKey: String?
        get() =
            item?.let { media ->
                val extras = media.mediaMetadata.extras
                artworkKey(media.mediaId, extras?.getString(ALBUM_ID), extras?.getString(BOOK_ID))
            }

    val coverTitle: String
        get() = item?.mediaMetadata?.albumTitle?.toString() ?: title

    val title: String
        get() =
            item
                ?.mediaMetadata
                ?.title
                ?.toString()
                .orEmpty()

    val artist: String?
        get() =
            item
                ?.mediaMetadata
                ?.artist
                ?.toString()
                ?.takeIf { it.isNotBlank() }

    val canSeek: Boolean
        get() = seekable && commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)

    val fraction: Float
        get() = if (durationMs > 0) positionMs.coerceAtMost(durationMs).toFloat() / durationMs else 0f
}

@Composable
internal fun rememberPlaybackProgress(player: Player): State<PlaybackProgress> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val progress = remember(player) { mutableStateOf(player.progress()) }
    DisposableEffect(player) {
        val listener =
            object : Player.Listener {
                override fun onEvents(
                    player: Player,
                    events: Player.Events,
                ) {
                    progress.value = player.progress()
                }
            }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(lifecycle, player) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            progress.value = player.progress()
            while (isActive) {
                delay(PROGRESS_REFRESH_MS)
                if (player.isPlaying) {
                    progress.value = progress.value.copy(positionMs = player.currentPosition.coerceAtLeast(0))
                }
            }
        }
    }
    return progress
}

@OptIn(UnstableApi::class)
private fun Player.progress(): PlaybackProgress =
    PlaybackProgress(
        item = currentMediaItem,
        itemIndex = currentMediaItemIndex,
        timeline = currentTimeline,
        positionMs = currentPosition.coerceAtLeast(0),
        durationMs = duration.coerceAtLeast(0),
        seekable = isCurrentMediaItemSeekable,
        showPlay = Util.shouldShowPlayButton(this),
        failed = playerError != null,
        commands = availableCommands,
        shuffle = shuffleModeEnabled,
        repeat = repeatMode,
        speed = playbackParameters.speed,
    )

internal fun playbackTime(positionMs: Long): String = DateUtils.formatElapsedTime(MILLISECONDS.toSeconds(positionMs))

private const val PROGRESS_REFRESH_MS = 200L

internal fun artworkKey(
    track: String,
    album: String?,
    book: String?,
): String =
    when {
        book != null -> "book/$book"
        album != null -> "album/$album"
        else -> "track/$track"
    }
