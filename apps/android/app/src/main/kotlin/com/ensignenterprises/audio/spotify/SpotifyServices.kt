package com.ensignenterprises.audio.spotify

import android.content.Context
import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.streaming.KeystoreKey
import com.ensignenterprises.audio.streaming.SealedFile
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import java.io.File

/** Everything the app needs for Spotify, built once per process. [config] is null in a build without keys. */
internal class SpotifyServices(
    val config: SpotifyConfig?,
    val session: SpotifySession,
    val library: SpotifyLibrary,
    val audible: AudibleOwner,
) {
    companion object {
        fun create(
            context: Context,
            scope: CoroutineScope,
            audible: AudibleOwner,
        ): SpotifyServices {
            val config = SpotifyConfig.fromBuild()
            val http = OkHttpClient()
            val file = File(context.noBackupFilesDir, "spotify-sign-in")
            val store = SpotifyTokenStore(SealedFile(file, KeystoreKey(KEY_ALIAS)))
            val session = SpotifySession(config?.let { SpotifyAuthorization(it, http) }, store, scope)
            return SpotifyServices(config, session, SpotifyLibrary.create(session::accessToken, http), audible)
        }

        private const val KEY_ALIAS = "enzign-spotify-sign-in-v1"
    }
}
