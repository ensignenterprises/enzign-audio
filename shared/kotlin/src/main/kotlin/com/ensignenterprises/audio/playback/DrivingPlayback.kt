package com.ensignenterprises.audio.playback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.ProgressApi

@Composable
@Suppress("LongParameterList")
internal fun DrivingPlayback(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    cues: List<PlaybackCue>,
    activeCue: Int,
    alternate: QueueKind?,
    api: ProgressApi?,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PlaybackTitle(progress, cues.getOrNull(activeCue), onOpen = null)
        if (progress.queueRemainingMs > 0) {
            Text(
                "${playbackTime(progress.queueRemainingMs)} left in queue",
                style = MaterialTheme.typography.titleLarge,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlaybackSkipButton(player, progress, cues.getOrNull(activeCue - 1), false, Modifier.size(72.dp))
            PlayPauseButton(player, progress, prominent = true)
            PlaybackSkipButton(player, progress, cues.getOrNull(activeCue + 1), true, Modifier.size(72.dp))
        }
        val book = progress.item?.bookId
        if (book != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                PlaybackJumpButton(player, progress, false, Modifier.heightIn(min = 64.dp))
                PlaybackJumpButton(player, progress, true, Modifier.heightIn(min = 64.dp))
            }
            if (api != null) QuickBookmarkButton(api, player, book)
        }
        alternate?.let { ResumeQueueButton(player, it) }
        PlaybackStatus(progress)
    }
}
