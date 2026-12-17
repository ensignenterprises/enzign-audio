package com.ensignenterprises.audio.playback

import android.content.ComponentName
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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

@Composable
internal fun rememberMedia3Session(attempt: Int): PlaybackSession {
    val status by rememberPlaybackController(attempt)
    val controller = status.controller
    return PlaybackSession(controller?.let { rememberMedia3Engine(it) }, status.failed)
}

@Composable
internal fun rememberMedia3Engine(player: Player): Media3Engine {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val engine = remember(player) { Media3Engine(player) }
    DisposableEffect(player, engine) {
        player.addListener(engine)
        engine.update()
        onDispose { player.removeListener(engine) }
    }
    LaunchedEffect(lifecycle, engine) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            engine.update()
            while (isActive) {
                delay(PROGRESS_REFRESH_MS)
                if (player.isPlaying) engine.update()
            }
        }
    }
    return engine
}

private const val PROGRESS_REFRESH_MS = 200L
