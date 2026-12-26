package com.ensignenterprises.audio.applemusic

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.library.DetailSearch
import com.ensignenterprises.audio.library.LibraryText
import kotlinx.coroutines.launch

/** A playlist or album: play all of it, or find a song or an artist in it. */
@Composable
internal fun AppleMusicSongsView(
    title: String,
    state: AppleMusicSongs,
    artworkLoader: ImageLoader,
    actions: AppleMusicSongsActions,
    modifier: Modifier = Modifier,
) {
    var byArtist by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    // Kept here, so that coming back from an artist finds the list where it was.
    val place = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(state) { if (state.songs == null) state.load() }
    val songs = state.songs
    val artist = state.artists.firstOrNull { it.name == opened }
    val back = { if (artist == null) actions.close() else opened = null }
    BackHandler(onBack = back)
    Column(modifier) {
        SongsHeader(artist?.name ?: title, back)
        if (artist != null && songs != null) {
            ArtistSongs(artist.positions.map(songs::get), artworkLoader, actions.play)
            return@Column
        }
        DetailSearch(query, { query = it }, stringResource(R.string.apple_music_search))
        if (state.artists.size > 1) SongsTabs(byArtist) { byArtist = it }
        val term = query.trim()
        LazyColumn(state = place) {
            val playAll = actions.playAll.takeIf { term.isEmpty() && songs?.isEmpty() != true }
            if (playAll != null) item { PlayButtons(playAll, actions.shuffle) }
            when {
                songs == null -> item { SongsLoading(state.problem) { scope.launch { state.load() } } }
                songs.isEmpty() -> item { NothingHere(R.string.apple_music_no_songs) }
                byArtist && state.artists.size > 1 -> foundArtists(state.artists, term) { opened = it }
                else -> foundSongs(songs, term, artworkLoader) { actions.play(songs, it) }
            }
        }
    }
}

private fun LazyListScope.foundArtists(
    artists: List<AppleMusicArtist>,
    term: String,
    open: (String) -> Unit,
) {
    val shown = artists.filter { it.name.contains(term, ignoreCase = true) }
    items(shown, key = { it.name }) { ArtistRow(it) { open(it.name) } }
    if (shown.isEmpty()) item { NothingHere(R.string.apple_music_no_matches) }
}

private fun LazyListScope.foundSongs(
    songs: List<AppleMusicItem>,
    term: String,
    artworkLoader: ImageLoader,
    play: (Int) -> Unit,
) {
    val shown = songs.withIndex().filter { it.value.matches(term) }
    songRows(shown, artworkLoader, play)
    if (shown.isEmpty()) item { NothingHere(R.string.apple_music_no_matches) }
}

/** One artist's songs in a playlist or album, played without the others. */
@Composable
private fun ArtistSongs(
    songs: List<AppleMusicItem>,
    artworkLoader: ImageLoader,
    play: (List<AppleMusicItem>, Int) -> Unit,
) {
    LazyColumn {
        item { PlayButtons(play = { play(songs, songs.firstPlayable()) }) }
        songRows(songs.withIndex().toList(), artworkLoader) { play(songs, it) }
    }
}

/** Rows by their place in the playlist, which can hold the same song twice. */
private fun LazyListScope.songRows(
    songs: List<IndexedValue<AppleMusicItem>>,
    artworkLoader: ImageLoader,
    play: (Int) -> Unit,
) = items(songs, key = { it.index }) { (index, song) ->
    val credits = listOf(song.subtitle, song.album).filter { it.isNotEmpty() }.joinToString(" · ")
    AppleMusicRow(song.copy(subtitle = credits), artworkLoader) { play(index) }
}

@Composable
private fun SongsHeader(
    title: String,
    back: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, LibraryText.BACK) }
        Text(
            title,
            Modifier.weight(1f).padding(6.dp),
            fontFamily = FontFamily.Serif,
            fontSize = 26.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SongsTabs(
    byArtist: Boolean,
    select: (Boolean) -> Unit,
) {
    PrimaryTabRow(selectedTabIndex = if (byArtist) 1 else 0) {
        Tab(!byArtist, onClick = { select(false) }, text = { Text(stringResource(R.string.apple_music_songs)) })
        Tab(byArtist, onClick = { select(true) }, text = { Text(stringResource(R.string.apple_music_artists)) })
    }
}
