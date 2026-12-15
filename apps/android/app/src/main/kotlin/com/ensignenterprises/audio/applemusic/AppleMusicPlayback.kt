package com.ensignenterprises.audio.applemusic

import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.playback.AudibleSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** What MusicKit is playing, as the row that started it names it. */
internal data class AppleMusicNowPlaying(
    val title: String,
    val subtitle: String,
    val artwork: String?,
    val paused: Boolean,
)

/**
 * Apple Music playback through MusicKit, which plays inside this app. Only this page drives
 * it, so it claims the speaker before every start and pauses whenever another component
 * claims it: exactly one component is audible at a time.
 */
internal class AppleMusicPlayback(
    private val sdk: AppleMusicSdk,
    private val audible: AudibleOwner,
    scope: CoroutineScope,
) {
    private val playing = MutableStateFlow<AppleMusicNowPlaying?>(null)
    val nowPlaying: StateFlow<AppleMusicNowPlaying?> = playing.asStateFlow()

    init {
        scope.launch {
            audible.claims.filterNotNull().collect { claim ->
                if (claim.source != AudibleSource.APPLE_MUSIC) pauseForOthers()
            }
        }
    }

    /** Plays [item]; false when it has no catalogue ID or MusicKit couldn't start, so the caller can explain. */
    fun play(item: AppleMusicItem): Boolean {
        val catalogId = item.catalogId ?: return false
        audible.claim(AudibleSource.APPLE_MUSIC)
        val started = sdk.play(item.kind, catalogId)
        if (started) playing.value = AppleMusicNowPlaying(item.title, item.subtitle, item.artwork, paused = false)
        return started
    }

    fun togglePause() {
        val current = playing.value ?: return
        if (current.paused) {
            audible.claim(AudibleSource.APPLE_MUSIC)
            sdk.resume()
        } else {
            sdk.pause()
        }
        playing.value = current.copy(paused = !current.paused)
    }

    /** Stops and forgets what was playing, as on sign-out. */
    fun stop() {
        sdk.pause()
        playing.value = null
    }

    private fun pauseForOthers() {
        val current = playing.value ?: return
        if (current.paused) return
        sdk.pause()
        playing.value = current.copy(paused = true)
    }
}
