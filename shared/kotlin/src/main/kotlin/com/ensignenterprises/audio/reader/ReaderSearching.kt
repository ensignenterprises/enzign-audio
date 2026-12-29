package com.ensignenterprises.audio.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val TYPING_PAUSE = 150L

/** The search of the open book. It outlives the sheet, so the next find is one tap away. */
internal class ReaderSearching(
    val document: ReaderDocument,
) {
    private val index by lazy { ReaderSearch(document.chapters, document.words) }
    var query by mutableStateOf("")
    var finds by mutableStateOf<ReaderFinds?>(null)
        private set
    val list = LazyListState()

    /** The find that is marked on the page. */
    var shown by mutableStateOf<ReaderFind?>(null)

    suspend fun search() {
        val wanted = query
        if (finds?.query == wanted) return
        if (wanted.isBlank()) {
            finds = null
            return
        }
        delay(TYPING_PAUSE)
        finds = withContext(Dispatchers.Default) { index.find(wanted) }
        list.requestScrollToItem(0)
    }

    fun snippet(find: ReaderFind) = index.snippet(find)
}
