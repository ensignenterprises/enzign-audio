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
import kotlin.random.Random

internal sealed interface AppleMusicPhase {
    data object Starting : AppleMusicPhase

    data object Playing : AppleMusicPhase

    data object Paused : AppleMusicPhase

    data class Failed(
        val problem: AppleMusicPlayProblem,
        val code: Int?,
    ) : AppleMusicPhase
}

/** The item the user tapped last, or the song its queue has reached, and how playing goes. */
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
@Suppress("TooManyFunctions")
internal class AppleMusicPlayback(
    private val sdk: AppleMusicSdk,
    private val audible: AudibleOwner,
    private val scope: CoroutineScope,
    private val startLimitMillis: Long = START_LIMIT_MILLIS,
    private val account: AppleMusicSession? = null,
) {
    private val playing = MutableStateFlow<AppleMusicNowPlaying?>(null)
    val nowPlaying: StateFlow<AppleMusicNowPlaying?> = playing.asStateFlow()
    private var timeout: Job? = null
    private var playbackToken: String? = null

    /** What the user tapped last, to start it again after a failure. */
    private var tapped: Tapped? = null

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
        start(Tapped(item) { sdk.play(item.kind, catalogId) })
        return true
    }

    /**
     * Plays the song at [index] and then the ones that follow it in [songs]; false when only the
     * Apple Music app can play it. The queue starts at the song instead of pointing into the
     * whole list, because MusicKit drops songs it can't find, which would shift such a place.
     */
    fun play(
        songs: List<AppleMusicItem>,
        index: Int,
    ): Boolean {
        val song = songs.getOrNull(index)
        if (song?.catalogId == null) return false
        val queue = songs.drop(index).filter { it.catalogId != null }.take(AppleMusicSdk.MAX_SONGS)
        start(Tapped(song, queue) { sdk.playSongs(queue.mapNotNull { it.catalogId }) })
        return true
    }

    /** Shuffle the whole playlist before the SDK limit, and keep that order on retry. */
    fun shuffle(
        songs: List<AppleMusicItem>,
        random: Random = Random.Default,
    ): Boolean {
        val order = songs.shuffled(random)
        return play(order, order.firstPlayable())
    }

    private fun start(item: Tapped) {
        // What still plays would otherwise look like the new item starting.
        if (playing.value != null) sdk.pause()
        tapped = item
        playbackToken = account?.userToken()
        starting(item.item)
        if (!item.start()) fail(AppleMusicPlayProblem.UNSUPPORTED, null)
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
            is AppleMusicPhase.Failed -> tapped?.let(::start)
        }
    }

    /** Stops and forgets what was playing, as on sign-out. */
    fun stop() {
        timeout?.cancel()
        wanted = false
        tapped = null
        playbackToken = null
        retrying = null
        playing.value = null
        sdk.pause()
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
            is AppleMusicEvent.Song ->
                playing.value = playing.value?.let { it.copy(item = tapped?.at(event) ?: it.item) }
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
        if (problem == AppleMusicPlayProblem.SIGN_IN) playbackToken?.let { account?.tokenRejected(it) }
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

    private class Tapped(
        val item: AppleMusicItem,
        val songs: List<AppleMusicItem> = emptyList(),
        val start: () -> Boolean,
    ) {
        /** What to show for a song of the queue. Only its own row has its cover. */
        fun at(song: AppleMusicEvent.Song): AppleMusicItem =
            songs.firstOrNull { it.catalogId == song.catalogId }
                ?: item.copy(
                    title = song.title,
                    subtitle = song.artist,
                    artwork = item.artwork.takeIf { songs.isEmpty() },
                )
    }

    private companion object {
        const val START_LIMIT_MILLIS = 20_000L
    }
}
