package com.ensignenterprises.audio.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ensignenterprises.audio.AudioApplication
import com.ensignenterprises.audio.MainActivity
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.pairing.PairingState
import com.ensignenterprises.audio.platform.AndroidPreferences
import com.ensignenterprises.audio.progress.ProgressUploader
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private var positions: BookPositions? = null
    private var uploader: ProgressUploader? = null
    private var connection: DeviceConnection? = null
    private var playerForUnpaired = true
    private lateinit var audible: AudibleOwner

    override fun onCreate() {
        super.onCreate()
        val app = application as AudioApplication
        val pairing = app.pairing
        audible = app.audible
        connection = pairing.connection
        player = createPlayer(connection)
        app.sleepTimer.attach(player)
        app.stopLibraryPlayback = ::stopForSwitch
        // Exactly one component plays at a time: step aside when Spotify takes the speaker.
        scope.launch {
            audible.claims.filterNotNull().collect { claim ->
                if (claim.source != AudibleSource.LIBRARY) player.pause()
            }
        }
        scope.launch {
            while (true) {
                delay(POSITION_INTERVAL)
                if (player.isPlaying) positions?.save(player)
                uploader?.flush()
            }
        }
        session =
            MediaSession
                .Builder(this, player)
                .setSessionActivity(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                ).setCallback(PlaybackCommands())
                .build()
        scope.launch {
            pairing.state
                .map { (it as? PairingState.Connected)?.connection }
                .distinctUntilChanged()
                .collect { updated ->
                    if (connection !== updated || (updated == null && !playerForUnpaired)) {
                        val previous = player
                        positions?.detach(previous)
                        connection = updated
                        player = createPlayer(updated)
                        app.sleepTimer.attach(player)
                        session.setPlayer(player)
                        previous.release()
                    }
                }
        }
    }

    private fun stopForSwitch(previous: DeviceConnection) {
        if (connection !== previous) return
        positions?.detach(player)
        positions = null
        uploader = null
        connection = null
        player.stop()
        player.clearMediaItems()
    }

    private fun createPlayer(paired: DeviceConnection?): ExoPlayer {
        playerForUnpaired = paired == null
        val engine = playbackEngine(this, paired)
        val preferences = paired?.let { AndroidPreferences(getSharedPreferences("shelf-" + it.libraryKey, 0)) }
        val upload = paired?.let { ProgressUploader(it.progress, requireNotNull(preferences)) }
        uploader = upload
        positions = preferences?.let { BookPositions(it, engine) }
        positions?.let(engine::addListener)
        engine.addListener(LibraryClaim(audible))
        engine.addListener(TrackLevel(engine))
        if (paired != null) {
            engine.addListener(
                NextTrackHint { id ->
                    scope.launch { loadLibrary { paired.library.prewarmTrack(id) } }
                },
            )
        }
        return engine
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        session.takeIf { controllerInfo.uid == applicationInfo.uid || controllerInfo.isTrusted }

    override fun onDestroy() {
        scope.cancel()
        (application as AudioApplication).apply {
            stopLibraryPlayback = {}
            sleepTimer.attach(null)
        }
        positions?.detach(player)
        session.release()
        player.release()
        super.onDestroy()
    }

    private inner class PlaybackCommands : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            val commands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            val available =
                if (controller.uid == applicationInfo.uid) {
                    commands
                } else {
                    commands
                        .buildUpon()
                        .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                        .remove(Player.COMMAND_SET_MEDIA_ITEM)
                        .build()
                }
            return result.setAvailablePlayerCommands(available).build()
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> {
            val server = connection?.server
            if (controller.uid != applicationInfo.uid || server == null) {
                return Futures.immediateFailedFuture(IllegalStateException("No active playback connection"))
            }
            val resolved =
                mediaItems.mapNotNull { item ->
                    val url =
                        item.requestMetadata.mediaUri
                            ?.toString()
                            ?.toHttpUrlOrNull()
                    url
                        ?.takeIf { server.sameOrigin(it) && it.fragment == null }
                        ?.let { item.buildUpon().setUri(it.toString()).build() }
                }
            return if (resolved.size == mediaItems.size) {
                Futures.immediateFuture(resolved)
            } else {
                Futures.immediateFailedFuture(IllegalArgumentException("Media URL is outside the paired server"))
            }
        }
    }
}

private const val POSITION_INTERVAL = 5000L

internal class NextTrackHint(
    private val request: (String) -> Unit,
) : Player.Listener {
    private var last: String? = null

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        if (player.isPlaying) update(player)
    }

    internal fun update(player: Player) {
        val index = player.nextMediaItemIndex
        val next = if (index in 0 until player.mediaItemCount) player.getMediaItemAt(index) else null
        val id =
            next
                ?.takeIf {
                    it.requestMetadata.mediaUri?.getQueryParameter("formats") == AAC_FORMAT
                }?.mediaId
        if (id != last) {
            last = id
            if (id != null) request(id)
        }
    }
}
