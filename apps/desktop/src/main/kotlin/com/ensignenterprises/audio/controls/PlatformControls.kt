package com.ensignenterprises.audio.controls

import com.ensignenterprises.audio.playback.NowPlaying
import com.ensignenterprises.audio.playback.DesktopPlaybackEngine
import kotlinx.coroutines.CancellationException
import com.sun.jna.Platform
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser.MSG
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher

internal suspend fun platformControls(queue: DesktopPlaybackEngine) {
    try {
        if (Platform.isWindows()) {
            // RegisterHotKey and the message queue belong to the same OS thread.
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
                withContext(dispatcher) { windowsKeys(queue) }
            }
        } else {
            withContext(Dispatchers.IO) { serveMpris(queue) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A missing session bus or unavailable hotkey must not disable playback.
    }
}

internal val NowPlaying.claimWindowsKeys get() = active && !paused

private suspend fun windowsKeys(queue: DesktopPlaybackEngine) {
    val user = User32.INSTANCE
    val keys = mapOf(0xB0 to queue::seekToNextMediaItem, 0xB1 to queue::seekToPreviousMediaItem, 0xB2 to queue::stop, 0xB3 to { queue.togglePlayback() })
    val message = MSG()
    queue.state.collect { state ->
        if (state.claimWindowsKeys) {
            val registered = keys.keys.filter { user.RegisterHotKey(null, it, 0x4000, it) }
            try {
                while (currentCoroutineContext().isActive && queue.state.value.claimWindowsKeys) {
                    while (user.PeekMessage(message, null, 0x0312, 0x0312, 1)) {
                        keys[message.wParam.toInt()]?.invoke()
                    }
                    delay(60)
                }
            } finally {
                registered.forEach { user.UnregisterHotKey(null, it) }
            }
        }
    }
}
