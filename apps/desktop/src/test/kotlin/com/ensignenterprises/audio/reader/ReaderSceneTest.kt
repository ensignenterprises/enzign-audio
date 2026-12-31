package com.ensignenterprises.audio.reader

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.ensignenterprises.audio.platform.LocalPageKeys
import com.ensignenterprises.audio.platform.LocalPreferences
import com.ensignenterprises.audio.platform.DesktopPreferences
import com.ensignenterprises.audio.reader.voices.VoicePlatform
import com.ensignenterprises.audio.theme.ArchiveTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import javax.swing.SwingUtilities

/** Draws the real reader page off screen. */
abstract class ReaderSceneTest {
    @get:Rule
    val folder = TemporaryFolder()

    internal val chapters = List(3) { chapter ->
        ReaderChapter("Chapter ${chapter + 1}", List(12) { "Paragraph $it. " + "Synthetic words fill this line. ".repeat(12) })
    }
    internal val book = ReaderDocument(ReaderBook(1, "Synthetic", ReaderPosition(), 0), chapters)
    internal val scope = CoroutineScope(Dispatchers.Unconfined)
    internal val narration = ReaderNarration(scope, { SilentNarrator })
    internal val settings = mutableStateOf(ReaderSettings())
    internal val shown = mutableStateOf(true)

    /** What a search of all books opens the page with. */
    internal open val sought: Sought? = null
    internal var place = ReaderPosition()
    internal lateinit var turn: (Boolean) -> Unit
    internal var frame = 0L

    internal lateinit var scene: ImageComposeScene

    @Before
    fun open() {
        scene = onUi(::readerScene)
    }

    private fun readerScene() =
        ImageComposeScene(400, 700, Density(1f)) {
            CompositionLocalProvider(
                LocalReader provides Platform(narration),
                LocalPreferences provides { DesktopPreferences(folder.root.toPath().resolve("$it.properties")) },
                LocalPageKeys provides { turn = it },
            ) {
                ArchiveTheme {
                    Surface(color = ReaderColors.Background, contentColor = ReaderColors.Ivory) {
                        if (shown.value) ReaderPage(book.at(place), settings.value, { settings.value = it }, { place = it }, {}, {}, sought = sought)
                    }
                }
            }
        }

    @After
    fun close() {
        onUi { scene.close() }
        scope.cancel()
    }

    /** Closes the book and opens it again at the saved place. */
    internal fun reopen() {
        onUi { shown.value = false }
        settle()
        onUi { shown.value = true }
        settle()
    }

    private fun ReaderDocument.at(place: ReaderPosition) = copy(book = book.copy(position = place))

    /** What is on screen from [startY] down, without the controls around the text. */
    internal fun pixels(startY: Int = 200): IntArray = onUi {
        val image = scene.render(frame++ * 16_000_000L).use { it.toComposeImageBitmap() }
        val height = minOf(400, 700 - startY)
        IntArray(400 * height).also { image.readPixels(it, startY = startY, width = 400, height = height) }
    }

    internal fun click(x: Float, y: Float) {
        onUi {
            scene.sendPointerEvent(PointerEventType.Press, Offset(x, y))
            scene.sendPointerEvent(PointerEventType.Release, Offset(x, y))
        }
        settle()
    }

    internal fun page(forward: Boolean, frames: Int = 60) {
        onUi { turn(forward) }
        settle(frames)
    }

    /** Runs long enough for the scroll and the delayed save of the place. */
    internal fun settle(frames: Int = 60) {
        repeat(frames) {
            onUi { scene.render(frame * 16_000_000L).close() }
            frame++
        }
        if (frames >= 60) {
            Thread.sleep(400)
            onUi { scene.render(frame++ * 16_000_000L).close() }
        }
    }

    internal fun <T> onUi(action: () -> T): T {
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(action) }
        return result!!.getOrThrow()
    }

    internal fun ReaderPosition.isAfter(other: ReaderPosition) =
        compareValuesBy(this, other, { it.chapter }, { it.item }, { it.offset }) > 0

    private class Platform(override val narration: ReaderNarration) : ReaderPlatform {
        override val storage: ReaderStorage get() = error("Not used")
        override val cache: File get() = error("Not used")
        override val voices: VoicePlatform get() = error("Not used")

        @Composable
        override fun rememberImport(
            onImport: (suspend () -> Unit) -> Unit,
            consume: suspend (String, InputStream) -> Unit,
            onUnavailable: () -> Unit,
        ): () -> Unit = {}
    }

    private object SilentNarrator : Narrator {
        override suspend fun voices() = listOf("Offline")

        override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) = awaitCancellation()

        override fun close() = Unit
    }
}
