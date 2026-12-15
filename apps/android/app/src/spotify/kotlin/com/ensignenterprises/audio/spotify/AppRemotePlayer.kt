package com.ensignenterprises.audio.spotify

import android.app.Activity
import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.playback.AudibleSource
import com.spotify.android.appremote.api.ConnectionParams
import com.spotify.android.appremote.api.Connector
import com.spotify.android.appremote.api.SpotifyAppRemote
import com.spotify.protocol.types.Image
import com.spotify.protocol.types.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

internal fun SpotifyServices.createPlayer(
    activity: Activity,
    scope: CoroutineScope,
): SpotifyPlayer? = config?.let { AppRemotePlayer(activity, it, audible, scope) }

/**
 * Plays through the Spotify app with the App Remote SDK. It connects on the first tap
 * (the Spotify app asks the user once to allow it), checks that the account can play on
 * demand, and keeps [owner] informed: Spotify claims the speaker when it starts, and
 * pauses when our own player claims it. App Remote calls back on the main thread.
 */
internal class AppRemotePlayer(
    private val activity: Activity,
    private val config: SpotifyConfig,
    private val owner: AudibleOwner,
    scope: CoroutineScope,
) : SpotifyPlayer {
    private val state = MutableStateFlow<SpotifyNowPlaying?>(null)
    override val nowPlaying = state.asStateFlow()

    private var remote: SpotifyAppRemote? = null
    private var connecting = false
    private var queued: ((SpotifyAppRemote?) -> Unit)? = null
    private var shownTrack: String? = null
    private var closed = false

    init {
        scope.launch {
            owner.claims.filterNotNull().collect { claim ->
                if (claim.source != AudibleSource.SPOTIFY) remote?.takeIf { it.isConnected }?.playerApi?.pause()
            }
        }
    }

    override fun play(
        uri: String,
        fallback: (SpotifyFallback) -> Unit,
    ) {
        if (!SpotifyAppRemote.isSpotifyInstalled(activity)) return fallback(SpotifyFallback.NOT_INSTALLED)
        withRemote { connected ->
            if (connected == null) return@withRemote fallback(SpotifyFallback.NOT_CONNECTED)
            connected.userApi.capabilities
                .setResultCallback { capabilities ->
                    if (!capabilities.canPlayOnDemand) {
                        fallback(SpotifyFallback.NEEDS_PREMIUM)
                    } else {
                        owner.claim(AudibleSource.SPOTIFY)
                        connected.playerApi.play(uri).setErrorCallback { fallback(SpotifyFallback.NOT_CONNECTED) }
                    }
                }.setErrorCallback { fallback(SpotifyFallback.NOT_CONNECTED) }
        }
    }

    override fun togglePause() {
        val player = remote?.takeIf { it.isConnected }?.playerApi ?: return
        if (state.value?.paused == false) {
            player.pause()
        } else {
            owner.claim(AudibleSource.SPOTIFY)
            player.resume()
        }
    }

    override fun close() {
        closed = true
        queued = null
        remote?.let(SpotifyAppRemote::disconnect)
        remote = null
        state.value = null
    }

    private fun withRemote(action: (SpotifyAppRemote?) -> Unit) {
        remote?.takeIf { it.isConnected }?.let { return action(it) }
        queued = action
        if (connecting) return
        connecting = true
        val params =
            ConnectionParams
                .Builder(config.clientId)
                .setRedirectUri(config.redirectUri)
                .showAuthView(true)
                .build()
        SpotifyAppRemote.connect(
            activity,
            params,
            object : Connector.ConnectionListener {
                override fun onConnected(appRemote: SpotifyAppRemote) {
                    connecting = false
                    if (closed) return SpotifyAppRemote.disconnect(appRemote)
                    remote = appRemote
                    appRemote.playerApi.subscribeToPlayerState().setEventCallback(::show)
                    takeQueued()?.invoke(appRemote)
                }

                override fun onFailure(error: Throwable) {
                    connecting = false
                    remote = null
                    state.value = null
                    takeQueued()?.invoke(null)
                }
            },
        )
    }

    private fun takeQueued() = queued.also { queued = null }

    private fun show(player: PlayerState) {
        val track = player.track
        if (track == null) {
            state.value = null
            return
        }
        // Started playing, here or from the Spotify app itself: take the speaker. Only on the
        // change, so a late event can't take it back from a player that just claimed it.
        if (!player.isPaused && state.value?.paused != false) owner.claim(AudibleSource.SPOTIFY)
        val sameTrack = track.uri == shownTrack
        shownTrack = track.uri
        state.value =
            SpotifyNowPlaying(
                title = track.name.orEmpty(),
                artist = track.artist?.name.orEmpty(),
                paused = player.isPaused,
                artwork = if (sameTrack) state.value?.artwork else null,
            )
        if (!sameTrack && track.imageUri != null) {
            remote?.imagesApi?.getImage(track.imageUri, Image.Dimension.THUMBNAIL)?.setResultCallback { bitmap ->
                if (shownTrack == track.uri) state.value = state.value?.copy(artwork = bitmap)
            }
        }
    }
}
