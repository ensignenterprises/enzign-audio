package com.ensignenterprises.audio.reader

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JPanel
import java.awt.event.KeyEvent as AwtKey

/** Searches the open book the way a reader does. */
class ReaderSearchSceneTest : ReaderSceneTest() {
    @OptIn(InternalComposeUiApi::class)
    private fun type(text: String) {
        val source = JPanel()
        text.forEach { char ->
            val typed = AwtKey(source, AwtKey.KEY_TYPED, 0, 0, AwtKey.VK_UNDEFINED, char)
            val event = KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = char.code, nativeEvent = typed)
            onUi { scene.sendKeyEvent(event) }
        }
        settle()
    }

    private fun picture(name: String) = System.getenv("READER_PICTURES")?.let { folder ->
        val data = onUi { scene.render(frame++ * 16_000_000L).use { it.encodeToData(EncodedImageFormat.PNG)!!.bytes } }
        Files.write(Path.of(folder, "$name.png"), data)
    }

    @Test
    fun aTappedFindOpensThePassageAndKeepsThePlace() {
        settle()
        page(forward = true)
        val home = place
        val before = pixels()
        click(232f, 26f)
        type("paragraph 9")
        picture("search")
        assertFalse("the finds are listed", before.contentEquals(pixels()))
        // The second find is in the second chapter.
        click(180f, 420f)
        picture("found")
        assertEquals("looking doesn't move the place", home, place)
        // Staying does.
        click(245f, 77f)
        assertEquals(1, place.chapter)
        assertEquals(10, place.item)
        click(232f, 26f)
        picture("search-again")
    }

    @Test
    fun goingBackTakesTheMarkOffThePage() {
        settle()
        page(forward = true)
        val before = pixels()
        click(232f, 26f)
        type("paragraph 1")
        click(180f, 260f)
        assertFalse(before.contentEquals(pixels()))
        click(180f, 77f)
        page(forward = true)
        assertTrue("$place", place.chapter == 0)
    }
}
