package com.ensignenterprises.audio.pairing

import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.ensignenterprises.audio.R
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal enum class UnlockResult { GRANTED, CANCELLED, NO_SCREEN_LOCK }

internal enum class UnlockMethod { COMBINED_PROMPT, BIOMETRICS_WITH_CREDENTIAL_FALLBACK, CREDENTIAL, UNAVAILABLE }

internal fun adminUnlockMethod(
    sdk: Int,
    secure: Boolean,
    strongBiometric: Boolean,
): UnlockMethod =
    when {
        !secure -> UnlockMethod.UNAVAILABLE
        sdk >= Build.VERSION_CODES.R -> UnlockMethod.COMBINED_PROMPT
        strongBiometric -> UnlockMethod.BIOMETRICS_WITH_CREDENTIAL_FALLBACK
        else -> UnlockMethod.CREDENTIAL
    }

/** API 29 rejects STRONG | DEVICE_CREDENTIAL, so its credential fallback opens Keyguard. */
internal class AdminUnlock(
    private val activity: FragmentActivity,
) {
    private var activePrompt: BiometricPrompt? = null
    private var finish: ((UnlockResult) -> Unit)? = null
    private val credentials =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            complete(if (it.resultCode == Activity.RESULT_OK) UnlockResult.GRANTED else UnlockResult.CANCELLED)
        }

    suspend fun verify(name: String): UnlockResult =
        suspendCancellableCoroutine { continuation ->
            val keyguard = activity.getSystemService(KeyguardManager::class.java)
            val biometrics = BiometricManager.from(activity)
            val strong = biometrics.canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
            val method = adminUnlockMethod(Build.VERSION.SDK_INT, keyguard.isDeviceSecure, strong)
            if (method == UnlockMethod.UNAVAILABLE) {
                continuation.resume(UnlockResult.NO_SCREEN_LOCK)
                return@suspendCancellableCoroutine
            }
            val title = name.ifBlank { activity.getString(R.string.unlock_profile) }
            finish = { continuation.resume(it) }
            if (method == UnlockMethod.CREDENTIAL) {
                confirmCredential(keyguard, title)
                return@suspendCancellableCoroutine
            }
            val prompt =
                BiometricPrompt(
                    activity,
                    ContextCompat.getMainExecutor(activity),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            complete(UnlockResult.GRANTED)
                        }

                        override fun onAuthenticationError(
                            errorCode: Int,
                            errString: CharSequence,
                        ) {
                            if (method == UnlockMethod.BIOMETRICS_WITH_CREDENTIAL_FALLBACK &&
                                errorCode in CREDENTIAL_FALLBACK_ERRORS
                            ) {
                                confirmCredential(keyguard, title)
                            } else {
                                complete(UnlockResult.CANCELLED)
                            }
                        }
                    },
                )
            val info = BiometricPrompt.PromptInfo.Builder().setTitle(title)
            if (method == UnlockMethod.COMBINED_PROMPT) {
                info.setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            } else {
                info.setAllowedAuthenticators(BIOMETRIC_STRONG)
                info.setNegativeButtonText(activity.getString(R.string.use_screen_lock))
            }
            activePrompt = prompt
            prompt.authenticate(info.build())
            continuation.invokeOnCancellation {
                activity.runOnUiThread {
                    finish = null
                    activePrompt = null
                    prompt.cancelAuthentication()
                }
            }
        }

    @Suppress("DEPRECATION")
    private fun confirmCredential(
        keyguard: KeyguardManager,
        title: String,
    ) {
        val intent = keyguard.createConfirmDeviceCredentialIntent(title, null)
        if (intent == null) complete(UnlockResult.NO_SCREEN_LOCK) else credentials.launch(intent)
    }

    private fun complete(result: UnlockResult) {
        val callback = finish
        finish = null
        activePrompt = null
        callback?.invoke(result)
    }

    fun dispose() {
        val prompt = activePrompt
        complete(UnlockResult.CANCELLED)
        prompt?.cancelAuthentication()
    }

    private companion object {
        val CREDENTIAL_FALLBACK_ERRORS =
            setOf(
                BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                BiometricPrompt.ERROR_HW_UNAVAILABLE,
                BiometricPrompt.ERROR_HW_NOT_PRESENT,
                BiometricPrompt.ERROR_NO_BIOMETRICS,
                BiometricPrompt.ERROR_LOCKOUT,
                BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
            )
    }
}
