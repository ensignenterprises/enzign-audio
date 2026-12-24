package com.ensignenterprises.audio.updates

import android.app.Activity
import com.ensignenterprises.audio.BuildConfig
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable

/**
 * Updates the app through Google Play, which downloads in the background while
 * music plays on. A copy that Play didn't install never finds an update.
 */
internal class PlayUpdates(
    private val activity: Activity,
    private val manager: AppUpdateManager = AppUpdateManagerFactory.create(activity),
) : AppUpdates,
    Closeable {
    override val version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    private val mutableState = MutableStateFlow(AppUpdate.NONE)
    override val state = mutableState.asStateFlow()
    private var offer: AppUpdateInfo? = null
    private val listener =
        InstallStateUpdatedListener { install ->
            // After a cancelled or failed download, ask Play what is still possible.
            progress(install.installStatus())?.let { mutableState.value = it } ?: check()
        }

    init {
        manager.registerListener(listener)
    }

    override fun check() {
        manager.appUpdateInfo
            .addOnSuccessListener { info ->
                offer = info
                mutableState.value = progress(info.installStatus()) ?: available(info)
            }.addOnFailureListener { mutableState.value = AppUpdate.NONE }
    }

    override fun start() {
        val info = offer
        when {
            state.value == AppUpdate.READY -> manager.completeUpdate()
            state.value == AppUpdate.AVAILABLE && info != null -> {
                // Play's answer works for one attempt.
                offer = null
                manager
                    .startUpdateFlow(info, activity, AppUpdateOptions.defaultOptions(AppUpdateType.FLEXIBLE))
                    .addOnCompleteListener { check() }
            }
        }
    }

    override fun close() = manager.unregisterListener(listener)

    private fun available(info: AppUpdateInfo): AppUpdate {
        val waiting = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
        return if (waiting && info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) AppUpdate.AVAILABLE else AppUpdate.NONE
    }

    private fun progress(status: Int): AppUpdate? =
        when (status) {
            InstallStatus.PENDING, InstallStatus.DOWNLOADING -> AppUpdate.DOWNLOADING
            InstallStatus.DOWNLOADED -> AppUpdate.READY
            else -> null
        }
}
