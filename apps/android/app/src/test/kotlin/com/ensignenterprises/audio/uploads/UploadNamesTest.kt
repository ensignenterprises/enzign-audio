package com.ensignenterprises.audio.uploads

import com.ensignenterprises.audio.api.models.LibraryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadNamesTest {
    @Test
    fun namesAreMadeSafeForTheServer() {
        assertEquals("AC_DC_ Back.mp3", safeName("AC/DC: Back.mp3"))
        assertEquals("hidden.mp3", safeName(".hidden.mp3"))
        assertEquals("a_b.txt", safeName("a\u0000b.txt"))
        assertNull(safeName(" ... "))
        val long = safeName("x".repeat(300) + ".flac")!!
        assertEquals(200, long.length)
        assertEquals(".flac", extensionOf(long))
    }

    @Test
    fun namesFitTheServersByteLimitAndAvoidDeviceNames() {
        val japanese = safeName("曲".repeat(100) + ".mp3")!!
        assertEquals(true, japanese.toByteArray().size <= 200)
        assertEquals(".mp3", extensionOf(japanese))
        assertEquals("_CON.mp3", safeName("CON.mp3"))
        assertEquals("a_b.mp3", safeName("a\u0085b.mp3"))
    }

    @Test
    fun spokenBatchesGetTheirOwnFolder() {
        assertEquals("Uploads", uploadFolder(LibraryKind.music, listOf("one.mp3", "two.mp3")))
        val parts = listOf("Part 1.m4b", "Part 2.m4b")
        assertEquals("Uploads/batch/Part 1", uploadFolder(LibraryKind.spoken, parts, batch = "batch"))
    }

    @Test
    fun booksThatStartWithTheSameNameStayApart() {
        val book = listOf("01.mp3", "02.mp3")
        val first = uploadFolder(LibraryKind.spoken, book, ON_DEVICE_FOLDER)
        assertTrue(first, Regex("""My music/\d{4}-\d\d-\d\d \d\d\.\d\d\.\d\d/01""").matches(first))
        assertNotEquals(
            uploadFolder(LibraryKind.spoken, book, batch = "one"),
            uploadFolder(LibraryKind.spoken, book, batch = "two"),
        )
    }

    @Test
    fun extensions() {
        assertEquals(".mp3", extensionOf("Song.MP3"))
        assertEquals("", extensionOf("README"))
        assertEquals("", extensionOf(".bashrc"))
    }
}
