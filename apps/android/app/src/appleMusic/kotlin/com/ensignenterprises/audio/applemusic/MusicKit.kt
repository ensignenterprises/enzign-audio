package com.ensignenterprises.audio.applemusic

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.apple.android.music.playback.controller.MediaPlayerController
import com.apple.android.music.playback.controller.MediaPlayerControllerFactory
import com.apple.android.music.playback.model.MediaContainerType
import com.apple.android.music.playback.model.MediaItemType
import com.apple.android.music.playback.model.PlaybackState
import com.apple.android.music.playback.queue.CatalogPlaybackQueueItemProvider
import com.apple.android.music.playback.queue.PlaybackQueueItemProvider
import com.apple.android.sdk.authentication.AuthenticationFactory
import com.apple.android.sdk.authentication.TokenError

/** Apple Music through the publisher's copy of MusicKit for Android (ADR 0017). */
internal fun musicKit(
    context: Context,
    developerToken: String,
    userToken: () -> String?,
): AppleMusicSdk? = MusicKit(context.applicationContext, MusicKitTokens(developerToken) { userToken() }, userToken)

// MusicKit documents none of the exceptions it throws, so its calls catch RuntimeException.

/**
 * MusicKit's sign-in and player. The player is made on first use, off the main thread
 * (it takes seconds), and kept for the life of the process, as MusicKit shares state
 * across the process. Every call into it runs on the main thread.
 */
@Suppress("TooGenericExceptionCaught", "TooManyFunctions")
private class MusicKit(
    private val context: Context,
    private val tokens: MusicKitTokens,
    private val userToken: () -> String?,
) : AppleMusicSdk {
    private val main = Handler(Looper.getMainLooper())
    private val authentication by lazy { AuthenticationFactory.createAuthenticationManager(context) }
    private var controller: MediaPlayerController? = null
    private var making = false
    private val pending = PendingStart<PlaybackQueueItemProvider>()
    override var onEvent: (AppleMusicEvent) -> Unit = {}

    /** MusicKit never loads its own native libraries. A device without its ABIs can't play. */
    private val natives by lazy {
        try {
            System.loadLibrary("c++_shared")
            System.loadLibrary("appleMusicSDK")
            true
        } catch (_: LinkageError) {
            Log.w(TAG, "MusicKit's native libraries did not load")
            false
        }
    }

    override fun appInstalled(): Boolean =
        try {
            context.packageManager.getPackageInfo(APPLE_MUSIC_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    override fun signInIntent(developerToken: String): Intent? =
        try {
            authentication.createIntentBuilder(developerToken).setHideStartScreen(false).build()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Apple's sign-in could not start: ${e.javaClass.simpleName}")
            null
        }

    override fun grant(data: Intent?): AppleMusicGrant {
        val result =
            try {
                data?.let(authentication::handleTokenResult)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Apple's sign-in answer could not be read: ${e.javaClass.simpleName}")
                return AppleMusicGrant.Failed
            }
        val token = result?.musicUserToken
        return when {
            result == null -> AppleMusicGrant.Cancelled
            !result.isError && !token.isNullOrEmpty() -> AppleMusicGrant.Token(token)
            result.error == TokenError.USER_CANCELLED -> AppleMusicGrant.Cancelled
            result.error == TokenError.NO_SUBSCRIPTION || result.error == TokenError.SUBSCRIPTION_EXPIRED ->
                AppleMusicGrant.NoSubscription
            else -> AppleMusicGrant.Failed
        }
    }

    override fun play(
        kind: AppleMusicKind,
        catalogId: String,
    ): Boolean {
        val queue = CatalogPlaybackQueueItemProvider.Builder()
        when (kind) {
            AppleMusicKind.ALBUM -> queue.containers(MediaContainerType.ALBUM, catalogId)
            AppleMusicKind.PLAYLIST -> queue.containers(MediaContainerType.PLAYLIST, catalogId)
            AppleMusicKind.SONG -> queue.items(MediaItemType.SONG, catalogId)
        }
        return play(queue.build())
    }

    @Suppress("SpreadOperator")
    override fun playSongs(catalogIds: List<String>): Boolean {
        val songs = catalogIds.toTypedArray()
        return play(CatalogPlaybackQueueItemProvider.Builder().items(MediaItemType.SONG, *songs).build())
    }

    private fun play(queue: PlaybackQueueItemProvider): Boolean {
        if (!natives) return false
        pending.play(queue)
        controller?.let(::start) ?: makeController()
        return true
    }

    override fun isPlaying() = controller?.let { it.playbackState == PlaybackState.PLAYING && !it.isBuffering } ?: false

    override fun pause() {
        pending.pause()
        controller?.pause()
    }

    override fun resume() {
        pending.resume()
        controller?.play()
    }

    /**
     * MusicKit keeps its own copy of the tokens and reads them again only when told. Older SDK
     * versions have no way to tell it, so the call is looked up rather than compiled in.
     */
    override fun tokensChanged() {
        val made = controller ?: return
        try {
            val configuration = made.javaClass.getMethod("getPlaybackStoreConfiguration").invoke(made) ?: return
            configuration.javaClass
                .methods
                .firstOrNull { it.name == "notifyTokenChanged" && it.parameterTypes.size == 2 }
                ?.invoke(configuration, context, tokens)
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "MusicKit was not told of the new tokens: ${e.javaClass.simpleName}")
        }
    }

    private fun start(player: MediaPlayerController) {
        pending.take()?.let { (queue, playing) -> player.prepare(queue, playing) }
    }

    private fun giveUp(problem: AppleMusicPlayProblem) {
        pending.take()
        onEvent(AppleMusicEvent.Failed(problem))
    }

    private fun makeController() {
        if (making) return
        making = true
        Thread({
            val made =
                try {
                    MediaPlayerControllerFactory.createLocalController(context, main, tokens)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "MusicKit's player could not be made: ${e.javaClass.simpleName}")
                    null
                } catch (e: LinkageError) {
                    Log.w(TAG, "MusicKit's player could not be linked: ${e.javaClass.simpleName}")
                    null
                }
            main.post {
                making = false
                controller = made
                made?.addListener(MusicKitEvents { onEvent(it) })
                // The user may have signed out while the player was being made.
                tokensChanged()
                when {
                    made == null -> giveUp(AppleMusicPlayProblem.UNKNOWN)
                    userToken() == null -> giveUp(AppleMusicPlayProblem.SIGN_IN)
                    else -> start(made)
                }
            }
        }, "MusicKit").start()
    }

    private companion object {
        const val TAG = "AppleMusic"
        const val APPLE_MUSIC_PACKAGE = "com.apple.android.music"
    }
}
