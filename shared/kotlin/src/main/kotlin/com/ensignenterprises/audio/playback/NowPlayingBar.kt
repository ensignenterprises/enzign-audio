package com.ensignenterprises.audio.playback

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.library.Cover
import com.ensignenterprises.audio.library.LibraryMoves
import com.ensignenterprises.audio.library.LibraryText
import com.ensignenterprises.audio.platform.LocalPreferences
import kotlinx.coroutines.flow.map

@Composable
@Suppress("LongParameterList")
internal fun NowPlayingBar(
    player: PlaybackEngine,
    connection: DeviceConnection,
    timer: SleepControl,
    cleanup: VoiceCleanup?,
    moves: LibraryMoves?,
    open: (String, String) -> Unit,
) {
    val progress by player.progress.collectAsState()
    var expanded by rememberSaveable(player) { mutableStateOf(false) }
    val preferencesFor = LocalPreferences.current
    val preferences =
        remember(preferencesFor, connection) {
            preferencesFor(playbackPreferencesKey(connection.libraryKey))
        }
    val queues =
        remember(preferences) {
            preferences.changes.map { QueueKind.entries.filter(preferences::hasLocalQueue) }
        }
    val available by queues.collectAsState(emptyList())
    val kind = progress.item?.queueKind
    if (kind == null) {
        Row { available.forEach { ResumeQueueButton(player, it) } }
        return
    }

    val cues =
        remember(progress.timeline, progress.isBook, progress.shuffle) {
            progress.timeline.playbackCues(progress.isBook, progress.shuffle)
        }
    val activeCue = cues.currentCueIndex(progress.itemIndex, progress.positionMs)
    MiniPlayer(player, progress, cues.getOrNull(activeCue + 1), cleanup?.preparing != null) { expanded = true }

    // The library inside this app has nothing to measure songs with.
    val waves = remember(connection) { if (connection.onDevice) null else SongWaves() }
    if (expanded) {
        FullPlayer(
            player,
            progress,
            cues,
            timer,
            connection.progress,
            connection.library,
            onOpen = { key, label ->
                expanded = false
                open(key, label)
            },
            alternateQueue = kind.other.takeIf { it in available },
            playlists = connection.playlists,
            waves = waves,
            extras = {
                if (progress.isBook) {
                    cleanup?.let { VoiceCleanupControl(it, preferences, progress) }
                } else {
                    moves?.let { MoveToStories(it, connection, player, progress) }
                }
            },
            onDismiss = { expanded = false },
        )
    }
}

@Composable
private fun MiniPlayer(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    nextCue: PlaybackCue?,
    cleaning: Boolean,
    onOpen: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClickLabel = "Open player", onClick = onOpen)
                        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlaybackCover(progress, Modifier.size(44.dp), 44.dp)
                Column(Modifier.weight(1f)) {
                    Text(
                        if (progress.isBook) progress.coverTitle else progress.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Serif,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val artist = progress.artist
                    if (artist != null) {
                        Text(
                            artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                PlayPauseButton(player, progress)
                PlaybackSkipButton(player, progress, nextCue, forward = true)
            }
            PlaybackStatus(progress, Modifier.padding(start = 12.dp, bottom = 8.dp))
            if (cleaning) {
                Text(
                    CLEANING_UP,
                    Modifier.padding(start = 12.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            MiniProgress(progress)
        }
    }
}

@Composable
private fun MiniProgress(progress: PlaybackProgress) {
    val active = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outlineVariant
    val fraction = progress.fraction
    val semantics = if (progress.durationMs > 0) Modifier.progressSemantics(fraction) else Modifier
    Canvas(semantics.fillMaxWidth().height(2.dp)) {
        drawRect(track)
        drawRect(active, size = Size(size.width * fraction, size.height))
    }
}

@Composable
internal fun PlaybackStatus(
    progress: PlaybackProgress,
    modifier: Modifier = Modifier,
) {
    when {
        progress.failed ->
            Text(
                LibraryText.PLAYBACK_FAILED,
                modifier,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        progress.buffering -> Text("Buffering…", modifier, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun PlaybackCover(
    progress: PlaybackProgress,
    modifier: Modifier,
    edge: Dp,
) {
    Cover(progress.coverTitle, modifier, book = progress.isBook, itemKey = progress.artworkKey, edge = edge)
}

@Composable
internal fun ResumeQueueButton(
    player: PlaybackEngine,
    kind: QueueKind,
) {
    TextButton(onClick = { player.switchQueue(kind) }) {
        Text(if (kind == QueueKind.MUSIC) "Resume music" else "Resume stories")
    }
}
