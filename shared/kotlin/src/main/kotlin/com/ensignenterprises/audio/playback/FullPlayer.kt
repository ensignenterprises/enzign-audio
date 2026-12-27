package com.ensignenterprises.audio.playback

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.playlists.AddPlayingButton
import com.ensignenterprises.audio.theme.SystemBarContrast
import kotlin.math.roundToInt

@Composable
@Suppress("LongParameterList")
internal fun FullPlayer(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    cues: List<PlaybackCue>,
    timer: SleepControl,
    api: ProgressApi? = null,
    library: LibraryApi? = null,
    onOpen: ((String, String) -> Unit)? = null,
    alternateQueue: QueueKind? = null,
    playlists: PlaylistsApi? = null,
    waves: SongWaves? = null,
    extras: @Composable () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val activeCue = cues.currentCueIndex(progress.itemIndex, progress.positionMs)
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    var driving by rememberSaveable { mutableStateOf(false) }
    val back = {
        when {
            queueOpen -> queueOpen = false
            driving -> driving = false
            else -> onDismiss()
        }
    }
    Dialog(
        onDismissRequest = back,
        properties = LocalPlayerDialog.current,
    ) {
        SystemBarContrast()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                PlayerHeader(progress, playlists, queueOpen, driving, back, onQueue = { queueOpen = true })
                when {
                    queueOpen -> PlayerQueue(player, progress, cues, activeCue)
                    driving -> DrivingPlayback(player, progress, cues, activeCue, alternateQueue, api)
                    else -> {
                        Row(Modifier.align(Alignment.CenterHorizontally)) {
                            TextButton(onClick = { driving = true }) { Text("Driving mode") }
                            alternateQueue?.let { ResumeQueueButton(player, it) }
                        }
                        if (api != null && progress.isBook) {
                            Box(Modifier.align(Alignment.CenterHorizontally)) {
                                BookmarkButton(api, player, progress, library)
                            }
                        }
                        ExpandedPlayback(player, progress, cues, activeCue, timer, onOpen, library, waves, extras)
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun PlayerHeader(
    progress: PlaybackProgress,
    playlists: PlaylistsApi?,
    queueOpen: Boolean,
    driving: Boolean,
    back: () -> Unit,
    onQueue: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = back) {
            val action =
                when {
                    queueOpen -> "Close queue"
                    driving -> "Exit driving mode"
                    else -> "Minimize player"
                }
            Icon(Icons.Filled.KeyboardArrowDown, action)
        }
        val queueTitle = if (progress.isBook) "Chapters" else "Queue"
        val title =
            when {
                queueOpen -> queueTitle
                driving -> "Driving mode"
                else -> ""
            }
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (queueOpen || driving) {
            Spacer(Modifier.width(48.dp))
        } else {
            val song = progress.item?.id
            if (playlists != null && song != null && !progress.isBook) AddPlayingButton(playlists, song)
            IconButton(onClick = onQueue) { Icon(Icons.AutoMirrored.Filled.List, queueTitle) }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun ExpandedPlayback(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    cues: List<PlaybackCue>,
    activeCue: Int,
    timer: SleepControl,
    onOpen: ((String, String) -> Unit)?,
    library: LibraryApi?,
    waves: SongWaves?,
    extras: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        CoverAboveControls(
            screen = maxHeight - 32.dp,
            aspect = if (progress.isBook) BOOK_COVER_ASPECT else 1f,
            modifier =
                Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            cover = { PlaybackCover(progress, Modifier, COVER_MAX_HEIGHT) },
        ) {
            PlaybackTitle(progress, cues.getOrNull(activeCue), onOpen)
            PlaybackSeekBar(player, progress, rememberSongWave(waves, library, progress))
            if (library != null && !progress.isBook) {
                progress.item?.artistId?.let { ArtistShuffle(library, player, it, progress.item?.id) }
            }
            PlaybackTransport(player, progress, cues, activeCue, timer)
            extras()
        }
    }
}

/** The cover takes the height the controls leave of [screen], so Play shows without scrolling. */
@Composable
private fun CoverAboveControls(
    screen: Dp,
    aspect: Float,
    modifier: Modifier,
    cover: @Composable () -> Unit,
    controls: @Composable ColumnScope.() -> Unit,
) {
    Layout(
        content = {
            Box(propagateMinConstraints = true) { cover() }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(PLAYER_GAP),
                content = controls,
            )
        },
        modifier = modifier,
    ) { (image, rest), constraints ->
        val below = rest.measure(constraints.copy(minHeight = 0))
        val gap = PLAYER_GAP.roundToPx()
        val left = screen.roundToPx() - below.height - gap
        val height = left.coerceIn(COVER_MIN_HEIGHT.roundToPx(), COVER_MAX_HEIGHT.roundToPx())
        val width = minOf((height * aspect).roundToInt(), constraints.maxWidth)
        val above = image.measure(Constraints.fixed(width, (width / aspect).roundToInt()))
        layout(constraints.maxWidth, above.height + gap + below.height) {
            above.place((constraints.maxWidth - above.width) / 2, 0)
            below.place((constraints.maxWidth - below.width) / 2, above.height + gap)
        }
    }
}

@Composable
internal fun PlaybackTitle(
    progress: PlaybackProgress,
    chapter: PlaybackCue?,
    onOpen: ((String, String) -> Unit)?,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val item = progress.item
        val book = item?.bookId
        val album = item?.albumId
        val artist = item?.artistId
        val title = if (book == null) progress.title else progress.coverTitle
        PlayerCredit(title, book?.let { "book/$it" }, onOpen, heading = true)
        progress.artist?.let {
            PlayerCredit(it, book?.let { id -> "author-for/$id" } ?: artist?.let { id -> "artist/$id" }, onOpen)
        }
        if (book == null) {
            item?.collection?.let {
                PlayerCredit(it, album?.let { id -> "album/$id" }, onOpen)
            }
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
private fun PlayerCredit(
    label: String,
    key: String?,
    open: ((String, String) -> Unit)?,
    heading: Boolean = false,
) {
    val linked = key != null && open != null
    val modifier =
        if (key != null && open != null) {
            Modifier.clickable(role = Role.Button) { open(key, label) }
        } else {
            Modifier
        }
    Text(
        label,
        modifier.padding(vertical = 4.dp),
        color = if (linked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        style = if (heading) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.bodyMedium,
        fontFamily = if (heading) FontFamily.Serif else null,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun PlaybackTransport(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    cues: List<PlaybackCue>,
    activeCue: Int,
    timer: SleepControl,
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
        SleepMenu(timer, true)
    } else {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RepeatButton(player, progress)
            IconToggleButton(
                checked = progress.shuffle,
                onCheckedChange = { player.setShuffle(it) },
                enabled = progress.commands.contains(PlaybackCommand.SHUFFLE),
                colors =
                    IconButtonDefaults.iconToggleButtonColors(
                        checkedContentColor = MaterialTheme.colorScheme.primary,
                    ),
            ) {
                Icon(ShuffleIcon, "Shuffle")
            }
            SleepMenu(timer, false)
        }
    }
}

private val PLAYER_GAP = 14.dp
private val COVER_MIN_HEIGHT = 140.dp
private val COVER_MAX_HEIGHT = 420.dp
private const val BOOK_COVER_ASPECT = 0.7f
