package com.ensignenterprises.audio.controls

import com.sun.jna.Platform
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser.MSG
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

internal suspend fun platformControls(controls: DesktopMediaControls) {
    try {
        if (Platform.isWindows()) {
            // RegisterHotKey and the message queue belong to the same OS thread.
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
                withContext(dispatcher) { windowsKeys(controls) }
            }
        } else {
            withContext(Dispatchers.IO) { serveMpris(controls) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A missing session bus or unavailable hotkey must not disable playback.
    }
}

private suspend fun windowsKeys(controls: DesktopMediaControls) {
    val user = User32.INSTANCE
    val keys = mapOf(0xB0 to MediaCommand.NEXT, 0xB1 to MediaCommand.PREVIOUS, 0xB2 to MediaCommand.STOP, 0xB3 to MediaCommand.TOGGLE)
    val message = MSG()
    controls.state.map { it.claimWindowsKeys }.distinctUntilChanged().collectLatest { claim ->
        if (claim) {
            val registered = keys.keys.filter { user.RegisterHotKey(null, it, 0x4000, it) }
            try {
                while (currentCoroutineContext().isActive) {
                    while (user.PeekMessage(message, null, 0x0312, 0x0312, 1)) {
                        keys[message.wParam.toInt()]?.let(controls::send)
                    }
                    delay(60)
                }
            } finally {
                registered.forEach { user.UnregisterHotKey(null, it) }
            }
        }
    }
}
