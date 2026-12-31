package com.ensignenterprises.audio.reader

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.ensignenterprises.audio.platform.DesktopPreferences
import com.ensignenterprises.audio.platform.LocalAppFiles
import com.ensignenterprises.audio.platform.LocalDecodeImage
import com.ensignenterprises.audio.platform.LocalPreferences
import com.ensignenterprises.audio.platform.decodeImage
import com.ensignenterprises.audio.platform.openAppFile
import com.ensignenterprises.audio.reader.voices.VoicePlatform
import com.ensignenterprises.audio.theme.ArchiveTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.jetbrains.skia.EncodedImageFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.Color
import java.awt.event.KeyEvent as AwtKey
import java.io.File
import java.io.InputStream
import javax.imageio.ImageIO
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.math.abs

/** Takes books off the real shelf, drawn off screen. Set ENZIGN_SCENES to a folder to keep the pictures. */
class BookshelfSceneTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private lateinit var scene: ImageComposeScene
    private lateinit var store: DesktopReaderStore
    private var frame = 0L

    @Before
    fun open() {
        store = DesktopReaderStore(folder.root.toPath().resolve("reader"))
        val titles = listOf(
            "Book of Mormon", "Walden", "Moby-Dick", "Treasure Island", "Pilgrim’s Progress",
            "Vol. 07 — Journal of Discourses - Part 1 of 2", "Vol. 07 — Journal of Discourses - Part 2 of 2",
        ) + (1..6).map { "Vol. 0$it — Journal of Discourses" } + (8..12).map { "Vol. $it — Journal of Discourses" }
        kotlinx.coroutines.runBlocking {
            titles.forEachIndexed { index, title ->
                store.import("$title.txt", "Chapter 1\n${"Synthetic words. ".repeat(200 + index * 900)}\nChapter 2\nMore.".byteInputStream())
            }
            store.books().filter { it.title in setOf("Walden", "Book of Mormon", titles[5]) }.forEach {
                store.savePosition(it.id, ReaderPosition(0, 1, 40, 31), it.id)
            }
        }
        scene = onUi {
            ImageComposeScene(780, 2400, Density(2f)) {
                CompositionLocalProvider(
                    LocalReader provides Platform(store, ReaderNarration(scope, { Silent }), folder.root.resolve("cache")),
                    LocalPreferences provides { DesktopPreferences(folder.root.toPath().resolve("$it.properties")) },
                    LocalAppFiles provides ::openAppFile,
                    LocalDecodeImage provides ::decodeImage,
                ) {
                    ArchiveTheme { Surface(color = ReaderColors.Background) { ReaderLibrary() } }
                }
            }
        }
        repeat(20) {
            run(2)
            Thread.sleep(50)
        }
    }

    @After
    fun close() {
        onUi { scene.close() }
        scope.cancel()
    }

    @Test
    fun aBookOpensAndGoesBackWhenTheReaderTapsBesideIt() {
        settlePointer()
        val shelf = picture("shelf")
        click(BOOK)
        run(12)
        picture("pulled")
        run(35)
        picture("turning")
        run(60)
        picture("lifting")
        run(100)
        val open = picture("open")
        assertFalse(alike(shelf, open))

        click(Offset(500f, 960f))
        run(120)
        assertTrue("A tap on the book leaves it open", open.contentEquals(picture("still-open")))

        click(BESIDE)
        run(120)
        assertTrue("The shelf is as it was", alike(shelf, picture("back")))
    }

    @OptIn(InternalComposeUiApi::class)
    private fun type(text: String) {
        val source = JPanel()
        text.forEach { char ->
            val typed = AwtKey(source, AwtKey.KEY_TYPED, 0, 0, AwtKey.VK_UNDEFINED, char)
            onUi { scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = char.code, nativeEvent = typed)) }
        }
    }

    /** Longer than the pause after typing, and time to read the books. */
    private fun rest() = repeat(30) {
        run(4)
        Thread.sleep(50)
    }

    @Test
    fun aPhraseInAnyBookOpensItAndGoingBackShowsTheFindsAgain() {
        settlePointer()
        val shelf = picture("shelf")
        click(SEARCH)
        rest()
        type("synthetic words")
        rest()
        val found = picture("search-all")
        assertFalse(alike(shelf, found))
        click(Offset(300f, 900f))
        rest()
        val book = picture("search-all-book")
        assertFalse(alike(found, book))
        // The back button of the reader.
        click(Offset(50f, 50f))
        rest()
        assertTrue(alike(found, picture("search-all-back"), from = 360))
        val places = kotlinx.coroutines.runBlocking { store.books() }.first { "Part 1" in it.title }.position
        assertEquals("looking doesn't move the place", Triple(0, 1, 40), Triple(places.chapter, places.item, places.offset))
    }

    @Test
    fun aBookCanBePutBackWhileItIsStillOpening() {
        settlePointer()
        val shelf = picture("shelf")
        click(BOOK)
        run(40)
        click(BESIDE)
        run(120)
        assertTrue(alike(shelf, picture("back-early")))
    }

    @Test
    fun everyShelfOfASetHasItsNamePlate() {
        settlePointer()
        val shelf = ImageIO.read(picture("plates").inputStream())
        // Brass is yellower than anything else in the middle of the case.
        val brass = (0 until shelf.height).map { y ->
            (300..480).count { x ->
                val color = Color(shelf.getRGB(x, y))
                color.red > 190 && color.green > 150 && color.green - color.blue > 50
            } > 60
        }
        // A plate starts with several rows of brass above its text; gilt lines on the spines are thinner.
        val starts = brass.indices.filter { y -> (0..8).all { brass.getOrElse(y + it) { false } } }
        val plates = starts.count { y -> starts.none { it in y - 40 until y } }
        assertEquals("Continue reading, two shelves of the set, and the other books", 4, plates)
    }

    @Test
    fun theTitleIsGoneFromTheOpenCover() {
        // Two books that differ only in the title on the front look the same once that front has turned over.
        val first = "Tale 1"
        val twin = (2..400).map { "Tale $it" }.first { bookLook(it) == bookLook(first) }
        assertFalse(leftHalf(first, 0.55f).contentEquals(leftHalf(twin, 0.55f)))
        assertTrue(leftHalf(first, 1f).contentEquals(leftHalf(twin, 1f)))
    }

    private fun leftHalf(title: String, time: Float): IntArray = onUi {
        val stage = BookStage(400f, 800f, null)
        val held = ImageComposeScene(400, 800, Density(1f)) {
            HeldBook(readerSpine(ReaderBook(1, title, ReaderPosition(), 0)), null, stage) { stage.pose(time) }
        }
        try {
            val image = held.render(0).use { it.toComposeImageBitmap() }
            IntArray(195 * 800).also { image.readPixels(it, width = 195, height = 800) }
        } finally {
            held.close()
        }
    }

    @Test
    fun picturesShipWithTheApp() {
        ShelfPicture.entries.forEach { picture ->
            val image = openAppFile("bookshelf/${picture.file}.webp").use { decodeImage(it.readBytes()) }
            assertTrue(picture.name, image != null && image.width > 100)
        }
        assertEquals(null, decodeImage(byteArrayOf(1, 2, 3)))
    }

    /** Leaves the pointer beside the books, where the test ends too, so no hover shade differs. */
    private fun settlePointer() {
        onUi { scene.sendPointerEvent(PointerEventType.Move, BESIDE) }
        run(30)
    }

    private fun click(at: Offset) = onUi {
        scene.sendPointerEvent(PointerEventType.Press, at)
        scene.sendPointerEvent(PointerEventType.Release, at)
    }

    /** Frames of a 60 Hz screen, with a little real time for the book to load. */
    private fun run(frames: Int) {
        repeat(frames) {
            onUi { scene.render(frame++ * 16_666_667L).close() }
            Thread.sleep(1)
        }
    }

    private fun picture(name: String): ByteArray = onUi {
        val png = scene.render(frame++ * 16_666_667L).use { it.encodeToData(EncodedImageFormat.PNG)!!.bytes }
        System.getenv("ENZIGN_SCENES")?.let { File(it, "$name.png").writeBytes(png) }
        png
    }

    /** The book used last keeps a faint focus shade, which is all that may differ. */
    private fun alike(one: ByteArray, other: ByteArray, from: Int = 0): Boolean {
        val (first, second) = listOf(one, other).map { ImageIO.read(it.inputStream()) }
        val changed = (from until first.height).sumOf { y ->
            (0 until first.width).count { x ->
                listOf(0, 8, 16).any { abs((first.getRGB(x, y) shr it and 255) - (second.getRGB(x, y) shr it and 255)) > 40 }
            }
        }
        return changed < 200
    }

    private fun <T> onUi(action: () -> T): T {
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(action) }
        return result!!.getOrThrow()
    }

    private class Platform(
        override val storage: ReaderStorage,
        override val narration: ReaderNarration,
        override val cache: File,
    ) : ReaderPlatform {
        override val voices: VoicePlatform get() = error("Not used")

        @Composable
        override fun rememberImport(
            onImport: (suspend () -> Unit) -> Unit,
            consume: suspend (String, InputStream) -> Unit,
            onUnavailable: () -> Unit,
        ): () -> Unit = {}
    }

    private object Silent : Narrator {
        override suspend fun voices() = listOf("Offline")

        override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) = awaitCancellation()

        override fun close() = Unit
    }

    private companion object {
        /** A volume on the first shelf of the set. */
        val BOOK = Offset(200f, 1100f)
        val BESIDE = Offset(600f, 2200f)
        val SEARCH = Offset(616f, 58f)
    }
}
