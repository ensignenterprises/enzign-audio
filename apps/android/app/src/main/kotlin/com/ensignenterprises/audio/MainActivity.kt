package com.ensignenterprises.audio

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.ensignenterprises.audio.pairing.AdminUnlock

class MainActivity : FragmentActivity() {
    private val adminUnlock = AdminUnlock(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val transparent = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = transparent, navigationBarStyle = transparent)
        val app = application as AudioApplication
        setContent { AudioApp(app.pairingActions, app.spotify, app.appleMusic, adminUnlock) }
    }

    override fun onDestroy() {
        adminUnlock.dispose()
        super.onDestroy()
    }
}
