package com.ensignenterprises.audio.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.playback.LocalPlayerDialog
import com.ensignenterprises.audio.profile.InviteSharing
import com.ensignenterprises.audio.reader.AndroidReader
import com.ensignenterprises.audio.reader.LocalReader
import com.ensignenterprises.audio.updates.LocalAppUpdates
import com.ensignenterprises.audio.updates.PlayUpdates

@Composable
internal fun AndroidScreenEffects(content: @Composable () -> Unit) {
    val activityContext = LocalContext.current
    val context = activityContext.applicationContext
    val preferences: (String) -> ShelfPreferences =
        remember(context) {
            { name -> AndroidPreferences(context.getSharedPreferences(name, 0)) }
        }
    val reader = remember(context) { AndroidReader(context) }
    val activity = LocalActivity.current
    val updates = remember(activity) { activity?.let(::PlayUpdates) }
    val light = remember(activity) { activity?.let(::AndroidScreenLight) }
    DisposableEffect(updates) { onDispose { updates?.close() } }
    // An update can finish downloading while the app is in the background.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { updates?.check() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (reader.narration.playing) reader.narration.persist() }
    CompositionLocalProvider(
        LocalPreferences provides preferences,
        LocalBackHandler provides { enabled, back -> BackHandler(enabled, back) },
        LocalOnStop provides { stop -> LifecycleEventEffect(Lifecycle.Event.ON_STOP, onEvent = stop) },
        LocalScreenLight provides light,
        LocalSystemBars provides { light -> AndroidSystemBars(light) },
        LocalOpenUri provides { uri ->
            try {
                activityContext.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
            } catch (_: ActivityNotFoundException) {
                // No browser registered on this device.
            }
        },
        LocalAppFiles provides { context.assets.open(it) },
        LocalDecodeImage provides { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() },
        LocalNotice provides { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() },
        LocalReader provides reader,
        LocalAppUpdates provides updates,
        LocalPlayerDialog provides DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        content = content,
    )
}

@Composable
private fun AndroidSystemBars(light: Boolean) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: LocalActivity.current?.window
    SideEffect {
        if (window != null) {
            val controls = WindowCompat.getInsetsController(window, view)
            controls.isAppearanceLightStatusBars = light
            controls.isAppearanceLightNavigationBars = light
        }
    }
}

internal fun androidInviteSharing(context: Context): InviteSharing =
    InviteSharing(
        share = { link ->
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
            context.startActivity(Intent.createChooser(intent, context.getString(R.string.share_invite)))
        },
        protect = { SecureInvite() },
    )

@Composable
internal fun SecureInvite() {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val alreadySecure = window?.attributes?.flags?.and(secure) == secure
        window?.addFlags(secure)
        onDispose { if (!alreadySecure) window?.clearFlags(secure) }
    }
}
