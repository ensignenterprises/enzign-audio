package com.ensignenterprises.audio.uploads

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DesktopAudioFileTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun put(path: String) = File(temporary.root, path).apply {
        parentFile.mkdirs()
        writeText(path)
    }

    @Test
    fun readsAFolderWithItsFolders() {
        put("Books/Emma/01.mp3")
        put("Books/Loose.m4b")
        put("Books/.Trash/old.mp3")
        val pick = audioFolder(File(temporary.root, "Books"))
        assertEquals(
            mapOf("01.mp3" to listOf("Books", "Emma"), "Loose.m4b" to listOf("Books")),
            pick.files.associate { it.name to it.folders },
        )
        assertEquals(File(temporary.root, "Books").absolutePath, pick.folder)
    }

    @Test
    fun refusesAFileThatChangedSinceItWasChosen() {
        val file = put("song.mp3")
        val chosen = DesktopFileAccess.reopen(file.absolutePath, "song.mp3", file.length())
        assertArrayEquals("mp3".toByteArray(), chosen.open(5).use { it.readBytes() })
        file.appendText("more")
        assertThrows(IOException::class.java) { chosen.open(0) }
    }
}
