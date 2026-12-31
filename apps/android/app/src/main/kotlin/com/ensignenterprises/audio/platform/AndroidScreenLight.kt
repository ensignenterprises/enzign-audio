package com.ensignenterprises.audio.platform

import android.app.Activity
import android.provider.Settings
import android.view.WindowManager
import kotlin.math.sqrt

private const val FULL = 255f
private const val DARKEST = 0.01f

/** Lights the app's own window, which needs no permission and ends with the window. */
internal class AndroidScreenLight(
    private val activity: Activity,
) : ScreenLight {
    // Eyes see a quarter of the light as about half as bright, so the slider works in square roots.
    override fun current(): Float {
        val setting = Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, FULL.toInt())
        return sqrt((setting / FULL).coerceIn(0f, 1f))
    }

    override fun set(value: Float?) {
        val wanted =
            value?.let { (it * it).coerceIn(DARKEST, 1f) } ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        val window = activity.window
        val attributes = window.attributes
        if (attributes.screenBrightness == wanted) return
        window.attributes = attributes.apply { screenBrightness = wanted }
    }
}
