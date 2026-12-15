package com.ensignenterprises.audio.spotify

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One Spotify shelf as the screen shows it: what's loaded so far, and whether more can be. */
internal class SpotifyShelfState(
    private val shelf: SpotifyShelf,
    private val library: SpotifyLibrary,
) {
    var items by mutableStateOf<List<SpotifyItem>>(emptyList())
        private set
    var problem by mutableStateOf<SpotifyLoadProblem?>(null)
        private set
    var loading by mutableStateOf(false)
        private set

    // State too: an empty shelf changes only this when its one page arrives.
    var nextOffset by mutableStateOf<Int?>(0)
        private set

    val hasMore get() = nextOffset != null
    val finishedEmpty get() = nextOffset == null && items.isEmpty()

    /** Loads the next page. A failed page can be tried again by calling this again. */
    suspend fun loadMore() {
        val offset = nextOffset ?: return
        if (loading) return
        loading = true
        problem = null
        try {
            when (val page = library.load(shelf, offset)) {
                is SpotifyLoad.Loaded -> {
                    items = (items + page.items).distinctBy { it.uri }
                    nextOffset = page.nextOffset
                }
                is SpotifyLoad.Failed -> problem = page.problem
            }
        } finally {
            loading = false
        }
    }
}
