package com.ensignenterprises.audio.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

internal enum class Destination(
    val label: String,
) {
    HOME("Library"),
    ALBUMS("Albums"),
    STORIES("Stories"),
    SONGS("Songs"),
    MORE("More"),
    RECENT("Recents"),
    SEARCH("Search"),
    ARTISTS("Artists"),
    TRACKS("Tracks and folders"),
    STORY_FOLDERS("Story folders"),
    FAVORITES("Favorites"),
    UPLOADS("Upload audio"),
    FOLDERS("Library folders"),
    PLAYLISTS("Playlists"),
    READER("Reader"),
    SPOTIFY("Spotify"),
    APPLE_MUSIC("Apple Music"),
    LICENSES("Open-source licenses"),
    DOWNLOADS("Downloads"),
    UPDATES("Updates"),
}

/** On the device there is nowhere to upload to; files are added to the app. */
internal fun Destination.label(onDevice: Boolean): String {
    val adding = onDevice && this == Destination.UPLOADS
    return if (adding) LibraryText.ADD_MUSIC else label
}

private val morePages =
    setOf(
        Destination.ARTISTS,
        Destination.TRACKS,
        Destination.STORY_FOLDERS,
        Destination.FAVORITES,
        Destination.FOLDERS,
        Destination.UPLOADS,
        Destination.PLAYLISTS,
        Destination.SPOTIFY,
        Destination.APPLE_MUSIC,
        Destination.LICENSES,
        Destination.DOWNLOADS,
        Destination.UPDATES,
    )

internal class LibraryNavigation(
    current: MutableState<Destination>,
    last: MutableState<List<Destination>>,
    search: MutableState<String>,
    selection: MutableState<String?>,
    heading: MutableState<String>,
    history: MutableState<List<String>>,
) {
    var page by current
    private var previous by last
    var query by search
    var selected by selection
    var title by heading
    private var details by history
    val showBack get() = selected != null || page > Destination.MORE

    fun navigate(next: Destination) {
        if (page != next) {
            previous =
                when (next) {
                    Destination.SEARCH, Destination.READER -> previous + page
                    Destination.RECENT -> listOf(page)
                    else -> emptyList()
                }
        }
        selected = null
        details = emptyList()
        page = next
    }

    /** Opens a shelf's page. A song has none, so its album opens. */
    fun open(entry: ShelfEntry) {
        val shown = if (entry.song) entry.album ?: return else entry
        open(shown.key, shown.title)
    }

    fun open(
        key: String,
        label: String,
    ) {
        val current = selected
        if (current == key) return
        if (current != null) details = details + listOf(current, title)
        selected = key
        title = label
    }

    /** Shows another page in place of one that is gone, if that is still open. */
    fun replace(
        gone: String,
        entry: ShelfEntry,
    ) {
        if (selected != gone) return
        selected = entry.key
        title = entry.title
    }

    fun back() {
        when {
            selected != null -> {
                selected = details.getOrNull(details.size - 2)
                title = details.lastOrNull().orEmpty()
                details = details.dropLast(2)
            }
            page == Destination.STORY_FOLDERS -> page = Destination.STORIES
            previous.isNotEmpty() -> {
                page = previous.last()
                previous = previous.dropLast(1)
            }
            page in morePages -> page = Destination.MORE
            else -> page = Destination.HOME
        }
    }

    fun search(value: String = "") {
        query = value
        navigate(Destination.SEARCH)
    }
}

@Composable
internal fun rememberNavigation() =
    LibraryNavigation(
        rememberSaveable { mutableStateOf(Destination.HOME) },
        rememberSaveable { mutableStateOf(emptyList<Destination>()) },
        rememberSaveable { mutableStateOf("") },
        rememberSaveable { mutableStateOf<String?>(null) },
        rememberSaveable { mutableStateOf("") },
        rememberSaveable { mutableStateOf(emptyList()) },
    )
