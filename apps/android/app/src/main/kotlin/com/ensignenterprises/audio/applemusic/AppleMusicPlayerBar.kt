package com.ensignenterprises.audio.applemusic

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import com.ensignenterprises.audio.R

private const val BAR_ARTWORK = 44

/** Under the list, always in view: the tapped item starting, playing, or why it didn't. */
@Composable
internal fun AppleMusicPlayerBar(
    playing: AppleMusicNowPlaying,
    artworkLoader: ImageLoader,
    toggle: () -> Unit,
) {
    val failed = playing.phase as? AppleMusicPhase.Failed
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppleMusicArtwork(playing.item.artwork, artworkLoader, BAR_ARTWORK)
            Column(Modifier.weight(1f)) {
                Text(playing.item.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    failed?.let { failureText(it) } ?: status(playing),
                    color =
                        if (failed == null) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (failed == null) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (playing.phase == AppleMusicPhase.Starting) CircularProgressIndicator(Modifier.size(24.dp))
            if (failed == null) {
                PauseButton(playing.phase == AppleMusicPhase.Paused, toggle)
            } else {
                TextButton(onClick = toggle) { Text(stringResource(R.string.retry)) }
            }
        }
    }
}

@Composable
private fun PauseButton(
    paused: Boolean,
    toggle: () -> Unit,
) {
    IconButton(onClick = toggle) {
        if (paused) {
            Icon(Icons.Default.PlayArrow, stringResource(R.string.play))
        } else {
            Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause))
        }
    }
}

@Composable
private fun status(playing: AppleMusicNowPlaying): String {
    if (playing.phase == AppleMusicPhase.Starting) return stringResource(R.string.apple_music_starting)
    return listOf(stringResource(R.string.apple_music), playing.item.subtitle)
        .filter { it.isNotEmpty() }
        .joinToString(" · ")
}

@Composable
private fun failureText(failed: AppleMusicPhase.Failed): String {
    val message = stringResource(failed.problem.message)
    return if (failed.code == null) message else stringResource(R.string.apple_music_error_code, message, failed.code)
}

@get:StringRes
private val AppleMusicPlayProblem.message: Int
    get() =
        when (this) {
            AppleMusicPlayProblem.NETWORK -> R.string.apple_music_network
            AppleMusicPlayProblem.SUBSCRIPTION -> R.string.apple_music_no_subscription
            AppleMusicPlayProblem.SIGN_IN -> R.string.apple_music_play_sign_in
            AppleMusicPlayProblem.OTHER_DEVICE -> R.string.apple_music_other_device
            AppleMusicPlayProblem.AGE -> R.string.apple_music_age
            AppleMusicPlayProblem.UNSUPPORTED -> R.string.apple_music_unsupported
            AppleMusicPlayProblem.UNKNOWN -> R.string.apple_music_did_not_start
        }
