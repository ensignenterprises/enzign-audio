package com.ensignenterprises.audio.reader

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.ensignenterprises.audio.library.ArchiveIcons
import com.ensignenterprises.audio.playback.PlaybackEngine

@Composable
internal fun ReadingMiniPlayer(narration: ReaderNarration) {
    val book = narration.document ?: return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = narration::requestBook, modifier = Modifier.weight(1f)) {
            Text(book.book.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = narration::toggle) {
            val playing = narration.playing
            Icon(
                if (playing) ArchiveIcons.pause else Icons.Default.PlayArrow,
                if (playing) "Pause reading" else "Resume reading",
            )
        }
    }
}

@Composable
internal fun ReaderNavigation(
    narration: ReaderNarration,
    player: PlaybackEngine?,
    open: () -> Unit,
) {
    LaunchedEffect(narration.openRequest) {
        if (narration.openRequest) open()
    }
    LaunchedEffect(player) {
        player?.progress?.collect {
            if (!it.showPlay && !narration.playing && narration.controlsDocument != null) {
                narration.yieldControls()
            }
        }
    }
}
