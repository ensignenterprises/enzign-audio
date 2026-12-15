package com.ensignenterprises.audio.playback

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.media3.common.Player

@Composable
internal fun PlayerQueue(
    player: Player,
    progress: PlaybackProgress,
    cues: List<PlaybackCue>,
    activeCue: Int,
) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = activeCue.coerceAtLeast(0))
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        itemsIndexed(cues, key = { _, cue -> "${cue.mediaItemIndex}:${cue.positionMs}" }) { index, cue ->
            val selected = index == activeCue
            val colors = MaterialTheme.colorScheme
            ListItem(
                content = { Text(cue.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                trailingContent = { QueueActions(player, progress, cue) },
                leadingContent = {
                    if (selected) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = colors.primary)
                    } else {
                        Text("${index + 1}", style = MaterialTheme.typography.labelMedium)
                    }
                },
                colors =
                    ListItemDefaults.colors(
                        containerColor = if (selected) colors.surfaceVariant else colors.background,
                    ),
                modifier =
                    Modifier
                        .clickable(enabled = cue.canSeek(progress), role = Role.Button) {
                            player.seekToCue(cue, progress.itemIndex)
                        }.semantics { this.selected = selected },
            )
        }
    }
}
