package com.ensignenterprises.audio.applemusic

import android.content.Context
import com.ensignenterprises.audio.BuildConfig
import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.streaming.KeystoreKey
import com.ensignenterprises.audio.streaming.SealedFile
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException

/**
 * Everything the app needs for Apple Music, built once per process. [playback] and
 * [library] are null in a build without the publisher's MusicKit SDK and developer token.
 */
internal class AppleMusicServices(
    val session: AppleMusicSession,
    val library: AppleMusicLibrary?,
    val playback: AppleMusicPlayback?,
) {
    companion object {
        fun create(
            context: Context,
            scope: CoroutineScope,
            audible: AudibleOwner,
        ): AppleMusicServices {
            val developerToken = BuildConfig.APPLE_MUSIC_DEVELOPER_TOKEN.takeIf { it.isNotBlank() }
            var session: AppleMusicSession? = null
            val sdk = developerToken?.let { token -> musicKit(context, token) { session?.userToken() } }
            val file = File(context.noBackupFilesDir, "apple-music-sign-in")
            val store = AppleMusicTokenStore(SealedFile(file, KeystoreKey(KEY_ALIAS))) { deleteMusicKitTokens(context) }
            val created = AppleMusicSession(sdk, developerToken, store, scope)
            session = created
            if (sdk == null || developerToken == null) return AppleMusicServices(created, null, null)
            // Library requests go only to Apple's API host.
            val http = OkHttpClient.Builder().followRedirects(false).build()
            val library = AppleMusicLibrary(http, developerToken, created::userToken, created::tokenRejected)
            val playback = AppleMusicPlayback(sdk, audible, scope, account = created)
            created.stopPlayback = playback::stop
            return AppleMusicServices(created, library, playback)
        }

        /**
         * MusicKit 1.1.4 saves the tokens unsealed in the app's private preferences and only
         * drops them through a player, which a sign-out right after a restart doesn't have.
         */
        private fun deleteMusicKitTokens(context: Context) {
            val saved = context.getSharedPreferences(MUSICKIT_TOKENS, Context.MODE_PRIVATE)
            val deleted = saved.all.isEmpty() || saved.edit().clear().commit()
            if (!deleted) throw IOException("MusicKit's copy of the sign-in was not deleted")
        }

        private const val KEY_ALIAS = "enzign-apple-music-sign-in-v1"
        private const val MUSICKIT_TOKENS = "com.apple.android.music.auth_preferences"
    }
}
