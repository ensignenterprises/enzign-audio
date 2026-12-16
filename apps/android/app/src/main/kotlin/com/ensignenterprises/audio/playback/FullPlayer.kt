package com.ensignenterprises.audio.playback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.Player
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.theme.SystemBarContrast

@Composable
internal fun FullPlayer(
    player: Player,
    progress: PlaybackProgress,
    cues: List<PlaybackCue>,
    api: ProgressApi? = null,
    onDismiss: () -> Unit,
) {
    val activeCue = cues.currentCueIndex(progress.itemIndex, progress.positionMs)
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    val back = { if (queueOpen) queueOpen = false else onDismiss() }
    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        SystemBarContrast()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                PlayerHeader(progress, queueOpen, back, onQueue = { queueOpen = true })
                if (api != null && progress.isBook) BookmarkButton(api, player, progress)
                if (queueOpen) {
                    PlayerQueue(player, progress, cues, activeCue)
                } else {
                    ExpandedPlayback(player, progress, cues, activeCue)
                }
            }
        }
    }
}

@Composable
private fun PlayerHeader(
    progress: PlaybackProgress,
    queueOpen: Boolean,
    back: () -> Unit,
    onQueue: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = back) {
            Icon(Icons.Filled.KeyboardArrowDown, if (queueOpen) "Close queue" else "Minimize player")
        }
        val queueTitle = if (progress.isBook) "Chapters" else "Queue"
        val title = if (queueOpen) queueTitle else progress.coverTitle.takeUnless { progress.isBook }.orEmpty()
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (queueOpen) {
            Spacer(Modifier.width(48.dp))
        } else {
            IconButton(onClick = onQueue) { Icon(Icons.AutoMirrored.Filled.List, queueTitle) }
        }
    }
}

@Composable
private fun ExpandedPlayback(
    player: Player,
    progress: PlaybackProgress,
    cues: List<PlaybackCue>,
    activeCue: Int,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val coverHeight = (maxHeight * COVER_HEIGHT_FRACTION).coerceIn(140.dp, 420.dp)
        val aspect = if (progress.isBook) BOOK_COVER_ASPECT else 1f
        val coverWidth = minOf(coverHeight * aspect, (maxWidth - 48.dp).coerceAtLeast(1.dp))
        Column(
            modifier =
                Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PlaybackCover(progress, Modifier.width(coverWidth).height(coverWidth / aspect))
            PlaybackTitle(progress, cues.getOrNull(activeCue))
            PlaybackSeekBar(player, progress)
            PlaybackTransport(player, progress, cues, activeCue)
            if (progress.failed) PlaybackError()
        }
    }
}

@Composable
private fun PlaybackTitle(
    progress: PlaybackProgress,
    chapter: PlaybackCue?,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            if (progress.isBook) progress.coverTitle else progress.title,
            style = MaterialTheme.typography.headlineMedium,
            fontFamily = FontFamily.Serif,
            textAlign = TextAlign.Center,
        )
        val artist = progress.artist
        if (artist != null) {
            Text(
                artist,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (progress.isBook && chapter != null && chapter.title != progress.coverTitle) {
            Text(
                chapter.title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PlaybackTransport(
    player: Player,
    progress: PlaybackProgress,
    cues: List<PlaybackCue>,
    activeCue: Int,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlaybackSkipButton(player, progress, cues.getOrNull(activeCue - 1), forward = false)
        PlayPauseButton(player, progress, prominent = true)
        PlaybackSkipButton(player, progress, cues.getOrNull(activeCue + 1), forward = true)
    }
    if (progress.isBook) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlaybackJumpButton(player, progress, forward = false)
            PlaybackSpeedMenu(player, progress)
            PlaybackJumpButton(player, progress, forward = true)
        }
        SleepMenu(true)
    } else {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RepeatButton(player, progress)
            IconToggleButton(
                checked = progress.shuffle,
                onCheckedChange = { player.shuffleModeEnabled = it },
                enabled = progress.commands.contains(Player.COMMAND_SET_SHUFFLE_MODE),
                colors =
                    IconButtonDefaults.iconToggleButtonColors(
                        checkedContentColor = MaterialTheme.colorScheme.primary,
                    ),
            ) {
                Icon(ShuffleIcon, "Shuffle")
            }
            SleepMenu(false)
        }
    }
}

private const val COVER_HEIGHT_FRACTION = 0.52f
private const val BOOK_COVER_ASPECT = 0.7f
