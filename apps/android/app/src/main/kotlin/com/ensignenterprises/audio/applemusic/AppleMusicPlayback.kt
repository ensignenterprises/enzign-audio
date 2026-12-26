package com.ensignenterprises.audio.applemusic

import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.playback.AudibleSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

internal sealed interface AppleMusicPhase {
    data object Starting : AppleMusicPhase

    data object Playing : AppleMusicPhase

    data object Paused : AppleMusicPhase

    data class Failed(
        val problem: AppleMusicPlayProblem,
        val code: Int?,
    ) : AppleMusicPhase
}

/** The item the user tapped last, and how playing it goes. */
internal data class AppleMusicNowPlaying(
    val item: AppleMusicItem,
    val phase: AppleMusicPhase,
)

/**
 * Apple Music playback through MusicKit, which plays inside this app. Only this page drives
 * it, so it claims the speaker before every start and pauses whenever another component
 * claims it: exactly one component is audible at a time. MusicKit accepts an item long before
 * it plays and can fail without a word, so a start that isn't audible in time counts as failed.
 */
internal class AppleMusicPlayback(
    private val sdk: AppleMusicSdk,
    private val audible: AudibleOwner,
    private val scope: CoroutineScope,
    private val startLimitMillis: Long = START_LIMIT_MILLIS,
) {
    private val playing = MutableStateFlow<AppleMusicNowPlaying?>(null)
    val nowPlaying: StateFlow<AppleMusicNowPlaying?> = playing.asStateFlow()
    private var timeout: Job? = null

    /**
     * Whether sound from MusicKit is wanted. Its pause does nothing while a queue loads, so an
     * item paused or overtaken by then still starts, and is paused as soon as it does.
     */
    private var wanted = false

    /** What MusicKit last said it was retrying, which explains a timeout or a stop. */
    private var retrying: AppleMusicEvent.Failed? = null

    init {
        sdk.onEvent = ::heard
        scope.launch {
            audible.claims.filterNotNull().collect { claim ->
                if (claim.source != AudibleSource.APPLE_MUSIC) pauseForOthers()
            }
        }
    }

    /** Plays [item]; false when it has no catalogue ID, so only the Apple Music app can. */
    fun play(item: AppleMusicItem): Boolean {
        val catalogId = item.catalogId ?: return false
        // What still plays would otherwise look like the new item starting.
        if (playing.value != null) sdk.pause()
        starting(item)
        if (!sdk.play(item.kind, catalogId)) fail(AppleMusicPlayProblem.UNSUPPORTED, null)
        return true
    }

    /** Pauses, resumes, or tries a failed item again. */
    fun togglePause() {
        val current = playing.value ?: return
        when (current.phase) {
            AppleMusicPhase.Starting, AppleMusicPhase.Playing -> pause()
            AppleMusicPhase.Paused -> {
                starting(current.item)
                sdk.resume()
            }
            is AppleMusicPhase.Failed -> play(current.item)
        }
    }

    /** Stops and forgets what was playing, as on sign-out. */
    fun stop() {
        timeout?.cancel()
        wanted = false
        sdk.pause()
        playing.value = null
    }

    private fun starting(item: AppleMusicItem) {
        audible.claim(AudibleSource.APPLE_MUSIC)
        wanted = true
        retrying = null
        playing.value = AppleMusicNowPlaying(item, AppleMusicPhase.Starting)
        timeout?.cancel()
        timeout =
            scope.launch {
                delay(startLimitMillis)
                if (sdk.isPlaying()) {
                    settle(AppleMusicPhase.Playing)
                } else {
                    fail(retrying?.problem ?: AppleMusicPlayProblem.UNKNOWN, retrying?.code)
                }
            }
    }

    private fun heard(event: AppleMusicEvent) {
        when (event) {
            AppleMusicEvent.Loading -> if (!wanted) sdk.pause()
            AppleMusicEvent.Playing ->
                if (wanted) {
                    retrying = null
                    settle(AppleMusicPhase.Playing)
                } else {
                    sdk.pause()
                }
            AppleMusicEvent.Paused -> if (wanted) stopped()
            is AppleMusicEvent.Failed ->
                when {
                    !wanted -> Unit
                    event.retrying -> retrying = event
                    else -> fail(event.problem, event.code)
                }
        }
    }

    private fun stopped() {
        val error = retrying
        when {
            error != null -> fail(error.problem, error.code)
            // While starting, this is the previous item stopping.
            playing.value?.phase == AppleMusicPhase.Playing -> settle(AppleMusicPhase.Paused)
        }
    }

    private fun fail(
        problem: AppleMusicPlayProblem,
        code: Int?,
    ) {
        // MusicKit must not start by itself after the user was told it failed.
        wanted = false
        sdk.pause()
        settle(AppleMusicPhase.Failed(problem, code))
    }

    private fun settle(phase: AppleMusicPhase) {
        timeout?.cancel()
        playing.value = playing.value?.copy(phase = phase)
    }

    private fun pause() {
        wanted = false
        sdk.pause()
        settle(AppleMusicPhase.Paused)
    }

    private fun pauseForOthers() {
        wanted = false
        val phase = playing.value?.phase
        if (phase == AppleMusicPhase.Starting || phase == AppleMusicPhase.Playing) pause()
    }

    private companion object {
        const val START_LIMIT_MILLIS = 20_000L
    }
}
