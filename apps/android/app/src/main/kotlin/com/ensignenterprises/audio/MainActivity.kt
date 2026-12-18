package com.ensignenterprises.audio

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.ensignenterprises.audio.pairing.AdminUnlock
import com.ensignenterprises.audio.reader.ReaderPlaybackService

class MainActivity : FragmentActivity() {
    private val adminUnlock = AdminUnlock(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val transparent = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = transparent, navigationBarStyle = transparent)
        val app = application as AudioApplication
        openReading(intent)
        setContent { AudioApp(app.pairingActions, app.spotify, app.appleMusic, adminUnlock) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openReading(intent)
    }

    private fun openReading(intent: Intent?) {
        if (intent?.action == ReaderPlaybackService.OPEN_READER) {
            (application as AudioApplication).narration.requestBook()
        }
    }

    override fun onDestroy() {
        adminUnlock.dispose()
        super.onDestroy()
    }
}
