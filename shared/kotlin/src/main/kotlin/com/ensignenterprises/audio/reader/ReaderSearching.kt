package com.ensignenterprises.audio.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val TYPING_PAUSE = 150L

/** The search of the open book. It outlives the sheet, so the next find is one tap away. */
internal class ReaderSearching(
    val document: ReaderDocument,
    query: String = "",
    shown: ReaderFind? = null,
    row: Int = 0,
) {
    private val index by lazy { ReaderSearch(document.chapters, document.words) }
    var query by mutableStateOf(query)
    var finds by mutableStateOf<ReaderFinds?>(null)
        private set
    val list = LazyListState(row)

    /** The find that is marked on the page. */
    var shown by mutableStateOf(shown)

    /** Whether [finds] belong to what is typed now. Older ones stay in sight, but don't open. */
    val current get() = finds?.query == query

    private var restored = query

    suspend fun search() {
        val wanted = query
        if (finds?.query == wanted) return
        if (wanted.isBlank()) {
            finds = null
            return
        }
        delay(TYPING_PAUSE)
        finds = withContext(Dispatchers.Default) { index.find(wanted) }
        if (wanted != restored) list.requestScrollToItem(0)
        restored = ""
    }

    fun snippet(find: ReaderFind) = index.snippet(find)

    companion object {
        /** Finding again is quick, so only the question and the place in the list are kept. */
        fun saver(document: ReaderDocument) =
            listSaver<ReaderSearching, Any>(
                save = {
                    val row = it.list.firstVisibleItemIndex
                    listOf(it.query, row) + it.shown?.let { find -> listOf(find.word, find.length) }.orEmpty()
                },
                restore = {
                    val shown = if (it.size > 2) ReaderFind(it[2] as Int, it.last() as Int) else null
                    ReaderSearching(document, it[0] as String, shown, it[1] as Int)
                },
            )
    }
}
