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

    private class Named(
        override val name: String,
        override val size: Long = 1,
        override val folders: List<String> = emptyList(),
    ) : UploadSource {
        override fun open(offset: Long) = error("unused")
    }

    private fun targets(
        kind: LibraryKind,
        pick: AudioPick,
        base: String = ON_DEVICE_FOLDER,
    ) = uploadFolders(kind, pick, base).let { target -> pick.files.map(target) }

    @Test
    fun partsChosenTogetherBecomeOneBook() {
        assertEquals(
            listOf("Uploads", "Uploads"),
            targets(LibraryKind.music, AudioPick(listOf(Named("a.mp3"), Named("b.mp3"))), UPLOAD_FOLDER),
        )
        val parts = targets(LibraryKind.spoken, AudioPick(listOf(Named("Part 2.mp3"), Named("Part 1.mp3"))))
        assertEquals(1, parts.toSet().size)
        assertTrue(parts[0], Regex("My music/Part 1 [0-9a-f]{8}/Part 1").matches(parts[0]))
    }

    @Test
    fun theSameChoiceGoesToTheSameFolderAndAnotherBookDoesNot() {
        val book = AudioPick(listOf(Named("01.mp3", 10), Named("02.mp3", 20)))
        val again = AudioPick(book.files.reversed())
        val other = AudioPick(listOf(Named("01.mp3", 11), Named("02.mp3", 20)))
        assertEquals(targets(LibraryKind.spoken, book).toSet(), targets(LibraryKind.spoken, again).toSet())
        assertNotEquals(targets(LibraryKind.spoken, book), targets(LibraryKind.spoken, other))
    }

    @Test
    fun aFolderKeepsItsFolders() {
        val files =
            listOf(
                Named("Loose.m4b", folders = listOf("Books")),
                Named("01.mp3", folders = listOf("Books", "Emma: a novel", "CD 1")),
            )
        assertEquals(
            listOf("My music/Books", "My music/Books/Emma_ a novel/CD 1"),
            targets(LibraryKind.music, AudioPick(files, "content://tree")),
        )
        val spoken = targets(LibraryKind.spoken, AudioPick(files, "content://tree"))
        val expected = Regex("My music/Books [0-9a-f]{8}/Books/Emma_ a novel/CD 1")
        assertTrue(spoken[1], expected.matches(spoken[1]))
        // A folder of the same name somewhere else holds other books.
        assertNotEquals(spoken, targets(LibraryKind.spoken, AudioPick(files, "content://other")))
        // A book added to the folder later doesn't move the ones before it.
        val more = AudioPick(files + Named("New.mp3", folders = listOf("Books")), "content://tree")
        assertEquals(spoken[1], targets(LibraryKind.spoken, more)[1])
    }

    @Test
    fun deepAndLongFoldersFitTheServersLimits() {
        val deep = (1..12).map { "Level $it" }
        val long = (1..6).map { "$it" + "曲".repeat(60) }
        val dotted = listOf("J.S. Bach - The Well-Tempered Clavier, " + "Book and Fugue ".repeat(6))
        // A full-width space, which the server trims too, ends up last.
        val wide = listOf("a" + "曲".repeat(32) + "\u3000" + "曲".repeat(10))
        for (kind in LibraryKind.entries) {
            for (folders in listOf(deep, long, dotted, wide)) {
                val target = targets(kind, AudioPick(listOf(Named("a.mp3", folders = folders)), "tree")).single()
                val parts = target.split("/")
                assertTrue(target, parts.size <= 8 && target.toByteArray().size <= 400)
                assertTrue(target, parts.last().startsWith(folders.last().take(8)))
                assertTrue(target, parts.all { it.toByteArray().size <= 100 && it == it.trim().trim('.') })
            }
        }
    }

    @Test
    fun extensions() {
        assertEquals(".mp3", extensionOf("Song.MP3"))
        assertEquals("", extensionOf("README"))
        assertEquals("", extensionOf(".bashrc"))
    }
}
