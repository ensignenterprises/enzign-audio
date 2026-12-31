@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import com.ensignenterprises.audio.AudioApplication
import com.ensignenterprises.audio.playback.AudibleSource
import com.ensignenterprises.audio.reader.voices.Microphone
import com.ensignenterprises.audio.reader.voices.VOICE_RATE
import com.ensignenterprises.audio.reader.voices.VoiceClip
import com.ensignenterprises.audio.reader.voices.VoicePlatform
import com.ensignenterprises.audio.reader.voices.collectSpeech
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AndroidVoices(
    private val application: AudioApplication,
) : VoicePlatform {
    override val studio get() = application.voiceStudio
    override val importLabel = "Import audio"

    /** Turning the phone would close the dialog. Large screens on newer Android versions may ignore this. */
    @Composable
    override fun KeepRecording() {
        val activity = LocalActivity.current ?: return
        DisposableEffect(activity) {
            val before = activity.requestedOrientation
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            onDispose { activity.requestedOrientation = before }
        }
    }

    @Composable
    override fun rememberMicrophone(
        onReady: () -> Unit,
        onDenied: () -> Unit,
    ): () -> Unit {
        val context = LocalContext.current
        val permission =
            rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) onReady() else onDenied()
            }
        return {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                onReady()
            } else {
                permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    @Composable
    override fun rememberAudioImport(
        onImport: (suspend () -> Unit) -> Unit,
        consume: suspend (() -> VoiceClip) -> Unit,
        onUnavailable: () -> Unit,
    ): () -> Unit {
        val picker =
            rememberLauncherForActivityResult(LocalTextPicker()) { uri ->
                if (uri != null) onImport { consume { readAudio(application.contentResolver, uri) } }
            }
        return {
            try {
                picker.launch(arrayOf("audio/*"))
            } catch (_: ActivityNotFoundException) {
                onUnavailable()
            }
        }
    }
}

/** Quiets the app's other players and other apps while [block] records or plays a clip. */
internal suspend fun holdSpeaker(
    application: AudioApplication,
    block: suspend () -> Unit,
) = coroutineScope {
    application.audible.claim(AudibleSource.READER)
    val audio = application.getSystemService(AudioManager::class.java)
    val work = launch(start = CoroutineStart.LAZY) { block() }
    val focus =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setOnAudioFocusChangeListener { change -> if (change < 0) work.cancel() }
            .build()
    // Unplugged headphones: a private recording must not carry on through the speaker.
    val unplugged =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) work.cancel()
            }
        }
    application.registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    try {
        check(audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Audio is in use" }
        work.join()
    } finally {
        work.cancel()
        application.unregisterReceiver(unplugged)
        audio.abandonAudioFocusRequest(focus)
    }
}

/** The app is on screen while this runs, and [AndroidVoices.rememberMicrophone] has asked for permission. */
internal class AndroidMicrophone : Microphone {
    override suspend fun record(onElapsed: (Float) -> Boolean): FloatArray = withContext(Dispatchers.IO) {
        // Every device supports 44.1 kHz; most also convert to the rate the voice needs.
        val recorder = checkNotNull(open(VOICE_RATE) ?: open(44_100)) { "No microphone" }
        try {
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone in use" }
            val pcm = ShortArray(recorder.sampleRate / 10)
            collectSpeech(recorder.sampleRate, onElapsed) { block ->
                val got = recorder.read(pcm, 0, minOf(pcm.size, block.size), AudioRecord.READ_NON_BLOCKING)
                for (index in 0 until got) block[index] = pcm[index] / 32_768f
                got
            }
        } finally {
            recorder.release()
        }
    }

    // A permission revoked since the check throws SecurityException, which the caller reports.
    @SuppressLint("MissingPermission")
    private fun open(rate: Int): AudioRecord? {
        val format = AudioFormat.ENCODING_PCM_16BIT
        val smallest = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, format)
        if (smallest <= 0) return null
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, format, maxOf(smallest, rate * 2),
        )
        val ready = recorder.state == AudioRecord.STATE_INITIALIZED
        if (!ready) recorder.release()
        return recorder.takeIf { ready }
    }
}
