package com.ensignenterprises.audio.controls

import androidx.compose.runtime.snapshotFlow
import com.ensignenterprises.audio.playback.DesktopPlaybackEngine
import com.ensignenterprises.audio.playback.NowPlaying
import com.ensignenterprises.audio.reader.ReaderNarration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal enum class MediaCommand {
    NEXT, PREVIOUS, PAUSE, PLAY, TOGGLE, STOP;

    fun handle(narration: ReaderNarration): Boolean {
        if (narration.controlsDocument == null) return false
        when (this) {
            NEXT -> narration.skip(true)
            PREVIOUS -> narration.skip(false)
            PAUSE -> narration.pause()
            PLAY -> narration.play()
            TOGGLE -> narration.toggle()
            STOP -> narration.stop()
        }
        return true
    }

    fun handle(library: DesktopPlaybackEngine) {
        when (this) {
            NEXT -> library.seekToNextMediaItem()
            PREVIOUS -> library.seekToPreviousMediaItem()
            PAUSE -> library.toggle(true)
            PLAY -> library.toggle(false)
            TOGGLE -> library.togglePlayback()
            STOP -> library.stop()
        }
    }
}

internal data class ReadingMedia(
    val key: String,
    val title: String,
    val chapter: String?,
    val playing: Boolean,
    val speed: Float,
)

internal data class DesktopMediaState(
    val library: NowPlaying = NowPlaying(),
    val reading: ReadingMedia? = null,
) {
    val claimWindowsKeys get() = reading != null || library.active && !library.paused
}

internal class DesktopMediaControls(
    private val scope: CoroutineScope,
    private val playback: StateFlow<DesktopPlaybackEngine?>,
    private val narration: ReaderNarration,
) {
    private fun reading(): ReadingMedia? =
        narration.controlsDocument?.let { book ->
            ReadingMedia(
                book.key,
                book.book.title,
                narration.position?.chapter?.let { book.chapters.getOrNull(it)?.title },
                narration.playing,
                narration.speed,
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<DesktopMediaState> =
        playback.flatMapLatest { it?.state ?: flowOf(NowPlaying()) }
            .combine(snapshotFlow { reading() }, ::DesktopMediaState)
            .stateIn(scope, SharingStarted.Eagerly, DesktopMediaState(playback.value?.state?.value ?: NowPlaying(), reading()))

    fun send(command: MediaCommand) {
        scope.launch {
            if (!command.handle(narration)) playback.value?.let(command::handle)
        }
    }

    fun seekLibrary(seek: DesktopPlaybackEngine.() -> Unit) {
        scope.launch {
            if (narration.controlsDocument == null) playback.value?.seek()
        }
    }
}
