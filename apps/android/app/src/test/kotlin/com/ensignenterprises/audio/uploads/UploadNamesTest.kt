package com.ensignenterprises.audio.uploads

import com.ensignenterprises.audio.api.models.LibraryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals("Uploads/Part 1", uploadFolder(LibraryKind.spoken, listOf("Part 1.m4b", "Part 2.m4b")))
        assertEquals("Uploads", uploadFolder(LibraryKind.spoken, listOf("Book.epub")))
        assertEquals("Uploads/Story", uploadFolder(LibraryKind.spoken, listOf("notes.txt", "Story.mp3")))
    }

    @Test
    fun extensions() {
        assertEquals(".mp3", extensionOf("Song.MP3"))
        assertEquals("", extensionOf("README"))
        assertEquals("", extensionOf(".bashrc"))
    }
}
