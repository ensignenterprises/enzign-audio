package com.ensignenterprises.audio

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import com.ensignenterprises.audio.applemusic.AppleMusicServices
import com.ensignenterprises.audio.connection.AndroidLibraryEngine
import com.ensignenterprises.audio.connection.AwayQuality
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.TailcatTunnels
import com.ensignenterprises.audio.downloads.DownloadPlace
import com.ensignenterprises.audio.downloads.DownloadRules
import com.ensignenterprises.audio.pairing.KeystoreCredentialStore
import com.ensignenterprises.audio.pairing.PairingActions
import com.ensignenterprises.audio.pairing.PairingRepository
import com.ensignenterprises.audio.platform.AndroidPreferences
import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.playback.AudibleSource
import com.ensignenterprises.audio.playback.SleepTimer
import com.ensignenterprises.audio.playback.media3Path
import com.ensignenterprises.audio.reader.ReaderNarration
import com.ensignenterprises.audio.reader.ReaderPlaybackService
import com.ensignenterprises.audio.reader.androidNarration
import com.ensignenterprises.audio.reader.androidVoiceStudio
import com.ensignenterprises.audio.reader.holdSpeaker
import com.ensignenterprises.audio.spotify.SpotifyServices
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

class AudioApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val audible = AudibleOwner()
    internal var readerAudioReady: CompletableDeferred<Boolean>? = null
    internal val voiceStudio by lazy { androidVoiceStudio(this) }
    private val readerNarration =
        lazy {
            val preferences = getSharedPreferences("reader-appearance", 0)
            ReaderNarration(
                scope,
                { androidNarration(this) },
                holdSpeaker = { holdSpeaker(this, it) },
                savedVoice = preferences.getString("narration-voice", null),
                saveVoice = { preferences.edit().putString("narration-voice", it).apply() },
                onPlay = ::startReaderAudio,
            ).also { reader ->
                scope.launch {
                    audible.claims.collect { claim ->
                        if (claim?.source != AudibleSource.READER) reader.yieldControls()
                    }
                }
            }
        }

    private suspend fun startReaderAudio() {
        val ready = CompletableDeferred<Boolean>()
        readerAudioReady = ready
        try {
            audible.claim(AudibleSource.READER)
            startForegroundService(Intent(this, ReaderPlaybackService::class.java))
            val started = withTimeoutOrNull(READER_AUDIO_TIMEOUT) { ready.await() }
            check(started == true) { "Reader lost audio focus" }
        } finally {
            if (readerAudioReady === ready) readerAudioReady = null
        }
    }

    internal val narration by readerNarration

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND && readerNarration.isInitialized()) narration.releaseModel()
    }

    internal val sleepTimer = SleepTimer()
    internal val spotify by lazy { SpotifyServices.create(this, scope, audible) }
    internal val appleMusic by lazy { AppleMusicServices.create(this, scope, audible) }
    internal var stopLibraryPlayback: (DeviceConnection) -> Unit = {}
    internal val pairing by lazy {
        PairingRepository(
            KeystoreCredentialStore(this),
            scope,
            TailcatTunnels,
            stopPlayback = { connection ->
                withContext(Dispatchers.Main.immediate) {
                    narration.stopShared()
                    stopLibraryPlayback(connection)
                    appleMusic.playback?.stop()
                }
            },
            engine = AndroidLibraryEngine(this),
            downloads =
                DownloadPlace(
                    filesDir.resolve("downloads"),
                    DownloadRules(::media3Path) {
                        getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
                    },
                ),
            cacheFolder = File(cacheDir, "servers"),
            quality = AwayQuality(AndroidPreferences(getSharedPreferences(AwayQuality.STORE, 0))),
        )
    }
    internal val pairingActions by lazy {
        val deviceName =
            Build.MODEL
                .trim()
                .take(MAX_DEVICE_NAME_LENGTH)
                .ifBlank { "Android" }
        PairingActions(pairing, scope, deviceName)
    }

    override fun onCreate() {
        super.onCreate()
        // Joining or leaving a network may put the home server in or out of reach.
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = pairing.networkChanged()

                override fun onLost(network: Network) = pairing.networkChanged()
            },
        )
    }

    private companion object {
        const val READER_AUDIO_TIMEOUT = 5_000L
        const val MAX_DEVICE_NAME_LENGTH = 64
    }
}
