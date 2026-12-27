package com.ensignenterprises.audio.applemusic

import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.streaming.SealedFile
import com.ensignenterprises.audio.streaming.SignInProblem
import com.ensignenterprises.audio.streaming.SoftwareKey
import com.ensignenterprises.audio.streaming.StreamingAccount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class AppleMusicSessionTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val key = SoftwareKey()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val musicKit = FakeMusicKit()
    private val file by lazy { folder.root.resolve("apple-music") }
    private var musicKitCopy: String? = null
    private var musicKitCopyDeletes = true
    private val store by lazy {
        AppleMusicTokenStore(SealedFile(file, key)) {
            if (!musicKitCopyDeletes) throw IOException("disk full")
            musicKitCopy = null
        }
    }

    private fun session(
        sdk: AppleMusicSdk? = musicKit,
        developerToken: String? = "header.claims.signature",
    ) = AppleMusicSession(sdk, developerToken, store, scope, Dispatchers.Unconfined)

    @Test
    fun aBuildWithoutTheSdkOrKeyCannotSignIn() {
        val builds = listOf(session(sdk = null), session(developerToken = null), session(developerToken = " "))
        for (unconfigured in builds) {
            assertEquals(StreamingAccount.Unavailable, unconfigured.account.value)
            assertFalse(unconfigured.beginSignIn())
            assertEquals(StreamingAccount.Unavailable, unconfigured.account.value)
        }
    }

    @Test
    fun signingInSealsTheTokenAndSignOutDeletesIt() =
        runBlocking {
            val session = session()
            assertEquals(StreamingAccount.SignedOut, session.account.value)
            assertTrue(session.beginSignIn())
            session.complete(AppleMusicGrant.Token("music-user-token"))
            assertEquals(StreamingAccount.SignedIn, session.account.value)
            assertEquals("music-user-token", session.userToken())
            assertFalse(file.readText(Charsets.ISO_8859_1).contains("music-user-token"))
            assertEquals("music-user-token", session().userToken())

            session.signOut()
            assertEquals(StreamingAccount.SignedOut, session.account.value)
            assertNull(session.userToken())
            assertFalse(file.exists())
            assertEquals(1, key.destroyed)
        }

    @Test
    fun signOutRemovesBothCopiesEvenIfThePlayerIsUnavailable() =
        runBlocking {
            val session = session()
            session.beginSignIn()
            session.complete(AppleMusicGrant.Token("synthetic"))
            musicKitCopy = "synthetic"
            session.stopPlayback = { error("player closed") }
            musicKit.onTokensChanged = { error("controller closed") }
            session.signOut()
            assertEquals(StreamingAccount.SignedOut, session.account.value)
            assertNull(session.userToken())
            assertNull(musicKitCopy)
            assertFalse(file.exists())
        }

    @Test
    fun signingOutAfterARestartDeletesTheCopyMusicKitSaved() =
        runBlocking {
            val before = session()
            before.beginSignIn()
            before.complete(AppleMusicGrant.Token("music-user-token"))
            musicKitCopy = "music-user-token"

            val restarted = session()
            assertEquals(StreamingAccount.SignedIn, restarted.account.value)
            restarted.signOut()
            assertEquals(StreamingAccount.SignedOut, restarted.account.value)
            assertNull(musicKitCopy)
            assertFalse(file.exists())
        }

    @Test
    fun aMusicKitCopyLeftBehindIsDeletedAtTheNextStart() {
        musicKitCopy = "music-user-token"
        assertEquals(StreamingAccount.SignedOut, session().account.value)
        assertNull(musicKitCopy)
    }

    @Test
    fun musicKitReadsTheCurrentTokenWheneverItIsToldOfAChange() =
        runBlocking {
            val session = session()
            val read = mutableListOf<String?>()
            musicKit.onTokensChanged = { read += session.userToken() }
            for (token in listOf("first", "second")) {
                session.beginSignIn()
                session.complete(AppleMusicGrant.Token(token))
                session.signOut()
            }
            assertEquals(listOf("first", null, "second", null), read)
        }

    @Test
    fun aMusicKitCopyThatStaysIsReportedAndTheSealedOneIsStillDeleted() =
        runBlocking {
            val session = session()
            session.beginSignIn()
            session.complete(AppleMusicGrant.Token("music-user-token"))
            musicKitCopyDeletes = false
            session.signOut()
            assertEquals(StreamingAccount.Failed(SignInProblem.STORAGE), session.account.value)
            assertNull(session.userToken())
            assertFalse(file.exists())
        }

    @Test
    fun answersWithoutAnOpenSignInAreIgnored() {
        val session = session()
        session.complete(AppleMusicGrant.Token("forged"))
        assertEquals(StreamingAccount.SignedOut, session.account.value)
        assertNull(session.userToken())
        assertFalse(file.exists())
    }

    @Test
    fun cancelledAndRefusedSignInsAreExplained() {
        val session = session()
        session.beginSignIn()
        session.complete(AppleMusicGrant.Cancelled)
        assertEquals(StreamingAccount.SignedOut, session.account.value)
        session.beginSignIn()
        session.complete(AppleMusicGrant.NoSubscription)
        assertEquals(StreamingAccount.Failed(SignInProblem.DENIED), session.account.value)
        session.beginSignIn()
        session.complete(AppleMusicGrant.Failed)
        assertEquals(StreamingAccount.Failed(SignInProblem.REJECTED), session.account.value)
        assertFalse(file.exists())
    }

    @Test
    fun signingInNeedsTheAppleMusicApp() {
        musicKit.installed = false
        val session = session()
        assertFalse(session.beginSignIn())
        assertEquals(StreamingAccount.Failed(SignInProblem.NEEDS_APP), session.account.value)
    }

    @Test
    fun aRejectedTokenSignsOutButAnOlderRejectionDoesNot() {
        val session = session()
        var stops = 0
        session.stopPlayback = { stops++ }
        session.beginSignIn()
        session.complete(AppleMusicGrant.Token("current"))
        session.tokenRejected("older")
        assertEquals(0, stops)
        assertEquals(StreamingAccount.SignedIn, session.account.value)
        session.tokenRejected("current")
        assertEquals(1, stops)
        assertEquals(StreamingAccount.Failed(SignInProblem.EXPIRED), session.account.value)
        assertNull(session.userToken())
        assertFalse(file.exists())
    }

    @Test
    fun playbackRejectionRemovesOnlyTheTokenThatStartedTheQueue() =
        runBlocking {
            val session = session()
            val playback = AppleMusicPlayback(musicKit, AudibleOwner(), scope, account = session)
            val song = AppleMusicItem("1", AppleMusicKind.SONG, "Test", "", null, "1")
            val rejected = AppleMusicEvent.Failed(AppleMusicPlayProblem.SIGN_IN)
            session.beginSignIn()
            session.complete(AppleMusicGrant.Token("previous"))
            playback.play(song)
            session.signOut()
            session.beginSignIn()
            session.complete(AppleMusicGrant.Token("fresh"))
            musicKit.onEvent(rejected)
            assertEquals("fresh", session.userToken())

            session.stopPlayback = playback::stop
            playback.play(song)
            musicKit.onEvent(rejected)
            assertEquals(StreamingAccount.Failed(SignInProblem.EXPIRED), session.account.value)
            assertNull(playback.nowPlaying.value)
            assertFalse(file.exists())
        }

    @Test
    fun anUnreadableSignInIsWiped() {
        file.writeBytes(ByteArray(64) { 7 })
        key.get(create = true)
        val session = session()
        assertEquals(StreamingAccount.Failed(SignInProblem.STORAGE), session.account.value)
        assertFalse(file.exists())
    }

    @Test
    fun theGrantNeverPrintsTheToken() {
        assertFalse(AppleMusicGrant.Token("secret-token").toString().contains("secret-token"))
    }
}
