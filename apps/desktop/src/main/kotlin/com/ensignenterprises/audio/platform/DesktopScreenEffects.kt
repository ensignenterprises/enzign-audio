package com.ensignenterprises.audio.platform

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.window.DialogProperties
import com.ensignenterprises.audio.playback.LocalPlayerDialog
import com.ensignenterprises.audio.profile.LocalProfileRemovalMenu
import com.ensignenterprises.audio.reader.DesktopReader
import com.ensignenterprises.audio.reader.LocalReader
import java.awt.Frame
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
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
            if (narration.document == null) false else when (key) {
                Key.MediaPlayPause -> true.also { narration.toggle() }
                Key.MediaPlay -> true.also { narration.play() }
                Key.MediaPause -> true.also { narration.pause() }
                Key.MediaStop -> true.also { narration.stop() }
                Key.MediaNext, Key.MediaSkipForward -> true.also { narration.skip(true) }
                Key.MediaPrevious, Key.MediaSkipBackward -> true.also { narration.skip(false) }
                else -> false
            }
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
        LocalOnStop provides { stop -> OnWindowStop(frame, stop) },
        LocalOpenUri provides { uri ->
            try {
                uriHandler.openUri(uri)
            } catch (_: IllegalArgumentException) {
                notice("Couldn’t open the browser.")
            }
        },
        LocalNotice provides notice,
        LocalReader provides reader,
        LocalProfileRemovalMenu provides { label, remove, row ->
            ContextMenuArea(items = { listOf(ContextMenuItem(label, remove)) }, content = row)
        },
        LocalPlayerDialog provides DialogProperties(usePlatformDefaultWidth = true),
        content = content,
    )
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
