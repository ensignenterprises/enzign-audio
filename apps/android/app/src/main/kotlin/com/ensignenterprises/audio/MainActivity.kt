package com.ensignenterprises.audio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ensignenterprises.audio.home.HomeScreen
import com.ensignenterprises.audio.home.versionLabel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val version = versionLabel(packageInfo.versionName, packageInfo.longVersionCode)
        setContent { HomeScreen(version) }
    }
}
