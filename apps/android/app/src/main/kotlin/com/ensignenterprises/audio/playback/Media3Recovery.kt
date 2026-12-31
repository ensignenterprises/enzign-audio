package com.ensignenterprises.audio.playback

import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.Loader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Retries run on the player looper, and belong to one player and one play request. */
@OptIn(UnstableApi::class)
internal class Media3Recovery(
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    private val converted: ConvertedTracks = ConvertedTracks(),
    private val downloaded: (String) -> Boolean = { false },
) : Player.Listener {
    private val recovery = PlaybackRecovery()
    private var retry: Job? = null
    private val watchdog =
        scope.launch {
            while (true) {
                delay(WATCHDOG_INTERVAL_MS)
                watchPlayback()
            }
        }

    private val eligible
        get() =
            player.playWhenReady &&
                player.currentMediaItem != null &&
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

    private val loadingOrReady
        get() = player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY

    private fun watchPlayback() {
        if (!eligible || retry != null || !loadingOrReady) return
        if (recovery.stalled(SystemClock.elapsedRealtime(), player.currentPosition, player.isPlaying)) {
            retryStall()
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (!eligible || player.playDownloadedOriginal(downloaded)) return
        if (error.unplayable() && playConverted(error.errorCodeName)) return
        val delayMs = if (error.transient()) recovery.retryDelayMs() else null
        if (delayMs == null) {
            player.pause()
        } else {
            schedule(delayMs) {
                if (player.playerError === error) player.prepare()
            }
        }
    }

    /** Without a decoder for its audio, Media3 plays a track in silence and reports no error. */
    override fun onTracksChanged(tracks: Tracks) {
        if (tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) {
            playConverted("no decoder")
        }
    }

    /**
     * Goes on with the server's conversion of the current track. One that is
     * still being made can't be opened further in, so it starts from the beginning.
     */
    private fun playConverted(reason: String): Boolean {
        val item = player.currentMediaItem ?: return false
        val url =
            item.localConfiguration
                ?.uri
                ?.toString()
                ?.toHttpUrlOrNull()
                ?.let(converted::convert) ?: return false
        // Never the track: logs hold no library content.
        Log.w(LOG_TAG, "This device can't play a track as it is, so the server converts it: $reason")
        player.playInstead(item.withMediaUrl(url))
        return true
    }

    private fun retryStall() {
        if (player.playDownloadedOriginal(downloaded)) return
        val delayMs = recovery.retryDelayMs()
        if (delayMs == null) {
            player.pause()
            player.stop()
        } else {
            val position = player.currentPosition
            schedule(delayMs) {
                if (player.playerError == null &&
                    player.currentPosition <= position &&
                    loadingOrReady
                ) {
                    player.stop()
                    player.prepare()
                }
            }
        }
    }

    private fun schedule(
        delayMs: Long,
        action: () -> Unit,
    ) {
        retry?.cancel()
        retry =
            scope.launch {
                delay(delayMs)
                retry = null
                if (eligible) action()
            }
    }

    override fun onTimelineChanged(
        timeline: Timeline,
        reason: Int,
    ) {
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) reset(keepFailedRetry = true)
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK || oldPosition.mediaItemIndex != newPosition.mediaItemIndex) {
            reset(keepFailedRetry = true)
        }
    }

    override fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
    ) = reset()

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        retry?.cancel()
        retry = null
        recovery.suspendWatch()
        if (eligible) player.playerError?.let(::onPlayerError)
    }

    fun detach() {
        reset()
        watchdog.cancel()
        player.removeListener(this)
    }

    private fun reset(keepFailedRetry: Boolean = false) {
        // An edit or seek can leave a failed item idle. Keep its scheduled
        // prepare and retry budget until the player clears the error.
        val failedRetry = retry != null && player.playerError != null
        if (keepFailedRetry && failedRetry && eligible) return
        retry?.cancel()
        retry = null
        recovery.reset()
    }
}

/** Reopen at the same time, keeping the clean request in the saved queue for the next session. */
@OptIn(UnstableApi::class)
private fun ExoPlayer.playDownloadedOriginal(downloaded: (String) -> Boolean): Boolean {
    val item = currentMediaItem ?: return false
    val original =
        item.localConfiguration
            ?.uri
            ?.toString()
            ?.toHttpUrlOrNull()
            ?.let { url -> CleanVoices.downloadedOriginal(url) { downloaded(it.toString()) } }
    if (original != null) {
        playInstead(item.buildUpon().setUri(original.toString()).build())
    }
    return original != null
}

private fun ExoPlayer.playInstead(item: MediaItem) {
    val index = currentMediaItemIndex
    val position = currentPosition
    replaceMediaItem(index, item)
    seekTo(index, position)
    prepare()
}

/** The audio itself is the problem, so that asking for the same file again can't help. */
@OptIn(UnstableApi::class)
private fun PlaybackException.unplayable(): Boolean =
    when (errorCode) {
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        // How Media3 reports an output format it can't set up, such as some 24-bit WAV.
        PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        -> true
        // An extractor that trips over a damaged file.
        else -> generateSequence(cause) { it.cause }.any { it is Loader.UnexpectedLoaderException }
    }

private fun PlaybackException.transient(): Boolean =
    when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_TIMEOUT,
        -> generateSequence(cause) { it.cause }.none { it is SSLHandshakeException || it is SSLPeerUnverifiedException }
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            generateSequence(cause) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()
                ?.let { transientMediaStatus(it.responseCode) } == true
        else -> false
    }

private const val WATCHDOG_INTERVAL_MS = 500L
private const val LOG_TAG = "Playback"
