package com.ensignenterprises.audio.platform

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.window.DialogProperties
import com.ensignenterprises.audio.controls.MediaCommand
import com.ensignenterprises.audio.playback.LocalPlayerDialog
import com.ensignenterprises.audio.profile.LocalProfileRemovalMenu
import com.ensignenterprises.audio.reader.DesktopKokoroAssets
import com.ensignenterprises.audio.reader.DesktopReader
import com.ensignenterprises.audio.reader.LocalReader
import org.jetbrains.skia.Image
import java.awt.Frame
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.file.Path

internal class DesktopBack {
    private val handlers = LinkedHashMap<Any, () -> Unit>()
    var mediaKey: (Key) -> Boolean = { false }

    @Composable
    fun Handler(enabled: Boolean, back: () -> Unit) {
        val slot = remember { Any() }
        val current = rememberUpdatedState(back)
        DisposableEffect(slot, enabled) {
            if (enabled) handlers[slot] = { current.value() }
            onDispose { handlers.remove(slot) }
        }
    }

    private var pages: ((Boolean) -> Unit)? = null

    @Composable
    fun PageKeys(turn: (Boolean) -> Unit) {
        val current = rememberUpdatedState(turn)
        DisposableEffect(Unit) {
            val handler = { forward: Boolean -> current.value(forward) }
            pages = handler
            onDispose { if (pages === handler) pages = null }
        }
    }

    private var find: (() -> Unit)? = null

    @Composable
    fun FindKey(open: () -> Unit) {
        val current = rememberUpdatedState(open)
        DisposableEffect(Unit) {
            val handler = { current.value() }
            find = handler
            onDispose { if (find === handler) find = null }
        }
    }

    fun openSearch(): Boolean {
        val open = find ?: return false
        open()
        return true
    }

    fun turnPage(forward: Boolean): Boolean {
        val turn = pages ?: return false
        turn(forward)
        return true
    }

    fun dispatch(): Boolean {
        val handler = handlers.values.lastOrNull() ?: return false
        handler()
        return true
    }
}

@Composable
internal fun DesktopScreenEffects(
    frame: Frame,
    directory: Path,
    back: DesktopBack,
    notice: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    val preferences = remember(directory) {
        val stores = mutableMapOf<String, ShelfPreferences>()
        val provider: (String) -> ShelfPreferences = { name ->
            stores.getOrPut(name) { DesktopPreferences(directory.resolve("preferences").resolve("$name.properties")) }
        }
        provider
    }
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val reader = remember(frame, directory) { DesktopReader(frame, directory.resolve("reader"), scope) }
    DisposableEffect(reader) {
        val narration = reader.narration
        back.mediaKey = { key ->
            val command = when (key) {
                Key.MediaPlayPause -> MediaCommand.TOGGLE
                Key.MediaPlay -> MediaCommand.PLAY
                Key.MediaPause -> MediaCommand.PAUSE
                Key.MediaStop -> MediaCommand.STOP
                Key.MediaNext, Key.MediaSkipForward -> MediaCommand.NEXT
                Key.MediaPrevious, Key.MediaSkipBackward -> MediaCommand.PREVIOUS
                else -> null
            }
            command?.handle(narration) == true
        }
        onDispose {
            back.mediaKey = { false }
            narration.close()
        }
    }
    OnWindowStop(frame) { if (reader.narration.playing) reader.narration.persist() }
    CompositionLocalProvider(
        LocalPreferences provides preferences,
        LocalBackHandler provides { enabled, handler -> back.Handler(enabled, handler) },
        LocalPageKeys provides { turn -> back.PageKeys(turn) },
        LocalFindKey provides { open -> back.FindKey(open) },
        LocalOnStop provides { stop -> OnWindowStop(frame, stop) },
        LocalOpenUri provides { uri ->
            try {
                uriHandler.openUri(uri)
            } catch (_: IllegalArgumentException) {
                notice("Couldn’t open the browser.")
            }
        },
        LocalAppFiles provides ::openAppFile,
        LocalDecodeImage provides ::decodeImage,
        LocalNotice provides notice,
        LocalReader provides reader,
        LocalProfileRemovalMenu provides { label, remove, row ->
            ContextMenuArea(items = { listOf(ContextMenuItem(label, remove)) }, content = row)
        },
        LocalPlayerDialog provides DialogProperties(usePlatformDefaultWidth = true),
        content = content,
    )
}

internal fun decodeImage(bytes: ByteArray): ImageBitmap? =
    runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

/** Licenses are in the app's own jar; the narration files beside it bring theirs. */
internal fun openAppFile(path: String): InputStream =
    if (path.startsWith("kokoro/")) {
        DesktopKokoroAssets().open(path.removePrefix("kokoro/"))
    } else {
        DesktopReader::class.java.getResourceAsStream("/$path") ?: throw FileNotFoundException(path)
    }

@Composable
private fun OnWindowStop(frame: Frame, stop: () -> Unit) {
    val current = rememberUpdatedState(stop)
    DisposableEffect(frame) {
        val listener = object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = current.value()
            override fun windowIconified(e: WindowEvent) = current.value()
        }
        frame.addWindowListener(listener)
        onDispose { frame.removeWindowListener(listener) }
    }
}
