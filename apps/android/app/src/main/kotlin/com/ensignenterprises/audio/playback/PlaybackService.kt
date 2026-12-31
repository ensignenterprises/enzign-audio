package com.ensignenterprises.audio.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.ensignenterprises.audio.AudioApplication
import com.ensignenterprises.audio.MainActivity
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.pairing.PairingState
import com.ensignenterprises.audio.platform.AndroidPreferences
import com.ensignenterprises.audio.progress.PlayLog
import com.ensignenterprises.audio.progress.ProgressUploader
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    private var localQueue: Media3LocalQueue? = null
    private var cleanVoices: CleanVoices? = null
    private var recovery: Media3Recovery? = null
    private val converted = ConvertedTracks()
    private var prewarm: Job? = null
    private var positions: BookPositions? = null
    private var uploader: ProgressUploader? = null
    private var plays: PlayLog? = null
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
                if (player.isPlaying) {
                    positions?.save(player)
                    localQueue?.save()
                }
                uploader?.flush()
                connection?.let { plays?.flush(it.progress) }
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
                        detachPlayer()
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
        detachPlayer()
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
        plays = preferences?.let(::PlayLog)
        plays?.let { engine.addListener(RecentPlays(it)) }
        val queuePreferences =
            paired?.let { AndroidPreferences(getSharedPreferences(playbackPreferencesKey(it.libraryKey), 0)) }
        localQueue = queuePreferences?.let { Media3LocalQueue(engine, it) }
        cleanVoices = queuePreferences?.let(::CleanVoices)
        engine.addListener(LibraryAudioAttributes(engine))
        engine.addListener(TrackLevel(engine))
        localQueue?.let {
            it.restore()
            engine.addListener(it)
        }
        recovery = paired?.let { Media3Recovery(engine, scope, converted, it::downloaded).also(engine::addListener) }
        positions =
            preferences?.let {
                BookPositions(it, engine) { engine.playbackState != Player.STATE_IDLE || engine.playerError != null }
            }
        positions?.let(engine::addListener)
        engine.addListener(LibraryClaim(audible))
        if (paired != null) {
            engine.addListener(
                NextTrackHint(paired::savesData, paired::downloaded) { ids ->
                    prewarm?.cancel()
                    prewarm = scope.launch { ids.forEach { loadLibrary { paired.library.prewarmTrack(it) } } }
                },
            )
        }
        return engine
    }

    private fun detachPlayer() {
        prewarm?.cancel()
        prewarm = null
        recovery?.detach()
        recovery = null
        positions?.detach(player)
        positions = null
        uploader = null
        plays = null
        localQueue?.let {
            player.removeListener(it)
            it.save()
        }
        localQueue = null
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        session.takeIf { controllerInfo.uid == applicationInfo.uid || controllerInfo.isTrusted }

    override fun onDestroy() {
        scope.cancel()
        (application as AudioApplication).apply {
            stopLibraryPlayback = {}
            sleepTimer.attach(null)
        }
        detachPlayer()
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
                    result.setAvailableSessionCommands(
                        MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                            .buildUpon()
                            .add(switchQueueCommand)
                            .build(),
                    )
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

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val key = args.getString(QUEUE_KIND)
            val kind = QueueKind.entries.firstOrNull { it.storageKey == key }
            val switched =
                controller.uid == applicationInfo.uid &&
                    customCommand == switchQueueCommand &&
                    kind != null &&
                    localQueue?.switch(kind) == true
            if (switched) (application as AudioApplication).sleepTimer.cancel()
            return Futures.immediateFuture(
                SessionResult(if (switched) SessionResult.RESULT_SUCCESS else SessionError.ERROR_INVALID_STATE),
            )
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
                        ?.let { item.withMediaUrl(converted.url(cleanVoices?.url(it, item.bookId) ?: it)) }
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
