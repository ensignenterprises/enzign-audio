package com.ensignenterprises.audio.favorites

import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.library.ShelfEntry
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

class MoveDeviceFavoritesTest {
    private val entries =
        listOf(
            ShelfEntry("album-1", "Test Album", null, book = false),
            ShelfEntry("gone", "Test Gone", null, book = false),
            ShelfEntry("book-1", "Test Book", null, book = true),
        )

    @Test
    fun movesAlbumsAndBooksAndDropsItemsNoLongerInTheLibrary() {
        val added = mutableListOf<Pair<FavoriteKind, String>>()
        val moved =
            runBlocking {
                moveDeviceFavorites(entries) { kind, id ->
                    if (id == "gone") throw HttpException(Response.error<Unit>(404, "".toResponseBody()))
                    added += kind to id
                }
            }
        assertTrue(moved)
        assertEquals(listOf(FavoriteKind.album to "album-1", FavoriteKind.book to "book-1"), added)
    }

    @Test
    fun keepsDeviceFavoritesWhenTheServerCannotBeReached() {
        assertFalse(runBlocking { moveDeviceFavorites(entries) { _, _ -> throw IOException("offline") } })
        val serverError = HttpException(Response.error<Unit>(500, "".toResponseBody()))
        assertFalse(runBlocking { moveDeviceFavorites(entries) { _, _ -> throw serverError } })
    }
}
