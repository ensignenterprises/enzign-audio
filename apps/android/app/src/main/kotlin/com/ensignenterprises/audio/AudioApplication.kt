package com.ensignenterprises.audio

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import com.ensignenterprises.audio.applemusic.AppleMusicServices
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.TailcatTunnels
import com.ensignenterprises.audio.pairing.KeystoreCredentialStore
import com.ensignenterprises.audio.pairing.PairingActions
import com.ensignenterprises.audio.pairing.PairingRepository
import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.playback.SleepTimer
import com.ensignenterprises.audio.spotify.SpotifyServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

class AudioApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val audible = AudibleOwner()
    internal val sleepTimer = SleepTimer()
    internal val spotify by lazy { SpotifyServices.create(this, scope, audible) }
    internal val appleMusic by lazy { AppleMusicServices.create(this, scope, audible) }
    internal var stopLibraryPlayback: (DeviceConnection) -> Unit = {}
    internal val pairing by lazy {
        PairingRepository(KeystoreCredentialStore(this), scope, TailcatTunnels, stopPlayback = { connection ->
            withContext(Dispatchers.Main.immediate) {
                stopLibraryPlayback(connection)
                appleMusic.playback?.stop()
            }
        })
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
        const val MAX_DEVICE_NAME_LENGTH = 64
    }
}
