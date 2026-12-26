package com.ensignenterprises.audio.applemusic

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The songs of one playlist or album, read with [page] from Apple's path to it, or the first
 * page for null. They show once all are there, so that a tap can queue every song that follows.
 */
internal class AppleMusicSongs(
    private val page: suspend (next: String?) -> AppleMusicLoad,
) {
    var songs by mutableStateOf<List<AppleMusicItem>?>(null)
        private set
    var artists by mutableStateOf(emptyList<AppleMusicArtist>())
        private set
    var problem by mutableStateOf<AppleMusicLoadProblem?>(null)
        private set

    suspend fun load() {
        problem = null
        val found = mutableListOf<AppleMusicItem>()
        var next: String? = null
        do {
            when (val loaded = page(next)) {
                is AppleMusicLoad.Loaded -> {
                    found += loaded.items
                    next = loaded.next
                }
                is AppleMusicLoad.Failed -> {
                    problem = loaded.problem
                    return
                }
            }
        } while (next != null)
        artists = found.map { it.subtitle }.appleMusicArtists()
        songs = found
    }
}

/** What the songs page asks its player for. */
internal class AppleMusicSongsActions(
    /** Null until it can play. */
    val playAll: (() -> Unit)?,
    /** Plays the song at a place in a list, then the ones after it. */
    val play: (List<AppleMusicItem>, Int) -> Unit,
    val close: () -> Unit,
    val shuffle: (() -> Unit)? = null,
)

internal fun AppleMusicItem.matches(term: String) =
    listOf(title, subtitle, album).any { it.contains(term, ignoreCase = true) }

/** The first song MusicKit can play, or the first one, whose tap then says why it can't. */
internal fun List<AppleMusicItem>.firstPlayable() = indexOfFirst { it.catalogId != null }.coerceAtLeast(0)
