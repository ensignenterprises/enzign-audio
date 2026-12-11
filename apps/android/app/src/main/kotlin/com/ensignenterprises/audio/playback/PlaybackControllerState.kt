package com.ensignenterprises.audio.playback

import android.content.ComponentName
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.util.concurrent.ExecutionException

internal data class PlaybackControllerState(
    val controller: MediaController? = null,
    val failed: Boolean = false,
)

@Composable
internal fun rememberPlaybackController(attempt: Int): State<PlaybackControllerState> {
    val context = LocalContext.current.applicationContext
    val state = remember(attempt) { mutableStateOf(PlaybackControllerState()) }
    DisposableEffect(context, attempt) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future =
            MediaController
                .Builder(context, token)
                .setListener(
                    object : MediaController.Listener {
                        override fun onDisconnected(controller: MediaController) {
                            state.value = PlaybackControllerState(failed = true)
                        }
                    },
                ).buildAsync()
        var disposed = false
        future.addListener(
            {
                if (!disposed) {
                    state.value =
                        try {
                            PlaybackControllerState(controller = future.get())
                        } catch (_: ExecutionException) {
                            PlaybackControllerState(failed = true)
                        }
                }
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            disposed = true
            MediaController.releaseFuture(future)
        }
    }
    return state
}
