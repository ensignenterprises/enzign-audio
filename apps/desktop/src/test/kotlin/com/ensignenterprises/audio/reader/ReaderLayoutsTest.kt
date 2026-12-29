package com.ensignenterprises.audio.reader

import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** The reader with its buttons in the places other reading apps have them. */
class ReaderLayoutsTest : ReaderSceneTest() {
    private fun use(layout: ReaderLayout) {
        onUi { settings.value = settings.value.copy(layout = layout) }
        settle()
    }

    private fun picture(name: String) = System.getenv("READER_PICTURES")?.let { folder ->
        val data = onUi { scene.render(frame++ * 16_000_000L).use { it.encodeToData(EncodedImageFormat.PNG)!!.bytes } }
        Files.write(Path.of(folder, "$name.png"), data)
    }

    @Test
    fun everyLayoutTurnsPagesWithItsOwnButton() {
        settle()
        for ((layout, x, y) in listOf(
            Triple(ReaderLayout.STANDARD, 257f, 672f),
            Triple(ReaderLayout.RIGHT, 372f, 600f),
            Triple(ReaderLayout.LEFT, 28f, 600f),
            Triple(ReaderLayout.BOTTOM, 240f, 672f),
        )) {
            use(layout)
            picture("layout-$layout")
            val before = place
            click(x, y)
            assertTrue("$layout: $place after $before", place.isAfter(before))
        }
    }

    @Test
    fun theEdgesOfThePageTurnItOnlyInTheOtherLayouts() {
        settle()
        click(390f, 300f)
        assertEquals("a tap still hides the controls", 0, place.item)
        click(390f, 300f)
        for (layout in listOf(ReaderLayout.RIGHT, ReaderLayout.LEFT, ReaderLayout.BOTTOM)) {
            use(layout)
            val left = if (layout == ReaderLayout.LEFT) 80f else 40f
            val before = place
            click(if (layout == ReaderLayout.RIGHT) 320f else 380f, 300f)
            assertTrue("$layout: $place after $before", place.isAfter(before))
            click(left, 300f)
            assertFalse("$layout: $place back from there", place.isAfter(before))
            click(205f, 300f)
            assertFalse("$layout: the middle turns nothing", place.isAfter(before))
            click(205f, 300f)
        }
    }

    @Test
    fun hidingTheButtonsOnTheSideLeavesTheTextWhereItIs() {
        settle()
        use(ReaderLayout.LEFT)
        picture("side-shown")
        val heights = place
        click(205f, 300f)
        picture("side-hidden")
        assertEquals(heights, place)
    }

    @Test
    fun changingTheLayoutKeepsThePlace() {
        settle()
        repeat(3) { page(forward = true) }
        use(ReaderLayout.STANDARD.next())
        // The first change lines the top word up with the top of the screen.
        use(ReaderLayout.STANDARD)
        val before = pixels()
        val saved = place
        listOf(ReaderLayout.LEFT, ReaderLayout.BOTTOM, ReaderLayout.RIGHT, ReaderLayout.STANDARD).forEach(::use)
        assertEquals(saved, place)
        assertArrayEquals(before, pixels())
    }

    @Test
    fun lookingAroundHasItsWayBackInEveryLayout() {
        settle()
        click(364f, 672f)
        for (layout in ReaderLayout.entries) {
            use(layout)
            picture("back-$layout")
        }
        click(180f, 648f)
        assertEquals(0, place.chapter)
    }

    @Test
    fun thePickerInTheMenuChangesTheLayout() {
        settle()
        click(328f, 26f)
        picture("picker")
        click(360f, 330f)
        assertEquals(ReaderLayout.BOTTOM, settings.value.layout)
        picture("picker-bottom")
    }

    private fun ReaderLayout.next() = ReaderLayout.entries[(ordinal + 1) % ReaderLayout.entries.size]
}
