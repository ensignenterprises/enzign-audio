package com.ensignenterprises.audio.reader

import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class ReaderBrightnessTest : ReaderSceneTest() {
    private fun light() = pixels().sumOf { (it shr 8 and 0xFF).toLong() }

    private fun picture(name: String) = System.getenv("READER_PICTURES")?.let { folder ->
        val data = onUi { scene.render(frame++ * 16_000_000L).use { it.encodeToData(EncodedImageFormat.PNG)!!.bytes } }
        Files.write(Path.of(folder, "$name.png"), data)
    }

    @Test
    fun aDarkerSettingDarkensThePageAndTextStaysReadable() {
        settle()
        val before = pixels()
        val full = light()
        onUi { settings.value = settings.value.copy(brightness = 40) }
        settle()
        assertTrue("${light()} of $full", light() < full * 0.6)
        onUi { settings.value = settings.value.copy(brightness = readerBrightness.first) }
        settle()
        assertTrue("the text still shows", pixels().distinct().size > 2)
        picture("darkest")
        onUi { settings.value = settings.value.copy(brightness = null) }
        settle()
        assertArrayEquals(before, pixels())
    }

    @Test
    fun theSliderSavesTheBrightness() {
        settle()
        assertNull(settings.value.brightness)
        click(328f, 26f)
        picture("appearance")
        click(200f, 503f)
        assertEquals(50f, settings.value.brightness?.toFloat() ?: 0f, 8f)
        assertEquals("the text size stays", DEFAULT_TEXT_SIZE, settings.value.size)
    }
}
