@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.snapshotFlow
import com.ensignenterprises.audio.AudioApplication
import com.ensignenterprises.audio.MainActivity
import com.ensignenterprises.audio.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Publishes the existing app-owned speech session to Android media controls. */
class ReaderPlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as AudioApplication
    private val reader get() = app.narration
    private lateinit var session: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var focus: AudioFocusRequest
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var openReader: PendingIntent
    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AudioManager::class.java)
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { if (it < 0) reader.pause() }
            .build()
        val power = getSystemService(PowerManager::class.java)
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Enzign:Reader")
        wakeLock.setReferenceCounted(false)
        openReader = PendingIntent.getActivity(
            this, NOTIFICATION_ID,
            Intent(this, MainActivity::class.java).setAction(OPEN_READER).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Read aloud", NotificationManager.IMPORTANCE_LOW),
        )
        session = MediaSession(this, CHANNEL).apply {
            setSessionActivity(openReader)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = reader.play()
                override fun onPause() = reader.pause()
                override fun onStop() = reader.stop()
                override fun onSkipToNext() = reader.skip(true)
                override fun onSkipToPrevious() = reader.skip(false)
            })
        }
        scope.launch {
            snapshotFlow {
                reader.document?.let { book ->
                    val chapter = reader.position?.chapter ?: 0
                    SpeechMedia(book.book.title, book.chapters[chapter].title, reader.playing, reader.speed)
                }
            }.collect { track ->
                if (track == null) {
                    if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
                    foreground = false
                    stopSelf()
                } else if (foreground) {
                    publish(track)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val book = reader.document
        val at = reader.position
        if (book == null || at == null) {
            startForeground(NOTIFICATION_ID, notification(SpeechMedia(getString(R.string.app_name), "", false, 1f)))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val track = SpeechMedia(book.book.title, book.chapters[at.chapter].title, reader.playing, reader.speed)
        startForeground(NOTIFICATION_ID, notification(track))
        foreground = true
        when (intent?.action) {
            PAUSE -> reader.pause()
            PLAY -> reader.play()
            PREVIOUS -> reader.skip(false)
            NEXT -> reader.skip(true)
        }
        publish(track)
        return START_NOT_STICKY
    }

    private fun publish(track: SpeechMedia) {
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, track.chapter).build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP)
            .setState(if (track.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (track.playing) track.rate else 0f)
            .build())
        session.isActive = true
        if (track.playing && !wakeLock.isHeld) {
            val granted = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (granted) wakeLock.acquire()
            app.readerAudioReady?.complete(granted)
        } else if (!track.playing && wakeLock.isHeld) {
            wakeLock.release()
            audio.abandonAudioFocusRequest(focus)
        }
        if (track.playing && wakeLock.isHeld) app.readerAudioReady?.complete(true)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(track))
    }

    private fun notification(track: SpeechMedia): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(track.title)
        .setContentText(track.chapter)
        .setContentIntent(openReader)
        .setOnlyAlertOnce(true)
        .setOngoing(track.playing)
        .addAction(action(PREVIOUS, "Previous sentence", android.R.drawable.ic_media_previous))
        .addAction(if (track.playing) action(PAUSE, "Pause", android.R.drawable.ic_media_pause)
            else action(PLAY, "Play", android.R.drawable.ic_media_play))
        .addAction(action(NEXT, "Next sentence", android.R.drawable.ic_media_next))
        .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
        .build()

    private fun action(command: String, label: String, icon: Int): Notification.Action =
        Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon), label,
            PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(command), PendingIntent.FLAG_IMMUTABLE),
        ).build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        reader.pause()
        session.release()
        if (wakeLock.isHeld) wakeLock.release()
        audio.abandonAudioFocusRequest(focus)
        super.onDestroy()
    }

    private data class SpeechMedia(val title: String, val chapter: String, val playing: Boolean, val rate: Float)

    internal companion object {
        const val OPEN_READER = "com.ensignenterprises.audio.OPEN_READING_BOOK"
        private const val NOTIFICATION_ID = 218
        private const val CHANNEL = "reader"
        private const val PLAY = "reader.play"
        private const val PAUSE = "reader.pause"
        private const val PREVIOUS = "reader.previous"
        private const val NEXT = "reader.next"
    }
}
