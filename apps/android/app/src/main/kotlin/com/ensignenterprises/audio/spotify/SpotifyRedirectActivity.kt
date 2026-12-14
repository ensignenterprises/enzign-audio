package com.ensignenterprises.audio.spotify

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.ensignenterprises.audio.AudioApplication
import com.ensignenterprises.audio.MainActivity

/**
 * Receives Spotify's redirect after sign-in, hands it to the session, and returns to the
 * app, closing the browser tab. The session ignores any redirect that doesn't answer the
 * sign-in it opened, and PKCE makes an intercepted code useless to anyone else.
 */
class SpotifyRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent?.action == Intent.ACTION_VIEW) {
            val session = (application as AudioApplication).spotify.session
            if (intent?.dataString?.let(session::complete) == true) {
                val app = Intent(this, MainActivity::class.java)
                startActivity(app.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
        finish()
    }
}
