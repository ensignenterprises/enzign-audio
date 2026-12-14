package com.ensignenterprises.audio.folders

import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryRoot
import com.ensignenterprises.audio.api.models.LibraryRootList
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

class FolderAccessTest {
    private val problem = "application/problem+json".toMediaType()

    private fun httpError(
        code: Int,
        body: String = "",
    ) = HttpException(Response.error<Unit>(code, body.toResponseBody(problem)))

    @Test
    fun adminsSeeFoldersAndMembersDoNot() {
        val list = LibraryRootList(setupNeeded = true, roots = emptyList())
        assertEquals(FolderAccess.Owner(list), folderAccess(Result.success(list)))
        assertEquals(FolderAccess.NotOwner, folderAccess(Result.failure(httpError(403))))
        assertEquals(FolderAccess.Unavailable, folderAccess(Result.failure(httpError(500))))
        assertEquals(FolderAccess.Unavailable, folderAccess(Result.failure(IOException("offline"))))
    }

    @Test
    fun serverDetailIsShownWhenPresent() {
        val body = """{"title":"Conflict","status":409,"detail":"This folder is already in the library"}"""
        assertEquals("This folder is already in the library", problemDetail(httpError(409, body)))
        assertNull(problemDetail(httpError(500, "not json")))
        assertNull(problemDetail(httpError(404, """{"title":"Not Found","status":404}""")))
        assertNull(problemDetail(IOException("offline")))
    }

    @Test
    fun rootsSplitByKind() {
        val music = LibraryRoot("1", "/srv/music", LibraryKind.music, managed = true, available = true)
        val books = LibraryRoot("2", "/srv/books", LibraryKind.spoken, managed = false, available = false)
        assertEquals(listOf(music), listOf(music, books).ofKind(LibraryKind.music))
        assertEquals(listOf(books), listOf(music, books).ofKind(LibraryKind.spoken))
    }
}
