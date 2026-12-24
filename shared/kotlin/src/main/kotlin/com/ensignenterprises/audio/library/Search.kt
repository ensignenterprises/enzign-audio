package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryArtist
import com.ensignenterprises.audio.api.models.LibrarySearchHit
import com.ensignenterprises.audio.connection.DeviceConnection
import kotlinx.coroutines.delay

@Composable
internal fun Artists(
    connection: DeviceConnection,
    open: (LibraryArtist) -> Unit,
) {
    PagedResults<LibraryArtist>(connection, fetch = { library, offset ->
        library.listLibraryArtists(offset = offset).let { it.items to it.nextOffset }
    }) { artist ->
        LibraryRow(artist.name, null, "›", { open(artist) })
    }
}

@Composable
internal fun Search(
    connection: DeviceConnection,
    query: String,
    change: (String) -> Unit,
    open: (ShelfEntry) -> Unit,
) {
    Column {
        OutlinedTextField(value = query, onValueChange = {
            change(it.take(MAX_QUERY))
        }, label = {
            Text(
                "Track, artist or collection",
            )
        }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
        val term = query.trim()
        if (term.isNotEmpty()) {
            key(term) {
                PagedResults<LibrarySearchHit>(connection, kept = false, fetch = { library, offset ->
                    if (offset == 0) delay(SEARCH_DELAY)
                    library.searchLibrary(term, offset = offset).let { it.items to it.nextOffset }
                }) { hit ->
                    val id = hit.albumId ?: hit.bookId
                    LibraryRow(hit.title, hit.collection, "›", {
                        if (id != null) open(ShelfEntry(id, hit.collection, hit.artist, hit.bookId != null))
                    }, id != null)
                }
            }
        }
    }
}

internal const val MAX_QUERY = 200
internal const val SEARCH_DELAY = 300L

/** [kept] is false for a search, which this device doesn't keep. */
@Composable
internal fun <T> PagedResults(
    connection: DeviceConnection,
    fetch: suspend (LibraryApi, Int) -> Pair<kotlin.collections.List<T>, Int?>,
    kept: Boolean = true,
    row: @Composable (T) -> Unit,
) {
    var results by remember { mutableStateOf(emptyList<T>()) }
    var next by remember { mutableStateOf<Int?>(0) }
    var request by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(request) {
        loading = true
        val start = next ?: 0
        val before = results
        val show: (Pair<List<T>, Int?>) -> Unit = { (page, following) ->
            results = before + page
            next = following
        }
        failed =
            if (kept) {
                !connection.savedFirst({ fetch(it, start) }, show = show)
            } else {
                loadLibrary { fetch(connection.library, start) }?.let(show) == null
            }
        loading = false
    }
    LazyColumn {
        items(results) { row(it) }
        item {
            when {
                loading -> LibraryLoading(Modifier.fillMaxWidth())
                failed -> LibraryMessage(LibraryText.LIBRARY_UNAVAILABLE, { request++ })
                next != null -> TextButton(onClick = { request++ }, modifier = Modifier.fillMaxWidth()) { Text("More") }
                results.isEmpty() -> Text("No results", Modifier.padding(20.dp))
            }
        }
    }
}
